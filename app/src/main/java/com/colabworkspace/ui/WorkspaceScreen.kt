package com.colabworkspace.ui

import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import com.colabworkspace.diagnostics.DiagnosticsLog
import com.colabworkspace.session.BackgroundTrialStore
import com.colabworkspace.session.SessionSnapshot
import com.colabworkspace.session.SessionStatus
import com.colabworkspace.util.Urls
import kotlinx.coroutines.delay
import org.mozilla.geckoview.GeckoView
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkspaceRoute(
    browser: BrowserSessionHolder,
    diagnostics: DiagnosticsLog,
    trials: BackgroundTrialStore,
    isInPip: Boolean,
    onPickFile: (PendingFilePrompt) -> Unit,
    onSaveDownload: (PendingDownload) -> Unit,
    onOpenChrome: () -> Unit,
    onOpenWebViewBaseline: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onEnterPip: () -> Unit,
) {
    val state by browser.state.collectAsState()
    val imeVisible = WindowInsets.isImeVisible
    // Android 11+ is edge-to-edge and reports IME insets, so the keyboard is
    // reserved as layout space here. Android 10 keeps the classic
    // adjustResize window, which already insets the content itself.
    val edgeToEdge = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val keyboard = LocalSoftwareKeyboardController.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showClearData by rememberSaveable { mutableStateOf(false) }
    var showReloadConfirm by rememberSaveable { mutableStateOf(false) }
    var reloadReason by rememberSaveable { mutableStateOf<String?>(null) }
    var headerExpanded by rememberSaveable { mutableStateOf(false) }
    var showKeyBar by rememberSaveable { mutableStateOf(false) }
    var chromeHidden by rememberSaveable { mutableStateOf(false) }
    var launchedFilePromptId by rememberSaveable { mutableStateOf<Long?>(null) }

    val activePopup = state.popup
    val activeIsLoading = activePopup?.isLoading ?: state.isLoading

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
        enabled = !showDiagnostics &&
            (activePopup != null || chromeHidden || headerExpanded || state.canGoBack),
    ) {
        when {
            activePopup != null -> browser.goBack()
            chromeHidden -> chromeHidden = false
            headerExpanded -> headerExpanded = false
            state.canGoBack -> browser.goBack()
        }
    }

    if (showDiagnostics) {
        DiagnosticsScreen(
            browser = browser,
            diagnostics = diagnostics,
            trials = trials,
            onBack = { showDiagnostics = false },
            onOpenBatterySettings = onOpenBatterySettings,
        )
        return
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
                    )
                    activePopup != null -> PopupTopBar(
                        popup = activePopup,
                        onClose = { browser.closeTopPopup() },
                    )
                    else -> {
                        CompactTopBar(
                            state = state,
                            expanded = headerExpanded,
                            showKeyBar = showKeyBar,
                            onToggleExpanded = { headerExpanded = !headerExpanded },
                            onToggleViewport = {
                                val next = !state.desktopViewport
                                browser.setDesktopViewport(next)
                                reloadReason = if (next) {
                                    "Desktop layout enabled. Reload the notebook to apply it?"
                                } else {
                                    "Mobile responsive layout enabled. Reload the notebook to apply it?"
                                }
                                showReloadConfirm = true
                            },
                            onToggleKeyBar = { showKeyBar = !showKeyBar },
                            onHideChrome = {
                                headerExpanded = false
                                chromeHidden = true
                            },
                            onDiagnostics = { showDiagnostics = true },
                            onWebViewBaseline = onOpenWebViewBaseline,
                            onOpenChrome = onOpenChrome,
                            onClearData = { showClearData = true },
                            onAbout = { showAbout = true },
                        )
                        if (headerExpanded) {
                            UrlBar(
                                browser = browser,
                                state = state,
                                onSubmitted = { headerExpanded = false },
                            )
                            StatusStrip(
                                snapshot = state.session,
                                desktopViewport = state.desktopViewport,
                                onDiagnostics = { showDiagnostics = true },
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
                    BrowserToolbar(
                        state = state,
                        popup = activePopup,
                        showKeyBar = showKeyBar,
                        browser = browser,
                        onReload = {
                            if (activePopup != null) {
                                browser.reloadPopup()
                            } else {
                                reloadReason = null
                                showReloadConfirm = true
                            }
                        },
                        onToggleKeyBar = { showKeyBar = !showKeyBar },
                        onHideChrome = {
                            headerExpanded = false
                            chromeHidden = true
                        },
                        onEnterPip = onEnterPip,
                    )
                    if (showKeyBar) {
                        KeyboardAccessoryBar(browser = browser)
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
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
                when (state.session.browser.status) {
                    SessionStatus.AUTH_REQUIRED -> AuthBanner(
                        onOpenChrome = onOpenChrome,
                        onWebViewBaseline = onOpenWebViewBaseline,
                    )
                    SessionStatus.ERROR -> ErrorBanner(
                        onReload = {
                            reloadReason = null
                            showReloadConfirm = true
                        },
                        onOpenChrome = onOpenChrome,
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

    if (showReloadConfirm) {
        AlertDialog(
            onDismissRequest = {
                showReloadConfirm = false
                reloadReason = null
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
                        browser.reload()
                    },
                ) { Text("Reload") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showReloadConfirm = false
                        reloadReason = null
                    },
                ) { Text("Cancel") }
            },
        )
    }

    if (showClearData) {
        AlertDialog(
            onDismissRequest = { showClearData = false },
            title = { Text("Clear browsing data?") },
            text = {
                Text(
                    "This clears cookies, site data and caches in the private Gecko profile. " +
                        "You will need to sign in to Google again. It does not affect your Drive files."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearData = false
                        browser.clearBrowsingData { }
                    },
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearData = false }) { Text("Cancel") }
            },
        )
    }

    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("About this prototype") },
            text = {
                Text(
                    "Colab Workspace is an unofficial Android client prototype. It is not " +
                        "affiliated with or endorsed by Google.\n\n" +
                        "Phase 1 tests whether GeckoView can sign in to Google, mount Drive, " +
                        "and run Colab cells reliably. This build does not claim uninterrupted " +
                        "execution. Google controls hosted runtime lifetime; Android controls " +
                        "process lifetime.\n\n" +
                        "No analytics. No credential collection. Diagnostics are local and " +
                        "redacted. No foreground service is used because no Android foreground " +
                        "service type lawfully covers continuous browser-session monitoring."
                )
            },
            confirmButton = {
                TextButton(onClick = { showAbout = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun BrowserSurface(browser: BrowserSessionHolder) {
    AndroidView(
        factory = { context ->
            GeckoView(context).apply {
                setBackgroundColor(AndroidColor.WHITE)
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
    showKeyBar: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleViewport: () -> Unit,
    onToggleKeyBar: () -> Unit,
    onHideChrome: () -> Unit,
    onDiagnostics: () -> Unit,
    onWebViewBaseline: () -> Unit,
    onOpenChrome: () -> Unit,
    onClearData: () -> Unit,
    onAbout: () -> Unit,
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
                showKeyBar = showKeyBar,
                onToggleExpanded = onToggleExpanded,
                onToggleViewport = onToggleViewport,
                onToggleKeyBar = onToggleKeyBar,
                onHideChrome = onHideChrome,
                onDiagnostics = onDiagnostics,
                onWebViewBaseline = onWebViewBaseline,
                onOpenChrome = onOpenChrome,
                onClearData = onClearData,
                onAbout = onAbout,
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
    snapshot: SessionSnapshot,
    desktopViewport: Boolean,
    onDiagnostics: () -> Unit,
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
                    "Browser: ${statusLabel(snapshot.browser.status)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor(snapshot.browser.status),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    snapshot.lastVerifiedAt?.let {
                        "verified ${timeLabel(it)}${if (stale) " (stale)" else ""}"
                    } ?: "unverified",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onDiagnostics,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) { Text("Details", style = MaterialTheme.typography.labelMedium) }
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
    showKeyBar: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleViewport: () -> Unit,
    onToggleKeyBar: () -> Unit,
    onHideChrome: () -> Unit,
    onDiagnostics: () -> Unit,
    onWebViewBaseline: () -> Unit,
    onOpenChrome: () -> Unit,
    onClearData: () -> Unit,
    onAbout: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { menuOpen = true },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 36.dp),
        ) { Text("More") }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
                text = { Text(if (showKeyBar) "Hide key bar" else "Show key bar") },
                onClick = {
                    menuOpen = false
                    onToggleKeyBar()
                },
            )
            DropdownMenuItem(
                text = { Text("Hide toolbars") },
                onClick = {
                    menuOpen = false
                    onHideChrome()
                },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Diagnostics & background trial") },
                onClick = {
                    menuOpen = false
                    onDiagnostics()
                },
            )
            DropdownMenuItem(
                text = { Text("WebView baseline (test only)") },
                onClick = {
                    menuOpen = false
                    onWebViewBaseline()
                },
            )
            DropdownMenuItem(
                text = { Text("Open in Chrome") },
                onClick = {
                    menuOpen = false
                    onOpenChrome()
                },
            )
            DropdownMenuItem(
                text = { Text("Clear browsing data") },
                onClick = {
                    menuOpen = false
                    onClearData()
                },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("About & limitations") },
                onClick = {
                    menuOpen = false
                    onAbout()
                },
            )
        }
    }
}

@Composable
private fun BrowserToolbar(
    state: BrowserViewState,
    popup: PopupViewState?,
    showKeyBar: Boolean,
    browser: BrowserSessionHolder,
    onReload: () -> Unit,
    onToggleKeyBar: () -> Unit,
    onHideChrome: () -> Unit,
    onEnterPip: () -> Unit,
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
            if (popup == null) {
                ToolbarButton("Home", true) { browser.goHome() }
                ToolbarButton(if (showKeyBar) "Keys✓" else "Keys", true, onToggleKeyBar)
                ToolbarButton("PiP", true, onEnterPip)
                ToolbarButton("Full", true, onHideChrome)
            } else {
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
private fun KeyboardAccessoryBar(browser: BrowserSessionHolder) {
    var ctrl by rememberSaveable { mutableStateOf(false) }
    var alt by rememberSaveable { mutableStateOf(false) }
    var shift by rememberSaveable { mutableStateOf(false) }

    fun meta(extraShift: Boolean = false): Int {
        var value = 0
        if (ctrl) value = value or KeyEvent.META_CTRL_ON
        if (alt) value = value or KeyEvent.META_ALT_ON
        if (shift || extraShift) value = value or KeyEvent.META_SHIFT_ON
        return value
    }

    fun send(keyCode: Int, extraShift: Boolean = false) {
        browser.sendKey(keyCode, meta(extraShift))
    }

    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ToolbarButton("Esc", true) { send(KeyEvent.KEYCODE_ESCAPE) }
                ToolbarButton("Tab", true) { send(KeyEvent.KEYCODE_TAB) }
                ToolbarButton(if (ctrl) "Ctrl•" else "Ctrl", true) { ctrl = !ctrl }
                ToolbarButton(if (alt) "Alt•" else "Alt", true) { alt = !alt }
                ToolbarButton(if (shift) "Shift•" else "Shift", true) { shift = !shift }
                ToolbarButton("←", true) { send(KeyEvent.KEYCODE_DPAD_LEFT) }
                ToolbarButton("→", true) { send(KeyEvent.KEYCODE_DPAD_RIGHT) }
                ToolbarButton("↑", true) { send(KeyEvent.KEYCODE_DPAD_UP) }
                ToolbarButton("↓", true) { send(KeyEvent.KEYCODE_DPAD_DOWN) }
                ToolbarButton("[", true) { send(KeyEvent.KEYCODE_LEFT_BRACKET) }
                ToolbarButton("]", true) { send(KeyEvent.KEYCODE_RIGHT_BRACKET) }
                ToolbarButton("{", true) { send(KeyEvent.KEYCODE_LEFT_BRACKET, extraShift = true) }
                ToolbarButton("}", true) { send(KeyEvent.KEYCODE_RIGHT_BRACKET, extraShift = true) }
                ToolbarButton(":", true) { send(KeyEvent.KEYCODE_SEMICOLON, extraShift = true) }
                ToolbarButton("_", true) { send(KeyEvent.KEYCODE_MINUS, extraShift = true) }
                ToolbarButton("/", true) { send(KeyEvent.KEYCODE_SLASH) }
                ToolbarButton("Enter", true) { send(KeyEvent.KEYCODE_ENTER) }
            }
        }
    }
}

@Composable
private fun CompactImeBar(
    popupActive: Boolean,
    onClosePopup: () -> Unit,
    onDone: () -> Unit,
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
private fun AuthBanner(onOpenChrome: () -> Unit, onWebViewBaseline: () -> Unit) {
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
                "A Google sign-in page is open. Embedded-browser sign-in may be blocked by " +
                    "Google policy. Compare with Chrome before treating this as a product failure.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                TextButton(
                    onClick = onOpenChrome,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) { Text("Open in Chrome") }
                TextButton(
                    onClick = onWebViewBaseline,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) { Text("WebView baseline") }
            }
        }
    }
}

@Composable
private fun ErrorBanner(onReload: () -> Unit, onOpenChrome: () -> Unit) {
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
                "The page is not verified. Reload is user-initiated; no cells are run automatically.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                TextButton(
                    onClick = onReload,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) { Text("Reload") }
                TextButton(
                    onClick = onOpenChrome,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) { Text("Open in Chrome") }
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
