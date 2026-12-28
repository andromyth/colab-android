package com.colabworkspace.ui

import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import com.colabworkspace.browser.UrlPolicy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.colabworkspace.browser.BrowserSessionHolder
import com.colabworkspace.browser.BrowserViewState
import com.colabworkspace.browser.PendingDownload
import com.colabworkspace.browser.PendingFilePrompt
import com.colabworkspace.browser.PendingJsPrompt
import com.colabworkspace.browser.PopupViewState
import com.colabworkspace.session.SessionSnapshot
import com.colabworkspace.session.SessionStatus
import com.colabworkspace.util.Urls
import kotlinx.coroutines.delay
import org.mozilla.geckoview.GeckoView
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Composable
fun WorkspaceHome(browser: BrowserSessionHolder, onSection: (String) -> Unit, onExternal: () -> Unit) {
    val last = browser.lastNotebook
    fun open(url: String) {
        if (browser.loadUserInput(url)) onSection("notebooks")
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Colab Workspace", style = MaterialTheme.typography.headlineMedium)
        if (browser.hasSession) {
            Button(onClick = { onSection("notebooks") }, modifier = Modifier.fillMaxWidth()) {
                Text("Return to open page")
            }
        } else if (last != null) {
            Button(onClick = { open(last) }, modifier = Modifier.fillMaxWidth()) {
                Text("Resume last notebook")
            }
        }
        Button(onClick = { open(UrlPolicy.COLAB_HOME) }, modifier = Modifier.fillMaxWidth()) {
            Text("Open Google Colab")
        }
        Button(onClick = { onSection("ai") }, modifier = Modifier.fillMaxWidth()) {
            Text("AI Models")
        }
        Button(onClick = { onSection("files") }, modifier = Modifier.fillMaxWidth()) {
            Text("Files & Drive")
        }
        TextButton(onClick = onExternal) { Text("Open in external browser") }
        TextButton(onClick = { onSection("diagnostics") }) { Text("Diagnostics") }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkspaceRoute(
    browser: BrowserSessionHolder,
    isInPip: Boolean,
    onPickFile: (PendingFilePrompt) -> Unit,
    onSaveDownload: (PendingDownload) -> Unit,
    onOpenSection: (String) -> Unit,
    onExternalBrowser: () -> Unit,
    backgroundRunning: Boolean,
    onBackground: (Boolean) -> Unit,
    onFloat: () -> Unit,
) {
    val state by browser.state.collectAsState()
    val config = LocalConfiguration.current
    val wide = config.screenWidthDp >= 680 && config.fontScale <= 1.2f
    val imeVisible = WindowInsets.isImeVisible
    // Android 11+ is edge-to-edge and reports IME insets, so the keyboard is
    // reserved as layout space here. Android 10 keeps the classic
    // adjustResize window, which already insets the content itself.
    val edgeToEdge = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val keyboard = LocalSoftwareKeyboardController.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showRunAllConfirm by rememberSaveable { mutableStateOf(false) }
    var showBackgroundConfirm by rememberSaveable { mutableStateOf(false) }
    var showReloadConfirm by rememberSaveable { mutableStateOf(false) }
    var reloadReason by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingViewport by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var headerExpanded by rememberSaveable { mutableStateOf(false) }
    var chromeHidden by rememberSaveable { mutableStateOf(false) }
    var launchedFilePromptId by rememberSaveable { mutableStateOf<Long?>(null) }

    val activePopup = state.popup
    val activeIsLoading = activePopup?.isLoading ?: state.isLoading
    val colab = Urls.originOf(state.currentUrl) == "https://colab.research.google.com"
    val notebookPage = colab && listOf("/drive/", "/github/", "/notebooks/", "/gist/").any {
        Urls.pathOf(state.currentUrl)?.startsWith(it) == true
    }
    val waiting = notebookPage && !state.editorReady && activePopup == null &&
        state.session.browser.status !in setOf(SessionStatus.ERROR, SessionStatus.OFFLINE, SessionStatus.AUTH_REQUIRED)
    var slow by remember(state.currentUrl, waiting, state.isLoading) { mutableStateOf(false) }
    LaunchedEffect(waiting, state.currentUrl, state.isLoading, activePopup != null, state.editorReady, state.isForeground) {
        if (colab && !state.editorReady && activePopup == null && state.isForeground) {
            repeat(10) {
                delay(1500)
                browser.checkEditor()
            }
            slow = true
            while (true) {
                delay(5000)
                browser.checkEditor()
            }
        }
    }

    LaunchedEffect(state.message?.id) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message.text)
        browser.clearMessage(message.id)
    }

    LaunchedEffect(state.pendingFilePrompt?.requestId) {
        val pending = state.pendingFilePrompt ?: return@LaunchedEffect
        if (launchedFilePromptId != pending.requestId) {
            launchedFilePromptId = pending.requestId
            onPickFile(pending)
        }
    }

    BackHandler(
        enabled = activePopup != null || chromeHidden || headerExpanded || state.canGoBack,
    ) {
        when {
            activePopup != null -> browser.goBack()
            chromeHidden -> chromeHidden = false
            headerExpanded -> headerExpanded = false
            state.canGoBack -> browser.goBack()
        }
    }

    if (isInPip || state.isFullScreen) {
        Box(modifier = Modifier.fillMaxSize()) {
            BrowserSurface(browser = browser)
            if (!isInPip) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .then(if (edgeToEdge) Modifier.statusBarsPadding() else Modifier)
                        .padding(12.dp),
                ) {
                    TextButton(
                        onClick = { browser.exitFullScreen() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text("Exit fullscreen")
                    }
                }
            }
        }
        return
    }

    if (chromeHidden && activePopup == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (edgeToEdge) Modifier.statusBarsPadding().navigationBarsPadding().imePadding() else Modifier),
        ) {
            BrowserSurface(browser = browser)
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = RoundedCornerShape(20.dp),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
            ) {
                TextButton(
                    onClick = { chromeHidden = false },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) {
                    Text("Controls", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        return
    }

    Scaffold(
        // The activity is edge-to-edge, so window insets are consumed here
        // explicitly. Layering Scaffold's default system-bar insets on top of
        // the IME inset shrank the web view twice and moved the page.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = if (edgeToEdge) Modifier.statusBarsPadding() else Modifier) {
                when {
                    imeVisible -> CompactImeBar(
                        popupActive = activePopup != null,
                        onClosePopup = { browser.closeTopPopup() },
                        onDone = { keyboard?.hide() },
                        onRun = if (activePopup == null && colab && state.editorReady) {
                            { browser.notebookAction("run") }
                        } else null,
                    )
                    activePopup != null -> PopupTopBar(
                        popup = activePopup,
                        onClose = { browser.closeTopPopup() },
                    )
                    else -> {
                        CompactTopBar(
                            state = state,
                            expanded = headerExpanded,
                            onToggleExpanded = { headerExpanded = !headerExpanded },
                            onToggleViewport = {
                                val next = !state.desktopViewport
                                pendingViewport = next
                                reloadReason = if (next) {
                                    "Switch to desktop layout and reload the notebook?"
                                } else {
                                    "Switch to mobile layout and reload the notebook?"
                                }
                                showReloadConfirm = true
                            },
                            onHideChrome = {
                                headerExpanded = false
                                chromeHidden = true
                            },
                            onOpenSection = onOpenSection,
                            onExternalBrowser = onExternalBrowser,
                        )
                        if (headerExpanded) {
                            UrlBar(
                                browser = browser,
                                state = state,
                                onSubmitted = { headerExpanded = false },
                            )
                            StatusStrip(
                                waiting = waiting,
                                snapshot = state.session,
                                desktopViewport = state.desktopViewport,
                            )
                        }
                    }
                }
                if (activeIsLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                    )
                } else {
                    HorizontalDivider()
                }
            }
        },
        bottomBar = {
            if (!imeVisible) {
                Column(
                    modifier = if (edgeToEdge) Modifier.navigationBarsPadding() else Modifier,
                ) {
                    HorizontalDivider()
                    if (activePopup == null) {
                        val isColab = Urls.originOf(state.currentUrl) == "https://colab.research.google.com"
                        val canUseNotebook = isColab && !state.isLoading &&
                            state.session.browser.status != SessionStatus.ERROR &&
                            state.session.browser.status != SessionStatus.OFFLINE
                        val askBackground = {
                            if (backgroundRunning) onBackground(false) else showBackgroundConfirm = true
                        }
                        val askReload = {
                            reloadReason = null
                            showReloadConfirm = true
                        }
                        // One row in a wide window preserves scarce vertical notebook space.
                        // Two rows on phones keep every action within the physical screen.
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            WorkspaceAction("Run cell", Modifier.weight(1f), canUseNotebook && state.editorReady) { browser.notebookAction("run") }
                            WorkspaceAction("Run all", Modifier.weight(1f), canUseNotebook && state.editorReady) { showRunAllConfirm = true }
                            WorkspaceAction("↑", Modifier.weight(.55f), canUseNotebook) { browser.notebookAction("up") }
                            WorkspaceAction("↓", Modifier.weight(.55f), canUseNotebook) { browser.notebookAction("down") }
                            NotebookActionsMenu(Modifier.weight(1f), browser, canUseNotebook, askReload, onExternalBrowser, onFloat, state.editorReady)
                            if (wide) {
                                WorkspaceAction("Editor", Modifier.weight(1f), canUseNotebook) { browser.notebookAction("notebook") }
                                WorkspaceAction("AI", Modifier.weight(.7f)) { onOpenSection("ai") }
                                WorkspaceAction("Drive", Modifier.weight(.8f)) { onOpenSection("files") }
                                WorkspaceAction(if (backgroundRunning) "Stop BG" else "BG", Modifier.weight(.8f), onClick = askBackground)
                            }
                        }
                        if (!wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            WorkspaceAction("Editor", Modifier.weight(1f), canUseNotebook) { browser.notebookAction("notebook") }
                            WorkspaceAction("AI Models", Modifier.weight(1f)) { onOpenSection("ai") }
                            WorkspaceAction("Drive", Modifier.weight(.8f)) { onOpenSection("files") }
                            WorkspaceAction(if (backgroundRunning) "Stop BG" else "Background", Modifier.weight(1.3f), onClick = askBackground)
                        }
                    }
                    if (activePopup != null || headerExpanded) BrowserToolbar(
                        state = state,
                        popup = activePopup,
                        browser = browser,
                        onReload = {
                            if (activePopup != null) {
                                browser.reloadPopup()
                            } else {
                                reloadReason = null
                                showReloadConfirm = true
                            }
                        },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                // Reserve the keyboard as real layout space so the web view is
                // sized to the visible area instead of being covered by the IME.
                .then(if (edgeToEdge) Modifier.imePadding() else Modifier),
        ) {
            state.pendingDownload?.let { pending ->
                DownloadDialog(
                    pending = pending,
                    onSave = { onSaveDownload(pending) },
                    onCancel = { browser.cancelDownload(pending.requestId) },
                )
            }
            state.pendingJsPrompt?.let { prompt ->
                JsPromptDialog(
                    prompt = prompt,
                    onAccept = { text -> browser.acceptJsPrompt(prompt.requestId, text) },
                    onReject = { browser.rejectJsPrompt(prompt.requestId) },
                )
            }
            if (!imeVisible && activePopup == null) {
                if (waiting) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Text(if (slow) "Colab editor not detected. You can keep waiting or try another view."
                                else "Opening Colab…", style = MaterialTheme.typography.bodyMedium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { onOpenSection("home") }) { Text("Home") }
                                if (slow) {
                                    TextButton(onClick = {
                                        pendingViewport = !state.desktopViewport
                                        reloadReason = "Switch layout and retry?"
                                        showReloadConfirm = true
                                    }) { Text(if (state.desktopViewport) "Try mobile" else "Try desktop") }
                                    TextButton(onClick = onExternalBrowser) { Text("Browser") }
                                }
                            }
                        }
                    }
                }
                when (state.session.browser.status) {
                    SessionStatus.AUTH_REQUIRED -> AuthBanner()
                    SessionStatus.ERROR -> ErrorBanner(
                        detail = state.browserError,
                        onOpenExternal = onExternalBrowser,
                        onReload = {
                            reloadReason = null
                            showReloadConfirm = true
                        },
                    )
                    SessionStatus.OFFLINE -> OfflineBanner(
                        onRetry = {
                            reloadReason = null
                            showReloadConfirm = true
                        },
                    )
                    else -> Unit
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                BrowserSurface(browser = browser)
            }
        }
    }

    if (showRunAllConfirm) AlertDialog(
        onDismissRequest = { showRunAllConfirm = false },
        title = { Text("Run all notebook cells?") },
        text = { Text("This requests execution of every code cell in the open Colab notebook. Review the code first.") },
        confirmButton = { TextButton(onClick = {
            showRunAllConfirm = false
            browser.notebookAction("runAll")
        }) { Text("Run all") } },
        dismissButton = { TextButton(onClick = { showRunAllConfirm = false }) { Text("Cancel") } },
    )
    if (showBackgroundConfirm) AlertDialog(
        onDismissRequest = { showBackgroundConfirm = false },
        title = { Text("Run in background?") },
        text = {
            Column {
                Text("Background mode raises app priority for up to two hours and uses more battery. Colab may still disconnect.")
                if (state.editorReady) {
                    Text("Float keeps the notebook visible over other apps. Expand the window to return.")
                    Button(onClick = {
                        showBackgroundConfirm = false
                        onBackground(true)
                    }, modifier = Modifier.fillMaxWidth()) { Text("Start and float notebook") }
                }
            }
        },
        confirmButton = { TextButton(onClick = {
            showBackgroundConfirm = false
            onBackground(false)
        }) { Text("Start without floating") } },
        dismissButton = { TextButton(onClick = { showBackgroundConfirm = false }) { Text("Cancel") } },
    )

    if (showReloadConfirm) {
        AlertDialog(
            onDismissRequest = {
                showReloadConfirm = false
                reloadReason = null
                pendingViewport = null
            },
            title = { Text("Reload this notebook?") },
            text = {
                val base = "Job state is unknown. Reloading can discard unsaved notebook edits. " +
                    "It does not run cells automatically."
                Text(reloadReason?.let { "$it\n\n$base" } ?: base)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showReloadConfirm = false
                        reloadReason = null
                        pendingViewport?.let(browser::setDesktopViewport)
                        pendingViewport = null
                        browser.reload()
                    },
                ) { Text("Reload") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showReloadConfirm = false
                        reloadReason = null
                        pendingViewport = null
                    },
                ) { Text("Cancel") }
            },
        )
    }

}

@Composable
private fun WorkspaceAction(label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)) {
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun NotebookActionsMenu(
    modifier: Modifier,
    browser: BrowserSessionHolder,
    notebookReady: Boolean,
    onReload: () -> Unit,
    onOpenExternal: () -> Unit,
    onFloat: () -> Unit,
    editorReady: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        WorkspaceAction("Actions", Modifier.fillMaxWidth()) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("Float notebook") }, enabled = notebookReady && editorReady,
                onClick = { expanded = false; onFloat() })
            DropdownMenuItem(text = { Text("Open Colab home") }, onClick = {
                expanded = false
                browser.loadUserInput(com.colabworkspace.browser.UrlPolicy.COLAB_HOME)
            })
            listOf(
                "Fit full Colab toolbar" to "fit",
                "Restore normal zoom" to "normal",
                "Scroll left" to "left",
                "Scroll right" to "right",
                "Connect to runtime" to "connect",
                "Runtime menu / GPU" to "runtimeMenu",
                "Copy notebook to Drive" to "copyDrive",
                "File menu" to "fileMenu",
                "Add code cell" to "addCode",
                "Interrupt execution" to "interrupt",
            ).forEach { (label, action) ->
                DropdownMenuItem(text = { Text(label) }, enabled = notebookReady, onClick = {
                    expanded = false
                    browser.notebookAction(action)
                })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Reload notebook") }, onClick = { expanded = false; onReload() })
            DropdownMenuItem(text = { Text("Open in external browser") }, onClick = { expanded = false; onOpenExternal() })
        }
    }
}

@Composable
private fun BrowserSurface(browser: BrowserSessionHolder) {
    AndroidView(
        factory = { context ->
            GeckoView(context).apply {
                setBackgroundColor(AndroidColor.WHITE)
                // Gecko owns the gesture; do not let an ancestor intercept notebook drags.
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> view.parent?.requestDisallowInterceptTouchEvent(true)
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }
                browser.attach(this)
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { browser.detach(it) },
    )
}

@Composable
private fun CompactTopBar(
    state: BrowserViewState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleViewport: () -> Unit,
    onHideChrome: () -> Unit,
    onOpenSection: (String) -> Unit,
    onExternalBrowser: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 34.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClick = onToggleExpanded),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor(state.session.browser.status)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = compactUrlLabel(state.currentUrl),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (expanded) "Hide" else "URL",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
            OverflowMenu(
                expanded = expanded,
                desktopViewport = state.desktopViewport,
                onToggleExpanded = onToggleExpanded,
                onToggleViewport = onToggleViewport,
                onHideChrome = onHideChrome,
                onOpenSection = onOpenSection,
                onExternalBrowser = onExternalBrowser,
            )
        }
    }
}

@Composable
private fun PopupTopBar(
    popup: PopupViewState,
    onClose: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val heading = if (popup.depth > 1) {
                    "Popup window (${popup.depth}) · notebook kept open"
                } else {
                    "Popup window · notebook kept open"
                }
                Text(
                    text = heading,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = popup.title?.takeIf { it.isNotBlank() } ?: compactUrlLabel(popup.url),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onClose,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 34.dp),
            ) {
                Text("Close", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun UrlBar(
    browser: BrowserSessionHolder,
    state: BrowserViewState,
    onSubmitted: () -> Unit,
) {
    var text by remember { mutableStateOf(state.currentUrl) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(state.currentUrl) {
        if (!focused) text = state.currentUrl
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            placeholder = { Text("https://colab.research.google.com/") },
            textStyle = MaterialTheme.typography.bodySmall,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(
                onGo = {
                    if (browser.loadUserInput(text)) onSubmitted()
                    focused = false
                },
            ),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Button(
            onClick = {
                if (browser.loadUserInput(text)) onSubmitted()
                focused = false
            },
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) { Text("Go") }
    }
}

@Composable
private fun StatusStrip(
    waiting: Boolean,
    snapshot: SessionSnapshot,
    desktopViewport: Boolean,
) {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = Instant.now()
        }
    }
    val age = snapshot.lastVerifiedAt?.let { Duration.between(it, now) }
    val stale = age != null && age > Duration.ofMinutes(5)

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (waiting) "Colab editor pending" else "Browser: ${statusLabel(snapshot.browser.status)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor(snapshot.browser.status),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (waiting) "" else snapshot.lastVerifiedAt?.let {
                        "verified ${timeLabel(it)}${if (stale) " (stale)" else ""}"
                    } ?: "unverified",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "Runtime/job: ${statusLabel(snapshot.job.status)} · ${if (desktopViewport) "Desktop viewport" else "Mobile viewport"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OverflowMenu(
    expanded: Boolean,
    desktopViewport: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleViewport: () -> Unit,
    onHideChrome: () -> Unit,
    onOpenSection: (String) -> Unit,
    onExternalBrowser: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { menuOpen = true },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 36.dp),
        ) { Text("More") }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text("Workspace home") }, onClick = {
                menuOpen = false; onOpenSection("home")
            })
            DropdownMenuItem(text = { Text("Personal AI") }, onClick = {
                menuOpen = false; onOpenSection("ai")
            })
            DropdownMenuItem(text = { Text("Files & Google Drive") }, onClick = {
                menuOpen = false; onOpenSection("files")
            })
            DropdownMenuItem(text = { Text("Diagnostics") }, onClick = {
                menuOpen = false; onOpenSection("diagnostics")
            })
            DropdownMenuItem(text = { Text("Open in external browser") }, onClick = {
                menuOpen = false; onExternalBrowser()
            })
            DropdownMenuItem(
                text = { Text(if (expanded) "Hide URL & status" else "Show URL & status") },
                onClick = {
                    menuOpen = false
                    onToggleExpanded()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(if (desktopViewport) "Switch to mobile layout" else "Switch to desktop layout")
                },
                onClick = {
                    menuOpen = false
                    onToggleViewport()
                },
            )
            DropdownMenuItem(
                text = { Text("Hide toolbars") },
                onClick = {
                    menuOpen = false
                    onHideChrome()
                },
            )
        }
    }
}

@Composable
private fun BrowserToolbar(
    state: BrowserViewState,
    popup: PopupViewState?,
    browser: BrowserSessionHolder,
    onReload: () -> Unit,
) {
    val canGoBack = popup != null || state.canGoBack
    val canGoForward = popup?.canGoForward ?: state.canGoForward
    val isLoading = popup?.isLoading ?: state.isLoading

    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolbarButton(if (popup != null && !popup.canGoBack) "Close" else "Back", canGoBack) {
                browser.goBack()
            }
            ToolbarButton("Fwd", canGoForward) { browser.goForward() }
            if (isLoading) {
                ToolbarButton("Stop", true) { browser.stopLoading() }
            } else {
                ToolbarButton("Reload", true, onReload)
            }
            if (popup != null) {
                ToolbarButton("Notebook", true) { browser.closeTopPopup() }
            }
        }
    }
}

@Composable
private fun ToolbarButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit = {},
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = 42.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun CompactImeBar(
    popupActive: Boolean,
    onClosePopup: () -> Unit,
    onDone: () -> Unit,
    onRun: (() -> Unit)?,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (popupActive) "Popup form · keyboard open" else "Form entry · keyboard open",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (onRun != null) TextButton(onClick = onRun) { Text("Run cell") }
            if (popupActive) {
                TextButton(
                    onClick = onClosePopup,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 36.dp),
                ) { Text("Close") }
            }
            TextButton(
                onClick = onDone,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 36.dp),
            ) { Text("Done") }
        }
    }
}

@Composable
private fun AuthBanner() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                "Sign-in needs verification",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Complete sign-in in the page. If Google rejects the embedded browser, " +
                    "use More → Open in external browser. Consent never triggers an automatic reload.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ErrorBanner(detail: String?, onReload: () -> Unit, onOpenExternal: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text("Browser error", fontWeight = FontWeight.SemiBold)
            Text(
                detail ?: "The page did not load. Reload does not run notebook cells.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                TextButton(onClick = onReload) { Text("Reload") }
                TextButton(onClick = onOpenExternal) { Text("Open in browser") }
            }
        }
    }
}

@Composable
private fun OfflineBanner(onRetry: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text("Offline — session preserved", fontWeight = FontWeight.SemiBold)
            Text(
                "The app is not reloading automatically. When the validated network returns, " +
                    "the existing page may reconnect on its own.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = onRetry,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 34.dp),
            ) { Text("Reload now") }
        }
    }
}

@Composable
private fun DownloadDialog(
    pending: PendingDownload,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Save download?") },
        text = {
            Text(
                "File: ${pending.fileName}\nType: ${pending.mimeType}\n\n" +
                    "Choose a destination with the system file picker. No storage permission " +
                    "is requested."
            )
        },
        confirmButton = { TextButton(onClick = onSave) { Text("Choose location") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun JsPromptDialog(
    prompt: PendingJsPrompt,
    onAccept: (String?) -> Unit,
    onReject: () -> Unit,
) {
    var text by remember(prompt.requestId) { mutableStateOf(prompt.defaultValue ?: "") }
    val positive = when (prompt.kind) {
        PendingJsPrompt.Kind.BEFORE_UNLOAD -> "Leave"
        PendingJsPrompt.Kind.ALERT -> "OK"
        else -> "OK"
    }
    val negative = when (prompt.kind) {
        PendingJsPrompt.Kind.BEFORE_UNLOAD -> "Stay"
        else -> "Cancel"
    }
    AlertDialog(
        onDismissRequest = onReject,
        title = { Text(prompt.title ?: "Page dialog") },
        text = {
            Column {
                Text(prompt.message ?: "")
                if (prompt.kind == PendingJsPrompt.Kind.TEXT) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAccept(text) }) { Text(positive) }
        },
        dismissButton = {
            if (prompt.kind != PendingJsPrompt.Kind.ALERT) {
                TextButton(onClick = onReject) { Text(negative) }
            }
        },
    )
}

private fun compactUrlLabel(url: String): String {
    if (url.isBlank() || url == "about:blank") return "about:blank"
    val origin = Urls.originOf(url)?.removePrefix("https://")?.removePrefix("http://")
        ?: return url
    val path = Urls.pathOf(url).orEmpty().takeIf { it != "/" }.orEmpty()
    return origin + path
}

private fun statusLabel(status: SessionStatus): String = when (status) {
    SessionStatus.IDLE -> "IDLE"
    SessionStatus.CONNECTING -> "CONNECTING"
    SessionStatus.CONNECTED -> "CONNECTED"
    SessionStatus.RUNNING -> "RUNNING"
    SessionStatus.OFFLINE -> "OFFLINE"
    SessionStatus.RECONNECTING -> "RECONNECTING"
    SessionStatus.UNKNOWN -> "UNKNOWN"
    SessionStatus.TERMINATED -> "TERMINATED"
    SessionStatus.AUTH_REQUIRED -> "AUTH_REQUIRED"
    SessionStatus.ERROR -> "ERROR"
    SessionStatus.STOPPED -> "STOPPED"
}

@Composable
private fun statusColor(status: SessionStatus) = when (status) {
    SessionStatus.CONNECTED -> MaterialTheme.colorScheme.primary
    SessionStatus.AUTH_REQUIRED -> MaterialTheme.colorScheme.tertiary
    SessionStatus.ERROR, SessionStatus.OFFLINE -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss'Z'").withZone(ZoneOffset.UTC)
private fun timeLabel(instant: Instant): String = TIME_FORMAT.format(instant)
