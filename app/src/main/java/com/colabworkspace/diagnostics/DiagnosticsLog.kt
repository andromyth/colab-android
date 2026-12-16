package com.colabworkspace.diagnostics

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

data class DiagnosticEvent(
    val epochMillis: Long,
    val type: String,
    val detail: String,
) {
    fun timestampUtc(): String = FORMATTER.format(Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC))

    companion object {
        private val FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
    }
}

/**
 * Bounded, local-only, redacted event log.
 *
 * Nothing is uploaded. Export happens only through an explicit user share action.
 * The log deliberately records origins and event types, not full notebook URLs,
 * notebook titles, cookies, account identifiers or cell output.
 */
class DiagnosticsLog(
    context: Context,
    private val appVersionName: String,
    private val appVersionCode: Int,
    private val geckoViewVersion: String,
) {
    private val directory = File(context.filesDir, "diagnostics")
    private val file = File(directory, "events.tsv")
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val droppedEvents = AtomicLong(0)

    private val buffer = ArrayDeque<DiagnosticEvent>()
    private val _events = kotlinx.coroutines.flow.MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: kotlinx.coroutines.flow.StateFlow<List<DiagnosticEvent>> = _events

    init {
        directory.mkdirs()
        loadExisting()
    }

    fun record(type: String, detail: String = "") {
        val event = DiagnosticEvent(
            epochMillis = System.currentTimeMillis(),
            type = type.take(60),
            detail = Redactor.redact(detail),
        )
        val snapshot: List<DiagnosticEvent>
        synchronized(lock) {
            buffer.addLast(event)
            while (buffer.size > MAX_EVENTS) {
                buffer.removeFirst()
                droppedEvents.incrementAndGet()
            }
            snapshot = buffer.toList()
        }
        _events.value = snapshot
        scope.launch { append(event) }
    }

    fun snapshot(): List<DiagnosticEvent> = _events.value

    fun exportText(): String {
        val header = buildString {
            appendLine("Colab Workspace diagnostics")
            appendLine("schema=${com.colabworkspace.BuildConfig.DIAGNOSTICS_SCHEMA}")
            appendLine("app_version=$appVersionName ($appVersionCode)")
            appendLine("geckoview_version=$geckoViewVersion")
            appendLine("android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("device=${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("exported_utc=${Instant.now()}")
            appendLine("note=Local-only log. URLs are reduced to origins; secrets are redacted.")
            appendLine("dropped_events=${droppedEvents.get()}")
            appendLine("---")
        }
        val body = snapshot().joinToString(separator = "\n") { event ->
            "${event.timestampUtc()}\t${event.type}\t${event.detail}"
        }
        return header + body + "\n"
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            droppedEvents.set(0)
        }
        _events.value = emptyList()
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (file.exists()) file.delete()
                    directory.mkdirs()
                }
            }
        }
        record("diagnostics_cleared", "User cleared the local diagnostics log.")
    }

    private fun loadExisting() {
        if (!file.exists()) return
        runCatching {
            val lines = file.readLines(StandardCharsets.UTF_8).takeLast(MAX_EVENTS)
            val loaded = lines.mapNotNull { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size < 2) return@mapNotNull null
                val millis = runCatching { Instant.parse(parts[0]).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
                DiagnosticEvent(millis, parts[1], parts.getOrElse(2) { "" })
            }
            synchronized(lock) {
                buffer.clear()
                buffer.addAll(loaded)
            }
            _events.value = loaded
        }
    }

    private fun append(event: DiagnosticEvent) {
        runCatching {
            directory.mkdirs()
            if (file.length() > MAX_FILE_BYTES) {
                rewriteFile()
            }
            file.appendText(
                "${event.timestampUtc()}\t${event.type}\t${event.detail.replace('\t', ' ')}\n",
                StandardCharsets.UTF_8,
            )
        }
    }

    private fun rewriteFile() {
        val snapshot = synchronized(lock) { buffer.toList() }
        val text = snapshot.joinToString(separator = "\n") { event ->
            "${event.timestampUtc()}\t${event.type}\t${event.detail.replace('\t', ' ')}"
        }
        file.writeText(text + "\n", StandardCharsets.UTF_8)
    }

    private companion object {
        const val MAX_EVENTS = 400
        const val MAX_FILE_BYTES = 256 * 1024L
    }
}
