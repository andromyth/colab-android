package com.colabworkspace.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.colabworkspace.diagnostics.DiagnosticsLog
import com.colabworkspace.session.SessionSnapshot
import com.colabworkspace.session.SessionStateMachine
import com.colabworkspace.session.StatusSource
import com.colabworkspace.util.Urls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebResponse
import java.lang.ref.WeakReference
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

data class UiMessage(val id: Long, val text: String)

data class PendingFilePrompt(
    val requestId: Long,
    val type: Int,
    val mimeTypes: Array<String>?,
    val capture: Int,
    val prompt: GeckoSession.PromptDelegate.FilePrompt,
    val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>,
)

data class PendingDownload(
    val requestId: Long,
    val fileName: String,
    val mimeType: String,
    val response: WebResponse,
)

data class PendingJsPrompt(
    val requestId: Long,
    val kind: Kind,
    val title: String?,
    val message: String?,
    val defaultValue: String?,
    val prompt: GeckoSession.PromptDelegate.BasePrompt,
    val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>,
) {
    enum class Kind { ALERT, CONFIRM, TEXT, BEFORE_UNLOAD }
}

data class BrowserViewState(
    val session: SessionSnapshot,
    val currentUrl: String = UrlPolicy.COLAB_HOME,
    val pageTitle: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val isFullScreen: Boolean = false,
    val isForeground: Boolean = false,
    val pendingFilePrompt: PendingFilePrompt? = null,
    val pendingDownload: PendingDownload? = null,
    val pendingJsPrompt: PendingJsPrompt? = null,
    val message: UiMessage? = null,
)

/**
 * Application-scoped owner of the GeckoRuntime and the single notebook session.
 *
 * The Activity may be recreated, rotated, sent to PiP or destroyed. It only
 * attaches/detaches a rendering surface; it never creates a second session.
 * No Activity reference is retained here.
 */
class BrowserSessionHolder(
    private val app: Application,
    private val diagnostics: DiagnosticsLog,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val stateMachine = SessionStateMachine()
    private val requestIds = AtomicLong(1)
    private val messageIds = AtomicLong(1)

    private val _state = MutableStateFlow(BrowserViewState(session = stateMachine.current()))
    val state: StateFlow<BrowserViewState> = _state.asStateFlow()

    private var session: GeckoSession? = null
    private var currentView: WeakReference<GeckoView>? = null
    private var currentUrl: String = UrlPolicy.COLAB_HOME
    private var foreground = false

    @Volatile
    private var pendingFilePrompt: PendingFilePrompt? = null

    @Volatile
    private var pendingDownload: PendingDownload? = null

    @Volatile
    private var pendingJsPrompt: PendingJsPrompt? = null

    private val runtime: GeckoRuntime by lazy {
        val settings = GeckoRuntimeSettings.Builder()
            .aboutConfigEnabled(false)
            .remoteDebuggingEnabled(false)
            .consoleOutput(false)
            .loginAutofillEnabled(false)
            .javaScriptEnabled(true)
            .build()
        GeckoRuntime.create(app, settings)
    }

    private val networkMonitor = NetworkMonitor(app) { validated ->
        onNetworkChanged(validated)
    }

    init {
        networkMonitor.start()
    }

    @Synchronized
    fun ensureSession(): GeckoSession {
        session?.let { return it }

        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .suspendMediaWhenInactive(false)
            .allowJavascript(true)
            .useTrackingProtection(false)
            .build()

        val newSession = GeckoSession(settings)
        newSession.setNavigationDelegate(navigationDelegate)
        newSession.setProgressDelegate(progressDelegate)
        newSession.setContentDelegate(contentDelegate)
        newSession.setPromptDelegate(promptDelegate)
        newSession.setPermissionDelegate(permissionDelegate)
        newSession.open(runtime)
        session = newSession

        val restoredUrl = prefs.getString(KEY_LAST_URL, null)
        val restoredVerified = prefs.getLong(KEY_LAST_VERIFIED, 0L)
            .takeIf { it > 0L }
            ?.let(Instant::ofEpochMilli)
        val initial = restoredUrl
            ?.let { UrlPolicy.forTopLevelNavigation(it) }
            ?.let { it as? Urls.Check.Valid }
            ?.url
            ?: UrlPolicy.COLAB_HOME

        currentUrl = initial
        stateMachine.onProcessRestored(restoredUrl, restoredVerified)
        _state.update { it.copy(currentUrl = initial, session = stateMachine.current()) }

        diagnostics.record(
            "session_opened",
            "engine=GeckoView initial_origin=${Urls.originOf(initial)} desktop=true",
        )
        newSession.loadUri(initial)
        return newSession
    }

    fun attach(view: GeckoView) {
        val active = ensureSession()
        currentView = WeakReference(view)
        if (view.session !== active) {
            view.setSession(active)
        }
        view.setDynamicToolbarMaxHeight(0)
    }

    fun detach(view: GeckoView) {
        if (currentView?.get() === view) currentView = null
        if (view.session === session) {
            view.releaseSession()
        }
    }

    fun setForeground(isForeground: Boolean) {
        if (foreground == isForeground) return
        foreground = isForeground
        diagnostics.record(if (isForeground) "activity_foreground" else "activity_background")
        _state.update { it.copy(isForeground = isForeground) }
    }

    fun recordScreen(on: Boolean) {
        diagnostics.record(if (on) "screen_on" else "screen_off")
    }

    fun recordMemoryTrim(level: Int) {
        diagnostics.record("memory_trim", "level=$level")
    }

    fun loadUserInput(input: String): Boolean {
        return when (val check = UrlPolicy.forUrlBar(input)) {
            is Urls.Check.Valid -> {
                loadChecked(check.url)
                true
            }
            is Urls.Check.Invalid -> {
                diagnostics.record("url_rejected", check.reason)
                publishMessage(check.reason)
                false
            }
        }
    }

    fun loadExternal(raw: String): Boolean {
        return when (val check = UrlPolicy.forExternalIntent(raw)) {
            is Urls.Check.Valid -> {
                loadChecked(check.url)
                true
            }
            is Urls.Check.Invalid -> {
                diagnostics.record("external_link_rejected", check.reason)
                publishMessage(check.reason)
                false
            }
        }
    }

    fun loadSharedText(text: String): Boolean {
        return when (val check = UrlPolicy.forSharedText(text)) {
            is Urls.Check.Valid -> {
                loadChecked(check.url)
                true
            }
            is Urls.Check.Invalid -> {
                diagnostics.record("shared_text_rejected", check.reason)
                publishMessage(check.reason)
                false
            }
        }
    }

    fun handleIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { loadExternal(it) } ?: false
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { loadSharedText(it) } ?: false
            else -> false
        }
    }

    fun goBack() {
        session?.goBack()
    }

    fun goForward() {
        session?.goForward()
    }

    fun reload() {
        diagnostics.record("reload_user_initiated", "origin=${Urls.originOf(currentUrl)}")
        session?.reload()
    }

    fun stopLoading() {
        session?.stop()
    }

    fun exitFullScreen() {
        session?.exitFullScreen()
        _state.update { it.copy(isFullScreen = false) }
    }

    fun goHome() {
        loadChecked(UrlPolicy.COLAB_HOME)
    }

    fun clearBrowsingData(onComplete: (Boolean) -> Unit) {
        runtime.storageController.clearData(StorageController.ClearFlags.ALL).accept(
            {
                diagnostics.record("browsing_data_cleared", "user_confirmed")
                onComplete(true)
            },
            {
                diagnostics.record("browsing_data_clear_failed", "engine_error")
                onComplete(false)
            },
        )
    }

    fun sendKey(keyCode: Int, metaState: Int = 0): Boolean {
        val view = currentView?.get() ?: return false
        if (!view.hasFocus()) {
            view.requestFocus()
            publishMessage("Tap the notebook editor first. Keys are sent to the focused web page.")
            return false
        }
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
        val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState)
        return view.dispatchKeyEvent(down) and view.dispatchKeyEvent(up)
    }

    fun consumeFilePrompt(requestId: Long): PendingFilePrompt? {
        val pending = pendingFilePrompt
        if (pending?.requestId != requestId) return null
        pendingFilePrompt = null
        publish()
        return pending
    }

    fun confirmFilePrompt(requestId: Long, uris: Array<Uri>) {
        val pending = pendingFilePrompt
        if (pending?.requestId != requestId) return
        pendingFilePrompt = null
        runCatching {
            pending.result.complete(pending.prompt.confirm(app, uris))
        }.onFailure {
            pending.result.complete(pending.prompt.dismiss())
            diagnostics.record("file_prompt_failed", "confirm_error")
        }
        publish()
    }

    fun cancelFilePrompt(requestId: Long) {
        val pending = pendingFilePrompt
        if (pending?.requestId != requestId) return
        pendingFilePrompt = null
        pending.result.complete(pending.prompt.dismiss())
        publish()
    }

    fun cancelDownload(requestId: Long) {
        val pending = pendingDownload
        if (pending?.requestId != requestId) return
        pendingDownload = null
        runCatching { pending.response.body?.close() }
        publish()
    }

    fun saveDownload(requestId: Long, destination: Uri) {
        val pending = pendingDownload
        if (pending?.requestId != requestId) return
        pendingDownload = null
        publish()
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                val input = pending.response.body
                    ?: error("Download has no body.")
                app.contentResolver.openOutputStream(destination)?.use { output ->
                    input.use { it.copyTo(output) }
                } ?: error("Could not open the selected destination.")
            }
            mainHandler.post {
                result.onSuccess {
                    diagnostics.record("download_saved", "mime=${pending.mimeType.take(80)}")
                    publishMessage("Saved ${pending.fileName}.")
                }.onFailure {
                    diagnostics.record("download_failed", "destination_or_stream_error")
                    publishMessage("The download could not be saved.")
                }
            }
        }
    }

    fun acceptJsPrompt(requestId: Long, text: String? = null) {
        val pending = pendingJsPrompt
        if (pending?.requestId != requestId) return
        pendingJsPrompt = null
        val response = when (pending.kind) {
            PendingJsPrompt.Kind.ALERT -> pending.prompt.dismiss()
            PendingJsPrompt.Kind.CONFIRM ->
                (pending.prompt as GeckoSession.PromptDelegate.ButtonPrompt)
                    .confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE)
            PendingJsPrompt.Kind.TEXT ->
                (pending.prompt as GeckoSession.PromptDelegate.TextPrompt)
                    .confirm(text ?: pending.defaultValue ?: "")
            PendingJsPrompt.Kind.BEFORE_UNLOAD ->
                (pending.prompt as GeckoSession.PromptDelegate.BeforeUnloadPrompt)
                    .confirm(AllowOrDeny.ALLOW)
        }
        pending.result.complete(response)
        publish()
    }

    fun rejectJsPrompt(requestId: Long) {
        val pending = pendingJsPrompt
        if (pending?.requestId != requestId) return
        pendingJsPrompt = null
        val response = when (pending.kind) {
            PendingJsPrompt.Kind.BEFORE_UNLOAD ->
                (pending.prompt as GeckoSession.PromptDelegate.BeforeUnloadPrompt)
                    .confirm(AllowOrDeny.DENY)
            PendingJsPrompt.Kind.CONFIRM ->
                (pending.prompt as GeckoSession.PromptDelegate.ButtonPrompt)
                    .confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE)
            else -> pending.prompt.dismiss()
        }
        pending.result.complete(response)
        publish()
    }

    fun clearMessage(id: Long) {
        _state.update { current ->
            if (current.message?.id == id) current.copy(message = null) else current
        }
    }

    fun currentOrigin(): String? = Urls.originOf(currentUrl)

    private fun loadChecked(url: String) {
        currentUrl = url
        _state.update { it.copy(currentUrl = url) }
        ensureSession().loadUri(url)
    }

    private fun onNetworkChanged(validated: Boolean) {
        if (validated) {
            stateMachine.onNetworkRestored()
            diagnostics.record("network_restored", "validated=true")
        } else {
            stateMachine.onNetworkLost()
            diagnostics.record("network_lost", "validated=false")
        }
        publish()
    }

    private fun publishMessage(text: String) {
        _state.update { it.copy(message = UiMessage(messageIds.getAndIncrement(), text)) }
    }

    private fun publish() {
        _state.update {
            it.copy(
                session = stateMachine.current(),
                currentUrl = currentUrl,
                pendingFilePrompt = pendingFilePrompt,
                pendingDownload = pendingDownload,
                pendingJsPrompt = pendingJsPrompt,
            )
        }
    }

    private fun saveLastUrl(verified: Boolean) {
        val editor = prefs.edit().putString(KEY_LAST_URL, currentUrl)
        if (verified) {
            editor.putLong(KEY_LAST_VERIFIED, System.currentTimeMillis())
        }
        editor.apply()
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            if (url == null) return
            currentUrl = url
            stateMachine.recordLocation(url)
            saveLastUrl(verified = false)
            _state.update { it.copy(currentUrl = url, session = stateMachine.current()) }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            _state.update { it.copy(canGoBack = canGoBack) }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            _state.update { it.copy(canGoForward = canGoForward) }
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            return when (val check = UrlPolicy.forTopLevelNavigation(request.uri)) {
                is Urls.Check.Valid -> GeckoResult.allow()
                is Urls.Check.Invalid -> {
                    diagnostics.record("navigation_blocked", check.reason)
                    publishMessage(check.reason)
                    GeckoResult.deny()
                }
            }
        }

        override fun onNewSession(
            session: GeckoSession,
            uri: String,
        ): GeckoResult<GeckoSession>? {
            return when (val check = UrlPolicy.forTopLevelNavigation(uri)) {
                is Urls.Check.Valid -> {
                    // Phase 1 has no tab strip. A popup target is loaded in the
                    // existing session rather than creating a hidden second one.
                    mainHandler.post { loadChecked(check.url) }
                    GeckoResult.fromValue(null)
                }
                is Urls.Check.Invalid -> {
                    diagnostics.record("popup_blocked", check.reason)
                    publishMessage(check.reason)
                    GeckoResult.fromValue(null)
                }
            }
        }

        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: org.mozilla.geckoview.WebRequestError,
        ): GeckoResult<String>? {
            val origin = uri?.let { Urls.originOf(it) }
            diagnostics.record(
                "load_error",
                "category=${error.category} code=${error.code} origin=${origin ?: "unknown"}",
            )
            stateMachine.onPageStop(false)
            _state.update { it.copy(isLoading = false, session = stateMachine.current()) }
            publishMessage("The page could not load (error ${error.code}). TLS errors are not bypassed.")
            return null
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            currentUrl = url
            stateMachine.onPageStart(url)
            _state.update {
                it.copy(
                    currentUrl = url,
                    isLoading = true,
                    session = stateMachine.current(),
                )
            }
            diagnostics.record("page_start", "origin=${Urls.originOf(url)}")
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            stateMachine.onPageStop(success)
            _state.update {
                it.copy(
                    isLoading = false,
                    session = stateMachine.current(),
                )
            }
            saveLastUrl(verified = success)
            diagnostics.record(
                "page_stop",
                "success=$success origin=${Urls.originOf(currentUrl)}",
            )
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
        ) {
            diagnostics.record(
                "security_change",
                "secure=${securityInfo.isSecure} host=${securityInfo.host}",
            )
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            _state.update { it.copy(pageTitle = title) }
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            _state.update { it.copy(isFullScreen = fullScreen) }
        }

        override fun onCloseRequest(session: GeckoSession) {
            publishMessage("The page requested to close the workspace tab.")
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            val headers = response.headers
            val disposition = headers.entries
                .firstOrNull { it.key.equals("Content-Disposition", ignoreCase = true) }
                ?.value
            val contentType = headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
                ?.substringBefore(';')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "application/octet-stream"
            val fileName = Urls.downloadFileName(disposition, response.uri)
            val body = response.body
            if (body == null) {
                diagnostics.record("download_unsupported", "no_body")
                publishMessage("This response cannot be saved.")
                return
            }
            response.setReadTimeoutMillis(300_000)
            pendingDownload = PendingDownload(
                requestId = requestIds.getAndIncrement(),
                fileName = fileName,
                mimeType = contentType,
                response = response,
            )
            diagnostics.record(
                "download_requested",
                "mime=${contentType.take(80)} origin=${Urls.originOf(response.uri) ?: "engine-generated"}",
            )
            publish()
        }

        override fun onCrash(session: GeckoSession) {
            diagnostics.record("renderer_crash", "state=content_process_crashed")
            stateMachine.onRendererCrash("crashed")
            _state.update { it.copy(session = stateMachine.current()) }
            publishMessage("The renderer crashed. Reload the notebook to restore the page.")
        }

        override fun onKill(session: GeckoSession) {
            diagnostics.record("renderer_kill", "state=content_process_killed")
            stateMachine.onRendererCrash("killed")
            _state.update { it.copy(session = stateMachine.current()) }
            publishMessage("The renderer was stopped by the system. Reload to restore the page.")
        }
    }

    private val promptDelegate = object : GeckoSession.PromptDelegate {
        override fun onFilePrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.FilePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
            pendingFilePrompt?.let { old ->
                old.result.complete(old.prompt.dismiss())
            }
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            pendingFilePrompt = PendingFilePrompt(
                requestId = requestIds.getAndIncrement(),
                type = prompt.type,
                mimeTypes = prompt.mimeTypes,
                capture = prompt.capture,
                prompt = prompt,
                result = result,
            )
            diagnostics.record("file_prompt", "type=${prompt.type}")
            publish()
            return result
        }

        override fun onAlertPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.AlertPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            return holdJsPrompt(
                kind = PendingJsPrompt.Kind.ALERT,
                prompt = prompt,
                title = prompt.title,
                message = prompt.message,
                defaultValue = null,
            )
        }

        override fun onButtonPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.ButtonPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            return holdJsPrompt(
                kind = PendingJsPrompt.Kind.CONFIRM,
                prompt = prompt,
                title = prompt.title,
                message = prompt.message,
                defaultValue = null,
            )
        }

        override fun onTextPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.TextPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            return holdJsPrompt(
                kind = PendingJsPrompt.Kind.TEXT,
                prompt = prompt,
                title = prompt.title,
                message = prompt.message,
                defaultValue = prompt.defaultValue,
            )
        }

        override fun onBeforeUnloadPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            return holdJsPrompt(
                kind = PendingJsPrompt.Kind.BEFORE_UNLOAD,
                prompt = prompt,
                title = prompt.title,
                message = "Leave this page? Unsaved notebook changes may be lost.",
                defaultValue = null,
            )
        }

        override fun onPopupPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.PopupPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
            val allowed = prompt.targetUri
                ?.let { UrlPolicy.forTopLevelNavigation(it) is Urls.Check.Valid } == true
            diagnostics.record("popup_prompt", "allowed=$allowed")
            return GeckoResult.fromValue(
                prompt.confirm(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            )
        }

        override fun onAuthPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.AuthPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
            diagnostics.record("http_auth_prompt_denied", "no_credentials_collected")
            return GeckoResult.fromValue(prompt.dismiss())
        }

        private fun holdJsPrompt(
            kind: PendingJsPrompt.Kind,
            prompt: GeckoSession.PromptDelegate.BasePrompt,
            title: String?,
            message: String?,
            defaultValue: String?,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            pendingJsPrompt?.let { old ->
                old.result.complete(old.prompt.dismiss())
            }
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            pendingJsPrompt = PendingJsPrompt(
                requestId = requestIds.getAndIncrement(),
                kind = kind,
                title = title,
                message = message,
                defaultValue = defaultValue,
                prompt = prompt,
                result = result,
            )
            publish()
            return result
        }
    }

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<out String>?,
            callback: GeckoSession.PermissionDelegate.Callback,
        ) {
            diagnostics.record("android_permission_denied", "requested=${permissions?.joinToString(",") ?: "unknown"}")
            callback.reject()
        }

        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int>? {
            diagnostics.record("content_permission_denied", "type=${perm.permission}")
            return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback,
        ) {
            diagnostics.record("media_permission_denied", "origin=${Urls.originOf(uri)}")
            callback.reject()
        }
    }

    private companion object {
        const val KEY_LAST_URL = "last_url"
        const val KEY_LAST_VERIFIED = "last_verified_at"
    }
}

private class NetworkMonitor(
    context: Context,
    private val onValidatedChanged: (Boolean) -> Unit,
) {
    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
    private var lastValidated: Boolean? = null
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = evaluate()

        override fun onLost(network: Network) = evaluate()

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) = evaluate()
    }

    fun start() {
        if (registered) return
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(callback)
            registered = true
            evaluate()
        }
    }

    fun stop() {
        if (!registered) return
        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        registered = false
    }

    private fun evaluate() {
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        if (lastValidated == validated) return
        lastValidated = validated
        onValidatedChanged(validated)
    }
}
