package com.colabworkspace.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.colabworkspace.BuildConfig
import com.colabworkspace.browser.BrowserSessionHolder
import com.colabworkspace.diagnostics.DiagnosticsLog
import com.colabworkspace.session.BackgroundTrialStore
import com.colabworkspace.session.SessionStatus
import com.colabworkspace.session.TrialRecord
import com.colabworkspace.util.Urls
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    browser: BrowserSessionHolder,
    diagnostics: DiagnosticsLog,
    trials: BackgroundTrialStore,
    onBack: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val state by browser.state.collectAsState()
    val events by diagnostics.events.collectAsState()
    val running by com.colabworkspace.session.BackgroundSessionService.running.collectAsState()
    val context = LocalContext.current
    var showClearConfirm by remember { mutableStateOf(false) }
    var trial by remember { mutableStateOf(trials.current()) }
    var now by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = Instant.now()
            trial = trials.current()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics & background trial") },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("Back") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Build", fontWeight = FontWeight.SemiBold)
                        Text(
                            "app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · " +
                                "GeckoView ${BuildConfig.GECKOVIEW_VERSION}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Diagnostics schema ${BuildConfig.DIAGNOSTICS_SCHEMA} · local only",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Observed status", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Browser: ${label(state.session.browser.status)} " +
                                "(${state.session.browser.source})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            state.session.browser.detail ?: "No detail.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Runtime: ${label(state.session.runtime.status)} — " +
                                (state.session.runtime.detail ?: "not observable"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Job: ${label(state.session.job.status)} — " +
                                (state.session.job.detail ?: "not observable"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Last verified: ${state.session.lastVerifiedAt?.let(::timeLabel) ?: "never"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Current origin: ${Urls.originOf(state.currentUrl) ?: "none"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("Background feasibility trial", fontWeight = FontWeight.SemiBold)
                        Text(
                            "This records a local start/end timeline only. It cannot prove that " +
                                "the Colab runtime kept executing. Use an independent notebook " +
                                "checkpoint (timestamped file or output on another device) as evidence.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        TrialSummary(trial = trial, now = now)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    trial = trials.start(30)
                                    diagnostics.record("background_trial_started", "target_minutes=30")
                                },
                            ) { Text("Start 30 min") }
                            Button(
                                onClick = {
                                    trial = trials.start(120)
                                    diagnostics.record("background_trial_started", "target_minutes=120")
                                },
                            ) { Text("Start 2 h") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val ended = trials.end()
                                    trial = ended
                                    diagnostics.record(
                                        "background_trial_ended",
                                        "elapsed_seconds=${elapsedSeconds(ended)}",
                                    )
                                },
                                enabled = trial?.endedAt == null && trial != null,
                            ) { Text("End trial") }
                            OutlinedButton(
                                onClick = {
                                    trials.clear()
                                    trial = null
                                    diagnostics.record("background_trial_cleared", "user_action")
                                },
                            ) { Text("Clear trial") }
                        }
                        Text(
                            if (running) "Background service active. The notification has a Stop action."
                            else "Background service off. Tap Background in the notebook to start it.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Colab Workspace diagnostics")
                                putExtra(Intent.EXTRA_TEXT, diagnostics.exportText())
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                            }
                        },
                    ) { Text("Share diagnostics") }
                    OutlinedButton(onClick = { showClearConfirm = true }) { Text("Clear log") }
                }
            }

            item {
                Text("Check whether Python restarted", fontWeight = FontWeight.SemiBold)
                Text("Run this in a notebook cell before switching apps and again after reconnecting. The same ID means the Python variable survived. Check your experiment output separately.")
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text("import uuid\nprint(globals().setdefault('_workspace_session_id', uuid.uuid4().hex))",
                        fontFamily = FontFamily.Monospace)
                }
            }

            item {
                OutlinedButton(onClick = onOpenBatterySettings) {
                    Text("App settings · Battery and picture-in-picture")
                }
            }

            item {
                HorizontalDivider()
                Text(
                    "Events (newest first, bounded, redacted)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            items(events.asReversed(), key = { "${it.epochMillis}-${it.type}-${it.detail.hashCode()}" }) { event ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${event.timestampUtc()}  ${event.type}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (event.detail.isNotBlank()) {
                        Text(
                            event.detail,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear local diagnostics?") },
            text = { Text("This deletes the local event log. It cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        diagnostics.clear()
                    },
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun TrialSummary(trial: TrialRecord?, now: Instant) {
    if (trial == null) {
        Text("No trial recorded.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val end = trial.endedAt ?: now
    val elapsed = Duration.between(trial.startedAt, end)
    Text(
        "Started ${timeLabel(trial.startedAt)} · target ${trial.targetMinutes} min · " +
            "elapsed ${formatDuration(elapsed)}" +
            if (trial.endedAt != null) " · ended ${timeLabel(trial.endedAt)}" else " · running",
        style = MaterialTheme.typography.bodySmall,
    )
}

private fun elapsedSeconds(trial: TrialRecord?): Long {
    if (trial == null) return 0
    val end = trial.endedAt ?: Instant.now()
    return Duration.between(trial.startedAt, end).seconds
}

private fun label(status: SessionStatus): String = status.name

private fun formatDuration(duration: Duration): String {
    val total = duration.seconds.coerceAtLeast(0)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) "${hours}h ${minutes}m ${seconds}s" else "${minutes}m ${seconds}s"
}

private val DIAG_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss'Z'")
    .withZone(ZoneOffset.UTC)
private fun timeLabel(instant: Instant): String = DIAG_TIME_FORMAT.format(instant)
