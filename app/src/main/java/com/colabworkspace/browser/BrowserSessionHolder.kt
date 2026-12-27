package com.colabworkspace.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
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
import org.mozilla.geckoview.WebExtension
import org.json.JSONObject
import java.lang.ref.WeakReference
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

data class PopupViewState(
    val url: String = "",
    val title: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val depth: Int = 1,
)

data class BrowserViewState(
    val session: SessionSnapshot,
    val currentUrl: String = UrlPolicy.COLAB_HOME,
    val pageTitle: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val isFullScreen: Boolean = false,
    val isForeground: Boolean = false,
    val desktopViewport: Boolean = false,
    val popup: PopupViewState? = null,
    val pendingFilePrompt: PendingFilePrompt? = null,
    val pendingDownload: PendingDownload? = null,
    val pendingJsPrompt: PendingJsPrompt? = null,
    val message: UiMessage? = null,
    val browserError: String? = null,
    val editorReady: Boolean = false,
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
    private val requestIds = AtomicLong(SystemClock.elapsedRealtimeNanos())
    private val messageIds = AtomicLong(1)

    private val _state = MutableStateFlow(BrowserViewState(session = stateMachine.current()))
    val state: StateFlow<BrowserViewState> = _state.asStateFlow()

    private class PopupEntry(
        val session: GeckoSession,
        var url: String,
        var title: String? = null,
        var canGoBack: Boolean = false,
        var canGoForward: Boolean = false,
        var isLoading: Boolean = false,
        var isAuth: Boolean = false,
    )

    private var session: GeckoSession? = null
    private val popupSessions = ArrayList<PopupEntry>()
    private var currentView: WeakReference<GeckoView>? = null
    private var currentUrl: String = UrlPolicy.COLAB_HOME
    private var startup = StartupNavigation(UrlPolicy.COLAB_HOME)
    private var foreground = false
    private var notebookPort: WebExtension.Port? = null
    private var backgroundPriority = false
    private var desktopViewport: Boolean = prefs.getBoolean(KEY_DESKTOP_VIEWPORT, false)

    @Volatile
    private var pendingFilePrompt: PendingFilePrompt? = null
    private var pendingFilePromptOwner: GeckoSession? = null

    @Volatile
    private var pendingDownload: PendingDownload? = null

    @Volatile
    private var pendingJsPrompt: PendingJsPrompt? = null
    private var pendingJsPromptOwner: GeckoSession? = null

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

    val hasSession: Boolean get() = session != null
    val lastNotebook: String? get() = prefs.getString(KEY_LAST_URL, null)
        ?.let(UrlPolicy::restorableNotebookUrl)?.takeUnless { it == UrlPolicy.COLAB_HOME }

    @Synchronized
    private fun ensureSession(initial: String = UrlPolicy.COLAB_HOME): GeckoSession {
        session?.let { return it }

        val settings = GeckoSessionSettings.Builder()
            .userAgentMode(userAgentModeFor(desktopViewport))
            .viewportMode(viewportModeFor(desktopViewport))
            .suspendMediaWhenInactive(false)
            .allowJavascript(true)
            .useTrackingProtection(false)
            .build()

        val newSession = GeckoSession(settings)
        attachDelegates(newSession)
        newSession.open(runtime)
        session = newSession
        if (backgroundPriority) newSession.setPriorityHint(GeckoSession.PRIORITY_HIGH)

        startup = StartupNavigation(initial)
        currentUrl = initial
        stateMachine.onProcessRestored(initial, null)
        _state.update {
            it.copy(
                currentUrl = initial,
                isLoading = true,
                session = stateMachine.current(),
                desktopViewport = desktopViewport,
            )
        }

        diagnostics.record(
            "session_opened",
            "engine=GeckoView initial_origin=${Urls.originOf(initial)} desktop_ua=$desktopViewport desktop_viewport=$desktopViewport",
        )
        // The bundled, origin-limited extension sends only action outcomes.
        // Browser startup continues even if the extension cannot be installed.
        fun finishInitialNavigation() {
            if (session !== newSession || !newSession.isOpen) return
            val url = startup.takeInitial() ?: return
            newSession.loadUri(url)
        }
        mainHandler.postDelayed({ finishInitialNavigation() }, 3000)
        runtime.webExtensionController.ensureBuiltIn(
            "resource://android/assets/notebook-controls/", "notebook-controls@colabworkspace.local"
        ).accept({ extension ->
            if (extension != null) newSession.webExtensionController.setMessageDelegate(
                extension, object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        notebookPort = port
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onDisconnect(port: WebExtension.Port) {
                                if (notebookPort === port) notebookPort = null
                            }
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                if (notebookPort !== port) return
                                val reply = message as? JSONObject ?: return
                                val action = reply.optString("action")
                                if (action == "editorReady") {
                                    if (reply.optBoolean("handled") && currentOrigin() == "https://colab.research.google.com") {
                                        _state.update { it.copy(editorReady = true) }
                                        saveLastUrl(verified = true)
                                    }
                                    return
                                }
                                if (!reply.optBoolean("handled")) fallbackNotebookAction(action)
                            }
                        })
                    }
                }, "notebookControls"
            )
            finishInitialNavigation()
        }, {
            diagnostics.record("notebook_controls_unavailable", "extension_install_failed")
            finishInitialNavigation()
        })
        return newSession
    }

    /** GeckoView requires explicit release before a different session is set. */
    private fun bindView(view: GeckoView, target: GeckoSession?) {
        if (view.session === target) return
        if (view.session != null) view.releaseSession()
        if (target != null) view.setSession(target)
    }

    fun attach(view: GeckoView) {
        val active = activeSession()
        currentView?.get()?.let { previous ->
            if (previous !== view) bindView(previous, null)
        }
        currentView = WeakReference(view)
        bindView(view, active)
        view.setDynamicToolbarMaxHeight(0)
    }

    fun detach(view: GeckoView) {
        if (currentView?.get() === view) currentView = null
        bindView(view, null)
    }

    fun configurationChanged(config: Configuration) {
        if (session != null) runtime.configurationChanged(config)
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
        val topPopup = popupSessions.lastOrNull()
        if (topPopup != null) {
            if (topPopup.canGoBack) {
                topPopup.session.goBack()
            } else {
                closePopup(topPopup.session, "back")
            }
            return
        }
        session?.goBack()
    }

    fun goForward() {
        val topPopup = popupSessions.lastOrNull()
        if (topPopup != null) {
            topPopup.session.goForward()
        } else {
            session?.goForward()
        }
    }

    fun reload() {
        diagnostics.record("reload_user_initiated", "origin=${Urls.originOf(currentUrl)}")
        val target = ensureSession()
        if (!target.isOpen) {
            // Gecko explicitly closes a session on renderer crash/kill. reload()
            // cannot resurrect its window. Reopen only after the user's request.
            val retry = UrlPolicy.restorableNotebookUrl(currentUrl)
                ?: prefs.getString(KEY_LAST_URL, null)?.let(UrlPolicy::restorableNotebookUrl)
                ?: UrlPolicy.COLAB_HOME
            reopenNotebook(target, retry)
        } else if (!startup.hasPage || UrlPolicy.isBlankPage(currentUrl)) {
            loadChecked(UrlPolicy.restorableNotebookUrl(currentUrl) ?: UrlPolicy.COLAB_HOME)
        } else if (_state.value.session.browser.status == com.colabworkspace.session.SessionStatus.ERROR) {
            // A failed load may leave a blank/error document as the current page.
            // Retry the intended notebook URL rather than reloading that blank page.
            val retry = UrlPolicy.restorableNotebookUrl(currentUrl)
            if (retry != null) target.loadUri(retry) else target.reload()
        } else target.reload()
    }

    private fun reopenNotebook(target: GeckoSession, url: String) {
        closeAllPopups("recover_renderer")
        notebookPort = null
        dismissPromptsFor(target)
        publish()
        val view = currentView?.get()
        view?.let { bindView(it, null) }
        startup.cancel()
        target.open(runtime)
        if (backgroundPriority) target.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        view?.let { bindView(it, target) }
        currentUrl = url
        _state.update { it.copy(currentUrl = url, browserError = null, isLoading = true, editorReady = false) }
        target.loadUri(url)
        diagnostics.record("renderer_reopened", "origin=${Urls.originOf(url)}")
    }

    fun reloadPopup() {
        val topPopup = popupSessions.lastOrNull() ?: return
        diagnostics.record("popup_reload", "origin=${Urls.originOf(topPopup.url) ?: "blank"}")
        topPopup.session.reload()
    }

    fun stopLoading() {
        val topPopup = popupSessions.lastOrNull()
        if (topPopup != null) {
            topPopup.session.stop()
        } else {
            session?.stop()
        }
    }

    fun closeTopPopup() {
        val topPopup = popupSessions.lastOrNull() ?: return
        closePopup(topPopup.session, "user")
    }

    fun setDesktopViewport(enabled: Boolean) {
        if (desktopViewport == enabled) return
        desktopViewport = enabled
        prefs.edit().putBoolean(KEY_DESKTOP_VIEWPORT, enabled).apply()
        session?.settings?.apply {
            userAgentMode = userAgentModeFor(enabled)
            viewportMode = viewportModeFor(enabled)
        }
        popupSessions.forEach {
            it.session.settings.userAgentMode = userAgentModeFor(enabled)
            it.session.settings.viewportMode = viewportModeFor(enabled)
        }
        diagnostics.record("viewport_mode_changed", "desktop=$enabled")
        _state.update { it.copy(desktopViewport = enabled) }
    }

    fun exitFullScreen() {
        activeSession().exitFullScreen()
        _state.update { it.copy(isFullScreen = false) }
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

    fun setBackgroundPriority(enabled: Boolean) {
        backgroundPriority = enabled
        session?.setPriorityHint(if (enabled) GeckoSession.PRIORITY_HIGH else GeckoSession.PRIORITY_DEFAULT)
        diagnostics.record("background_priority", "enabled=$enabled")
    }

    fun checkEditor() {
        if (currentOrigin() != "https://colab.research.google.com" || popupSessions.isNotEmpty()) return
        runCatching { notebookPort?.postMessage(JSONObject().put("action", "editorReady")) }
    }

    fun notebookAction(action: String) {
        if (currentOrigin() != "https://colab.research.google.com" || popupSessions.isNotEmpty()) {
            publishMessage("Open a Colab notebook first.")
            return
        }
        if (action in setOf("notebook", "run", "runAll", "up", "down", "left", "right", "fit", "normal", "connect", "copyDrive", "runtimeMenu", "fileMenu", "addCode", "interrupt")) {
            val port = notebookPort
            if (port != null && runCatching { port.postMessage(JSONObject().put("action", action)) }.isSuccess) return
        }
        fallbackNotebookAction(action)
    }

    private fun fallbackNotebookAction(action: String) {
        if (currentOrigin() != "https://colab.research.google.com" || popupSessions.isNotEmpty()) return
        when (action) {
            "run" -> {
                if (sendKey(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON))
                    publishMessage("Run cell requested. Verify the selected cell output.")
                else publishMessage("Select a code cell in Notebook and try Run cell again.")
            }
            "runAll" -> {
                if (sendKey(KeyEvent.KEYCODE_F9, KeyEvent.META_CTRL_ON))
                    publishMessage("Run all requested. Verify execution in the notebook.")
                else publishMessage("Open the Notebook editor and try Run all again.")
            }
            "up" -> sendKey(KeyEvent.KEYCODE_PAGE_UP)
            "down" -> sendKey(KeyEvent.KEYCODE_PAGE_DOWN)
            "left", "right" -> publishMessage("Try Fit to show the toolbar, or swipe sideways in the page.")
            "fit", "normal" -> publishMessage("Fit controls unavailable. Use More → Switch to desktop layout, or open in your browser.")
            "notebook" -> publishMessage("Tap Notebook or close Gemini with × to reveal the cells.")
            else -> publishMessage("This control was not available on the current page. Try Fit, then the Colab menu.")
        }
    }

    fun sendKey(keyCode: Int, metaState: Int = 0): Boolean {
        val view = currentView?.get() ?: return false
        if (!view.hasFocus()) {
            if (!view.requestFocus()) {
                publishMessage("Tap the notebook editor first.")
                return false
            }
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
        pendingFilePromptOwner = null
        publish()
        return pending
    }

    fun confirmFilePrompt(requestId: Long, uris: Array<Uri>) {
        val pending = pendingFilePrompt
        if (pending?.requestId != requestId) return
        pendingFilePrompt = null
        pendingFilePromptOwner = null
        // A selection is not proof of a completed upload. Give the originating
        // Gecko prompt exactly one response; never retry a completed result.
        val response = runCatching { pending.prompt.confirm(app, uris) }
            .getOrElse {
                diagnostics.record("file_prompt_failed", "confirm_error")
                publishMessage("The selected file could not be opened by the browser. Select it again.")
                pending.prompt.dismiss()
            }
        pending.result.complete(response)
        publish()
    }

    fun cancelFilePrompt(requestId: Long) {
        val pending = pendingFilePrompt
        if (pending?.requestId != requestId) return
        pendingFilePrompt = null
        pendingFilePromptOwner = null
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
        pendingJsPromptOwner = null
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
        pendingJsPromptOwner = null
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
        if (session == null) {
            ensureSession(url)
            return
        }
        val target = ensureSession()
        startup.cancel()
        closeAllPopups("navigate")
        currentUrl = url
        _state.update { it.copy(currentUrl = url, editorReady = false, isLoading = true) }
        if (target.isOpen) target.loadUri(url) else reopenNotebook(target, url)
    }

    private fun activeSession(): GeckoSession = popupSessions.lastOrNull()?.session ?: ensureSession()

    private fun attachDelegates(target: GeckoSession) {
        target.setNavigationDelegate(navigationDelegate)
        target.setProgressDelegate(progressDelegate)
        target.setContentDelegate(contentDelegate)
        target.setPromptDelegate(promptDelegate)
        target.setPermissionDelegate(permissionDelegate)
    }

    private fun userAgentModeFor(desktop: Boolean): Int =
        if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        else GeckoSessionSettings.USER_AGENT_MODE_MOBILE

    private fun viewportModeFor(desktop: Boolean): Int =
        if (desktop) {
            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun openPopupSession(initialUri: String): GeckoSession {
        val popupSettings = GeckoSessionSettings.Builder()
            .userAgentMode(userAgentModeFor(desktopViewport))
            .viewportMode(viewportModeFor(desktopViewport))
            .suspendMediaWhenInactive(false)
            .allowJavascript(true)
            .useTrackingProtection(false)
            .build()

        // GeckoView requires onNewSession to return a freshly constructed,
        // unopened GeckoSession so it can attach window.opener and load the
        // target URI without destroying the parent notebook session.
        // Never manufacture a new auth navigation or reload the opener.
        val popup = GeckoSession(popupSettings)
        attachDelegates(popup)
        val url = if (initialUri.isEmpty()) "about:blank" else initialUri
        val entry = PopupEntry(
            session = popup,
            url = url,
            isAuth = Urls.originOf(url) == AUTH_ORIGIN,
        )
        popupSessions.add(entry)
        mainHandler.post {
            if (popupSessions.lastOrNull()?.session === popup) {
                currentView?.get()?.let { view -> bindView(view, popup) }
            }
        }
        diagnostics.record(
            "popup_opened",
            "origin=${Urls.originOf(entry.url) ?: "blank"} depth=${popupSessions.size} auth=${entry.isAuth}",
        )
        publish()
        return popup
    }

    private fun closePopup(target: GeckoSession, reason: String) {
        runOnMain {
            val index = popupSessions.indexOfFirst { it.session === target }
            if (index == -1) return@runOnMain
            val removed = popupSessions.removeAt(index)
            dismissPromptsFor(removed.session)
            val next = popupSessions.lastOrNull()?.session ?: session
            currentView?.get()?.let { view ->
                if (view.session === removed.session) {
                    bindView(view, next)
                }
            }
            runCatching {
                if (removed.session.isOpen) {
                    removed.session.close()
                }
            }
            diagnostics.record("popup_closed", "reason=$reason depth=${popupSessions.size}")
            publish()
        }
    }

    private fun closeAllPopups(reason: String) {
        runOnMain {
            val entries = popupSessions.toList().asReversed()
            entries.forEach { closePopup(it.session, reason) }
        }
    }

    private fun dismissPromptsFor(owner: GeckoSession) {
        if (pendingJsPromptOwner === owner) {
            pendingJsPrompt?.let { pending ->
                pendingJsPrompt = null
                pendingJsPromptOwner = null
                runCatching {
                    val response = when (pending.kind) {
                        PendingJsPrompt.Kind.BEFORE_UNLOAD ->
                            (pending.prompt as GeckoSession.PromptDelegate.BeforeUnloadPrompt)
                                .confirm(AllowOrDeny.DENY)
                        else -> pending.prompt.dismiss()
                    }
                    pending.result.complete(response)
                }
            }
        }
        if (pendingFilePromptOwner === owner) {
            pendingFilePrompt?.let { pending ->
                pendingFilePrompt = null
                pendingFilePromptOwner = null
                runCatching { pending.result.complete(pending.prompt.dismiss()) }
            }
        }
    }

    private fun findPopup(target: GeckoSession): PopupEntry? =
        popupSessions.firstOrNull { it.session === target }

    private fun popupViewState(): PopupViewState? {
        val top = popupSessions.lastOrNull() ?: return null
        return PopupViewState(
            url = top.url,
            title = top.title,
            canGoBack = top.canGoBack,
            canGoForward = top.canGoForward,
            isLoading = top.isLoading,
            depth = popupSessions.size,
        )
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
                desktopViewport = desktopViewport,
                popup = popupViewState(),
                pendingFilePrompt = pendingFilePrompt,
                pendingDownload = pendingDownload,
                pendingJsPrompt = pendingJsPrompt,
            )
        }
    }

    private fun saveLastUrl(verified: Boolean) {
        // Do not persist an OAuth redirect or its query/fragment.
        val safeUrl = UrlPolicy.restorableNotebookUrl(currentUrl) ?: return
        if (safeUrl == UrlPolicy.COLAB_HOME) return
        val editor = prefs.edit().putString(KEY_LAST_URL, safeUrl)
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
            if (session === this@BrowserSessionHolder.session) {
                if (!startup.observe(url)) return
                currentUrl = url
                stateMachine.recordLocation(url)
                _state.update { it.copy(currentUrl = url, session = stateMachine.current(),
                    editorReady = it.editorReady && it.currentUrl.substringBefore('#') == url.substringBefore('#')) }
            } else {
                findPopup(session)?.let { entry ->
                    entry.url = url
                    val origin = Urls.originOf(url)
                    if (origin == AUTH_ORIGIN) entry.isAuth = true
                    // A Colab URL is not proof of completed consent. Keep
                    // the popup alive until the website closes it or the user
                    // explicitly returns. Preserve the notebook and its job.
                    publish()
                }
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (session === this@BrowserSessionHolder.session) {
                _state.update { it.copy(canGoBack = canGoBack) }
            } else {
                findPopup(session)?.let { entry ->
                    entry.canGoBack = canGoBack
                    publish()
                }
            }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (session === this@BrowserSessionHolder.session) {
                _state.update { it.copy(canGoForward = canGoForward) }
            } else {
                findPopup(session)?.let { entry ->
                    entry.canGoForward = canGoForward
                    publish()
                }
            }
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            return when (val check = UrlPolicy.forTopLevelNavigation(request.uri)) {
                // Same-tab redirects must remain in the originating browsing
                // context. Genuine window.open uses onNewSession below.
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
            return when (val check = UrlPolicy.forPopupRequest(uri)) {
                is Urls.Check.Valid -> {
                    if (popupSessions.size >= MAX_POPUPS) {
                        diagnostics.record("popup_blocked", "popup_limit_reached")
                        publishMessage("Too many popup windows are open. Close the current popup first.")
                        return GeckoResult.fromValue(null)
                    }
                    GeckoResult.fromValue(openPopupSession(check.url))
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
            if (session === this@BrowserSessionHolder.session) {
                if (uri != null && UrlPolicy.isBlankPage(uri)) return null
                diagnostics.record(
                    "load_error",
                    "category=${error.category} code=${error.code} origin=${origin ?: "unknown"}",
                )
                stateMachine.onPageStop(false)
                _state.update { it.copy(isLoading = false, session = stateMachine.current(),
                    browserError = "Page load failed (category ${error.category}, code ${error.code}).") }
            } else {
                diagnostics.record(
                    "popup_load_error",
                    "category=${error.category} code=${error.code} origin=${origin ?: "unknown"}",
                )
                findPopup(session)?.let { entry ->
                    entry.isLoading = false
                    publish()
                }
            }
            publishMessage("The page could not load (error ${error.code}). TLS errors are not bypassed.")
            return null
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (session === this@BrowserSessionHolder.session) {
                if (!startup.observe(url)) return
                notebookPort = null
                currentUrl = url
                stateMachine.onPageStart(url)
                _state.update {
                    it.copy(
                        currentUrl = url,
                        isLoading = true,
                        browserError = null,
                        editorReady = false,
                        session = stateMachine.current(),
                    )
                }
                diagnostics.record("page_start", "origin=${Urls.originOf(url)}")
            } else {
                findPopup(session)?.let { entry ->
                    entry.url = url
                    entry.isLoading = true
                    if (Urls.originOf(url) == AUTH_ORIGIN) entry.isAuth = true
                    publish()
                }
                diagnostics.record("popup_page_start", "origin=${Urls.originOf(url) ?: "blank"}")
            }
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (session === this@BrowserSessionHolder.session) {
                if (!startup.hasPage) return
                stateMachine.onPageStop(success)
                _state.update {
                    it.copy(
                        isLoading = false,
                        browserError = if (success) null else it.browserError ?: "The page did not finish loading.",
                        session = stateMachine.current(),
                    )
                }
                if (success && _state.value.editorReady) saveLastUrl(verified = true)
                diagnostics.record(
                    "page_stop",
                    "success=$success origin=${Urls.originOf(currentUrl)}",
                )
            } else {
                val entry = findPopup(session)
                if (entry != null) {
                    entry.isLoading = false
                    publish()
                }
                diagnostics.record(
                    "popup_page_stop",
                    "success=$success origin=${entry?.url?.let { Urls.originOf(it) } ?: "blank"}",
                )
            }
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
            if (session === this@BrowserSessionHolder.session) {
                _state.update { it.copy(pageTitle = title) }
            } else {
                findPopup(session)?.let { entry ->
                    entry.title = title
                    publish()
                }
            }
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            _state.update { it.copy(isFullScreen = fullScreen) }
        }

        override fun onCloseRequest(session: GeckoSession) {
            if (findPopup(session) != null) {
                closePopup(session, "window_close")
            } else {
                publishMessage("The page requested to close the workspace tab.")
            }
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
            if (findPopup(session) != null) {
                diagnostics.record("popup_renderer_crash", "state=content_process_crashed")
                closePopup(session, "renderer_crash")
                publishMessage("The popup window crashed. Returned to your notebook.")
                return
            }
            if (session !== this@BrowserSessionHolder.session) return
            notebookPort = null
            dismissPromptsFor(session)
            publish()
            diagnostics.record("renderer_crash", "state=content_process_crashed")
            stateMachine.onRendererCrash("crashed")
            _state.update { it.copy(session = stateMachine.current(), isLoading = false,
                browserError = "The browser renderer crashed. Reload reopens the session.") }
            publishMessage("The renderer crashed. Reload the notebook to restore the page.")
        }

        override fun onKill(session: GeckoSession) {
            if (findPopup(session) != null) {
                diagnostics.record("popup_renderer_kill", "state=content_process_killed")
                closePopup(session, "renderer_kill")
                publishMessage("The popup window was stopped by the system. Returned to your notebook.")
                return
            }
            if (session !== this@BrowserSessionHolder.session) return
            notebookPort = null
            dismissPromptsFor(session)
            publish()
            diagnostics.record("renderer_kill", "state=content_process_killed")
            stateMachine.onRendererCrash("killed")
            _state.update { it.copy(session = stateMachine.current(), isLoading = false,
                browserError = "Android stopped the renderer. Reload reopens the session.") }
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
            pendingFilePromptOwner = session
            diagnostics.record("file_prompt", "type=${prompt.type}")
            publish()
            return result
        }

        override fun onAlertPrompt(
            session: GeckoSession,
            prompt: GeckoSession.PromptDelegate.AlertPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            return holdJsPrompt(
                owner = session,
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
                owner = session,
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
                owner = session,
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
                owner = session,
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
            val allowed = UrlPolicy.forPopupRequest(prompt.targetUri) is Urls.Check.Valid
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
            owner: GeckoSession,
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
            pendingJsPromptOwner = owner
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
        const val KEY_DESKTOP_VIEWPORT = "desktop_viewport"
        const val MAX_POPUPS = 4
        const val AUTH_ORIGIN = "https://accounts.google.com"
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
