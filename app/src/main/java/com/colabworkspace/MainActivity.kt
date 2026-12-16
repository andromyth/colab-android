package com.colabworkspace

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.colabworkspace.browser.PendingDownload
import com.colabworkspace.browser.PendingFilePrompt
import com.colabworkspace.ui.ColabWorkspaceTheme
import com.colabworkspace.ui.WorkspaceRoute
import org.mozilla.geckoview.GeckoSession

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
    private var filePromptId: Long? = null
    private var downloadRequestId: Long? = null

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
        // Android 11+ reports IME insets, so Compose can reserve the keyboard as
        // layout space. On Android 10 (minSdk 29) IME insets are not reported,
        // so keep the classic decor-fits-window behaviour where adjustResize
        // shrinks the window instead of letting the keyboard cover the page.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            enableEdgeToEdge()
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
        }
        app.browser.ensureSession()
        app.browser.handleIntent(intent)

        setContent {
            ColabWorkspaceTheme {
                WorkspaceRoute(
                    browser = app.browser,
                    diagnostics = app.diagnostics,
                    trials = app.trials,
                    isInPip = isInPip,
                    onPickFile = ::launchFilePicker,
                    onSaveDownload = ::launchDownloadPicker,
                    onOpenChrome = ::openInChrome,
                    onOpenWebViewBaseline = ::openWebViewBaseline,
                    onOpenBatterySettings = ::openBatterySettings,
                    onEnterPip = ::enterPip,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        app.browser.handleIntent(intent)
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
        app.browser.setForeground(true)
    }

    private fun launchFilePicker(pending: PendingFilePrompt) {
        filePromptId = pending.requestId
        if (pending.capture != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE) {
            app.diagnostics.record(
                "file_prompt_capture_ignored",
                "capture=${pending.capture} camera_not_requested",
            )
        }
        when (pending.type) {
            GeckoSession.PromptDelegate.FilePrompt.Type.SINGLE ->
                singleFilePicker.launch(mimeTypes(pending))
            GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE ->
                multipleFilePicker.launch(mimeTypes(pending))
            GeckoSession.PromptDelegate.FilePrompt.Type.FOLDER ->
                folderPicker.launch(null)
            else -> {
                app.browser.cancelFilePrompt(pending.requestId)
                filePromptId = null
            }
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
        val declared = pending.mimeTypes
            ?.filter { it.isNotBlank() && it.length <= 120 }
            ?.toTypedArray()
        return if (declared.isNullOrEmpty()) arrayOf("*/*") else declared
    }

    private fun launchDownloadPicker(pending: PendingDownload) {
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

    private fun openInChrome() {
        val url = app.browser.state.value.currentUrl
        val chrome = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(CHROME_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val installed = packageManager.resolveActivity(chrome, PackageManager.MATCH_DEFAULT_ONLY) != null
        if (!installed) {
            toast("Chrome is not installed. The WebView baseline is available from the menu.")
            return
        }
        try {
            startActivity(chrome)
            app.diagnostics.record("chrome_comparison_opened", "user_action")
        } catch (_: ActivityNotFoundException) {
            toast("Chrome could not be opened.")
        }
    }

    private fun openWebViewBaseline() {
        startActivity(Intent(this, com.colabworkspace.browser.BaselineWebViewActivity::class.java))
    }

    private fun openBatterySettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast("Battery settings are not available on this device.")
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
        }
        try {
            enterPictureInPictureMode(builder.build())
        } catch (_: IllegalStateException) {
            toast("Picture-in-picture is not available right now.")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val CHROME_PACKAGE = "com.android.chrome"
    }
}
