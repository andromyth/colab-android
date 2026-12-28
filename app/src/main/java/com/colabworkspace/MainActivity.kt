package com.colabworkspace

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import androidx.compose.runtime.LaunchedEffect
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.colabworkspace.session.BackgroundSessionService
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.colabworkspace.browser.PendingDownload
import com.colabworkspace.browser.PendingFilePrompt
import com.colabworkspace.ui.ColabWorkspaceTheme
import com.colabworkspace.ui.WorkspaceRoute
import com.colabworkspace.ui.WorkspaceHome
import com.colabworkspace.util.UploadMimeTypes
import org.mozilla.geckoview.GeckoSession
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.ConnectionResult
import com.colabworkspace.drive.DriveAuthorizationStatus
import com.colabworkspace.drive.DriveController

/**
 * Single foreground surface for the workspace.
 *
 * The GeckoSession lives in [ColabWorkspaceApp]; this Activity only hosts a view.
 * Configuration changes therefore never create a second browser session, and
 * PiP keeps the same page alive.
 */
class MainActivity : ComponentActivity() {

    private val app: ColabWorkspaceApp
        get() = application as ColabWorkspaceApp

    private var isInPip by mutableStateOf(false)
    private var floatAfterStart by mutableStateOf(false)

    private fun floatNotebook() {
        val page = app.browser.state.value
        if (section != "notebooks" || page.popup != null || !page.editorReady ||
            page.pendingJsPrompt != null || page.pendingFilePrompt != null ||
            page.pendingDownload != null || !page.isForeground || isInPictureInPictureMode) {
            toast("Return to a loaded notebook and choose Actions → Float notebook.")
            return
        }
        val opened = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            runCatching {
                enterPictureInPictureMode(PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(3, 4)).build())
            }.getOrDefault(false)
        app.diagnostics.record("notebook_float", "accepted=$opened")
        if (!opened) toast("Floating window unavailable. Check picture-in-picture permission in app settings.")
    }
    private var filePromptId: Long? = null
    private var downloadRequestId: Long? = null
    private var section by mutableStateOf("home")
    private fun returnToWorkspace() {
        section = if (app.browser.hasSession) "notebooks" else "home"
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startBackgroundMode()
        else { floatAfterStart = false; toast("Enable notifications to use background mode with a visible Stop control.") }
    }

    private fun startBackgroundMode() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, BackgroundSessionService::class.java).apply {
                action = BackgroundSessionService.START
            })
        }.onFailure { floatAfterStart = false; toast("Background mode could not start. Return to the app and try again.") }
    }

    private fun toggleBackgroundMode() {
        if (BackgroundSessionService.running.value) {
            stopService(Intent(this, BackgroundSessionService::class.java))
        } else startBackgroundMode()
    }

    private val driveAccountPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            if (result.resultCode != Activity.RESULT_OK || name.isNullOrBlank() || type != "com.google") {
                app.drive.authError("No Google account selected.")
            } else requestDriveAuthorization(Account(name, "com.google"))
        }

    private val driveAuthorization =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val data = result.data
            if (data == null) {
                app.drive.authError(DriveAuthorizationStatus.message(null, result.resultCode != Activity.RESULT_OK))
                return@registerForActivityResult
            }
            // Google can supply an ApiException/status even for a cancelled
            // activity. Decode the result before classifying the failure.
            runCatching { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data) }
                .onSuccess { authorization ->
                    if (result.resultCode == Activity.RESULT_OK) acceptDriveAuthorization(authorization)
                    else app.drive.authError(DriveAuthorizationStatus.message(null, cancelled = true))
                }
                .onFailure { reportDriveAuthFailure(it, "consent", result.resultCode != Activity.RESULT_OK) }
        }

    private fun reportDriveAuthFailure(error: Throwable, stage: String, cancelled: Boolean = false) {
        val code = (error as? ApiException)?.statusCode
        app.diagnostics.record("drive_authorization_failed", "stage=$stage status=${code ?: "unknown"} cancelled=$cancelled")
        val label = if (stage == "consent") "Consent response" else "Authorization request"
        app.drive.authError("$label · " + DriveAuthorizationStatus.message(code, cancelled))
    }

    private fun acceptDriveAuthorization(result: AuthorizationResult) {
        val token = result.accessToken
        if (token.isNullOrBlank() || DriveController.SCOPE !in result.grantedScopes) {
            app.drive.authError("Google did not grant the required Drive file permission. Retry consent or use Drive directly.")
        } else app.drive.connect(token)
    }

    private fun connectDrive(choose: Boolean = false) {
        if (!app.drive.beginAuthorization()) return
        val services = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
        if (services != ConnectionResult.SUCCESS) {
            app.drive.authError("Google Play services unavailable (status $services). Update Play services or open Drive directly.")
            return
        }
        if (choose) {
            runCatching {
                driveAccountPicker.launch(AccountManager.newChooseAccountIntent(
                    null, null, arrayOf("com.google"), null, null, null, null
                ))
            }.onFailure { app.drive.authError("Account picker unavailable. Use Connect Google or the Drive app.") }
        } else requestDriveAuthorization(null)
    }

    private fun requestDriveAuthorization(account: Account?, retried: Boolean = false) {
        fun failed(error: Throwable) {
            if (DriveAuthorizationStatus.retryRequest((error as? ApiException)?.statusCode, retried) &&
                !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                app.diagnostics.record("drive_authorization_retry", "stage=request status=8")
                requestDriveAuthorization(account, retried = true)
            } else reportDriveAuthFailure(error, "request")
        }
        runCatching {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DriveController.SCOPE)))
                .apply { if (account != null) setAccount(account) }
                .build()
            Identity.getAuthorizationClient(this).authorize(request)
                .addOnSuccessListener { result ->
                    if (result.hasResolution()) {
                        val pending = result.pendingIntent
                        if (pending == null) app.drive.authError("Google returned a missing consent request. Retry.")
                        else runCatching {
                            driveAuthorization.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                        }.onFailure { reportDriveAuthFailure(it, "launch") }
                    } else acceptDriveAuthorization(result)
                }
                .addOnFailureListener { failed(it) }
                .addOnCanceledListener { app.drive.authError("Google authorization request cancelled.") }
        }.onFailure { failed(it) }
    }

    private fun openDriveDirectly() {
        openExternalUrl("https://drive.google.com/drive/my-drive", "Open Google Drive")
    }

    private fun openOAuthSettings() {
        openExternalUrl("https://console.cloud.google.com/apis/credentials", "Open Google Cloud OAuth settings")
    }

    private fun installedSigningSha1(): String = runCatching {
        @Suppress("DEPRECATION")
        val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val certs = info.signingInfo?.apkContentsSigners.orEmpty()
        certs.joinToString("\n") { signature ->
            java.security.MessageDigest.getInstance("SHA-1").digest(signature.toByteArray())
                .joinToString(":") { byte -> "%02X".format(byte.toInt() and 0xff) }
        }.ifBlank { "Unavailable" }
    }.getOrDefault("Unavailable")

    private val singleFilePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) cancelPendingFilePrompt() else completePendingFilePrompt(arrayOf(uri))
        }

    private val multipleFilePicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) {
                cancelPendingFilePrompt()
            } else {
                completePendingFilePrompt(uris.toTypedArray())
            }
        }

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) cancelPendingFilePrompt() else completePendingFilePrompt(arrayOf(uri))
        }

    private val saveDownloadPicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val requestId = downloadRequestId
            downloadRequestId = null
            if (requestId == null) return@registerForActivityResult
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                app.browser.saveDownload(requestId, uri)
            } else {
                app.browser.cancelDownload(requestId)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filePromptId = savedInstanceState?.getLong("file_prompt", -1L)?.takeIf { it >= 0 }
        downloadRequestId = savedInstanceState?.getLong("download_request", -1L)?.takeIf { it >= 0 }
        isInPip = isInPictureInPictureMode
        returnToWorkspace()
        savedInstanceState?.getString("workspace_section")?.let {
            if (it != "notebooks" || app.browser.hasSession) section = it
        }
        // Android 11+ reports IME insets, so Compose can reserve the keyboard as
        // layout space. On Android 10 (minSdk 29) IME insets are not reported,
        // so keep the classic decor-fits-window behaviour where adjustResize
        // shrinks the window instead of letting the keyboard cover the page.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            enableEdgeToEdge()
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
        }
        if (savedInstanceState == null && app.browser.handleIntent(intent)) section = "notebooks"

        setContent {
            ColabWorkspaceTheme {
                val state by app.browser.state.collectAsState()
                val backgroundRunning by BackgroundSessionService.running.collectAsState()
                LaunchedEffect(backgroundRunning, floatAfterStart, state.isForeground) {
                    if (floatAfterStart && backgroundRunning && state.isForeground) {
                        floatAfterStart = false
                        floatNotebook()
                    }
                }
                LaunchedEffect(floatAfterStart) {
                    if (floatAfterStart) {
                        kotlinx.coroutines.delay(30000)
                        floatAfterStart = false
                    }
                }
                // A pending browser prompt takes precedence over the other sections.
                val browserRequired = isInPip || state.isFullScreen || state.popup != null ||
                    state.pendingFilePrompt != null || state.pendingDownload != null || state.pendingJsPrompt != null
                when (if (browserRequired) "notebooks" else section) {
                    "home" -> WorkspaceHome(
                        browser = app.browser,
                        onSection = { section = it },
                        onExternal = ::openExternalBrowser,
                    )
                    "ai" -> com.colabworkspace.ai.AiScreen(app.ai, onBack = ::returnToWorkspace,
                        onFiles = { section = "files" },
                        onOpenColabModel = {
                            if (app.browser.loadUserInput("https://colab.research.google.com/github/andromyth/colab-android/blob/main/notebooks/Personal_AI.ipynb")) section = "notebooks"
                        },
                        backgroundRunning = backgroundRunning,
                        onBackground = ::toggleBackgroundMode)
                    "files" -> com.colabworkspace.drive.FilesScreen(app.ai, app.drive,
                        onBack = ::returnToWorkspace, onConnect = { connectDrive() },
                        onChooseAccount = { connectDrive(choose = true) },
                        onOpenDrive = ::openDriveDirectly, onOAuthSettings = ::openOAuthSettings,
                        signingSha1 = installedSigningSha1())
                    "diagnostics" -> com.colabworkspace.ui.DiagnosticsScreen(
                        app.browser, app.diagnostics, app.trials,
                        onBack = ::returnToWorkspace,
                        onOpenBatterySettings = {
                            runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$packageName"))) }
                                .onFailure { toast("Open Android Settings → Apps → Colab Workspace → Battery.") }
                        },
                    )
                    else -> WorkspaceRoute(
                        browser = app.browser,
                        isInPip = isInPip,
                        onPickFile = ::launchFilePicker,
                        onSaveDownload = ::launchDownloadPicker,
                        onOpenSection = { section = it },
                        onExternalBrowser = ::openExternalBrowser,
                        backgroundRunning = backgroundRunning,
                        onBackground = { floating ->
                            floatAfterStart = floating && !BackgroundSessionService.running.value
                            toggleBackgroundMode()
                        },
                        onFloat = ::floatNotebook,
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        filePromptId?.let { outState.putLong("file_prompt", it) }
        downloadRequestId?.let { outState.putLong("download_request", it) }
        outState.putString("workspace_section", section)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (app.browser.handleIntent(intent)) section = "notebooks"
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        app.browser.configurationChanged(newConfig)
    }

    override fun onResume() {
        super.onResume()
        app.browser.setForeground(true)
    }

    override fun onPause() {
        if (!isInPip) {
            app.browser.setForeground(false)
        }
        super.onPause()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPip = isInPictureInPictureMode
        app.diagnostics.record("picture_in_picture", "visible=$isInPip")
        app.browser.setForeground(isInPip || lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }

    private fun launchFilePicker(pending: PendingFilePrompt) {
        if (filePromptId == pending.requestId) return
        if (filePromptId != null) {
            app.browser.cancelFilePrompt(pending.requestId)
            toast("Another file selection is still open. Try again after it closes.")
            return
        }
        filePromptId = pending.requestId
        if (pending.capture != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE) {
            app.diagnostics.record(
                "file_prompt_capture_ignored",
                "capture=${pending.capture} camera_not_requested",
            )
        }
        try {
            when (pending.type) {
                GeckoSession.PromptDelegate.FilePrompt.Type.SINGLE ->
                    singleFilePicker.launch(mimeTypes(pending))
                GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE ->
                    multipleFilePicker.launch(mimeTypes(pending))
                GeckoSession.PromptDelegate.FilePrompt.Type.FOLDER ->
                    folderPicker.launch(null)
                else -> cancelPendingFilePrompt()
            }
        } catch (_: ActivityNotFoundException) {
            cancelPendingFilePrompt()
            toast("No compatible file picker is installed.")
        } catch (_: SecurityException) {
            cancelPendingFilePrompt()
            toast("File picker access was denied.")
        }
    }

    private fun completePendingFilePrompt(uris: Array<Uri>) {
        val requestId = filePromptId ?: return
        filePromptId = null
        app.browser.confirmFilePrompt(requestId, uris)
    }

    private fun cancelPendingFilePrompt() {
        val requestId = filePromptId ?: return
        filePromptId = null
        app.browser.cancelFilePrompt(requestId)
    }

    private fun mimeTypes(pending: PendingFilePrompt): Array<String> {
        return UploadMimeTypes.normalize(pending.mimeTypes)
    }

    private fun launchDownloadPicker(pending: PendingDownload) {
        if (downloadRequestId != null) return
        downloadRequestId = pending.requestId
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = safeMimeType(pending.mimeType)
            putExtra(Intent.EXTRA_TITLE, pending.fileName)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try {
            saveDownloadPicker.launch(intent)
        } catch (_: ActivityNotFoundException) {
            downloadRequestId = null
            app.browser.cancelDownload(pending.requestId)
            toast("No system file picker is available on this device.")
        }
    }

    private fun safeMimeType(mimeType: String): String {
        val pattern = Regex("^[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+$")
        return if (pattern.matches(mimeType)) mimeType else "application/octet-stream"
    }

    private fun openExternalBrowser() {
        val url = com.colabworkspace.browser.UrlPolicy.restorableNotebookUrl(app.browser.state.value.currentUrl)
            ?: com.colabworkspace.browser.UrlPolicy.COLAB_HOME
        openExternalUrl(url, "Open in browser")
    }

    private fun openExternalUrl(url: String, title: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val chooser = Intent.createChooser(intent, title).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java)),
        )
        try { startActivity(chooser) } catch (_: ActivityNotFoundException) {
            toast("No external browser is installed.")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
}
