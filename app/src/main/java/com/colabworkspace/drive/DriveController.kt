package com.colabworkspace.drive

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.colabworkspace.ai.AiController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant

data class DriveState(
    val connected: Boolean = false, val busy: Boolean = false, val message: String = "",
    val authorizing: Boolean = false,
    val files: List<DriveFile> = emptyList(), val autoBackup: Boolean = false,
)

class DriveController(private val context: Context) {
    companion object { const val SCOPE = "https://www.googleapis.com/auth/drive.file" }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(DriveState())
    val state = _state.asStateFlow()
    private var token: String? = null
    private var folder: String? = null
    private var autoJob: Job? = null
    private var autoSecret: CharArray? = null
    private var lastBackupHash: ByteArray? = null

    fun beginAuthorization(): Boolean {
        if (_state.value.busy || _state.value.authorizing) return false
        _state.value = _state.value.copy(authorizing = true, message = "Waiting for Google account consent…")
        return true
    }

    fun authError(message: String) {
        _state.value = _state.value.copy(message = message, authorizing = false)
    }

    fun connect(accessToken: String) {
        if (_state.value.busy) return
        disableAuto()
        token = accessToken
        folder = null
        // Consent is not a verified connection. Wait for the first API list.
        _state.value = DriveState(message = "Google authorized. Opening app workspace…")
        refresh()
    }

    fun disconnect() {
        if (_state.value.busy) return
        disableAuto()
        token = null
        folder = null
        _state.value = DriveState(message = "Disconnected from Drive in this app session.")
    }

    private fun action(success: String, work: suspend (DriveClient, String) -> Unit) {
        val access = token
        if (access == null) { authError("Connect your Google Drive first."); return }
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, message = "Working…")
        scope.launch {
            try {
                val api = DriveClient(access)
                val root = folder ?: withContext(Dispatchers.IO) { api.workspace() }.also { folder = it }
                work(api, root)
                val items = withContext(Dispatchers.IO) { api.files(root) }
                _state.value = _state.value.copy(connected = true, files = items, message = success)
            } catch (e: DriveException) {
                if (e.status == 401) {
                    token = null
                    folder = null
                    disableAuto()
                    _state.value = _state.value.copy(connected = false, files = emptyList(), message = "Google authorization expired. Reconnect.")
                } else authError(when (e.status) {
                    403 -> "Drive HTTP 403. Check that Google Drive API is enabled in the OAuth project and that the account is permitted to use it."
                    429 -> "Drive HTTP 429. Google rate limit reached; wait and retry."
                    else -> "Drive HTTP ${e.status}. Check permission, quota or network and retry."
                })
            } catch (_: Exception) {
                authError("Operation failed. Check file access, recovery passphrase, storage and connection; retry if appropriate.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    fun refresh() = action("Drive workspace opened.") { _, _ -> }

    fun upload(uri: Uri) = action("File uploaded to ColabAndroidWorkspace.") { api, root ->
        withContext(Dispatchers.IO) {
            val file = File.createTempFile("drive-upload-", ".tmp", context.cacheDir)
            try {
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "upload"
                val mime = context.contentResolver.getType(uri)?.takeIf {
                    it.matches(Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+"))
                } ?: "application/octet-stream"
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            require(size <= 1024L * 1024 * 1024) { "File exceeds 1 GiB local staging limit." }
                            out.write(buffer, 0, n)
                        }
                    }
                } ?: error("File unavailable.")
                api.upload(root, file, name, mime, false, ::progress)
            } finally { file.delete() }
        }
    }

    fun download(file: DriveFile, uri: Uri) = action("File downloaded to selected destination.") { api, _ ->
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.use { api.download(file, it) }
                ?: error("Destination unavailable.")
        }
    }

    fun backup(ai: AiController, passphrase: CharArray) {
        if (passphrase.size < 12) { authError("Recovery passphrase must be at least 12 characters."); passphrase.fill(' '); return }
        if (ai.busy.value || ai.loading.value || _state.value.busy || token == null) {
            authError("Wait for chat/Drive activity to finish and connect Google Drive.")
            passphrase.fill(' ')
            return
        }
        val plain = runCatching { ai.snapshot() }.getOrElse { passphrase.fill(' '); authError("Cannot prepare snapshot."); return }
        action("Encrypted AI backup uploaded.") { api, root ->
            try {
                withContext(Dispatchers.IO) {
                    val encrypted = BackupCrypto.encrypt(plain, passphrase)
                    val file = File.createTempFile("ai-backup-", ".enc", context.cacheDir)
                    try {
                        file.writeBytes(encrypted)
                        val time = Instant.now().toString().replace(':', '-')
                        api.upload(root, file, "ai-backup-${time}-${java.util.UUID.randomUUID().toString().take(8)}.caib",
                            "application/octet-stream", true, ::progress)
                    } finally { file.delete(); encrypted.fill(0) }
                    lastBackupHash = java.security.MessageDigest.getInstance("SHA-256").digest(plain)
                }
            } finally { passphrase.fill(' '); plain.fill(0) }
        }
    }

    fun restore(ai: AiController, file: DriveFile, passphrase: CharArray) {
        if (!file.backup || token == null || _state.value.busy || ai.busy.value || ai.loading.value) {
            passphrase.fill(' '); authError("Select a backup while chat and Drive are idle."); return
        }
        action("Encrypted backup imported; local conversations preserved.") { api, _ ->
            val plain = try {
                withContext(Dispatchers.IO) {
                    val output = ByteArrayOutputStream()
                    api.download(file, output, 8L * 1024 * 1024 + 64)
                    BackupCrypto.decrypt(output.toByteArray(), passphrase)
                }
            } finally { passphrase.fill(' ') }
            try { ai.restore(plain) } finally { plain.fill(0) }
        }
    }

    /** Opt-in foreground-process snapshots; deliberately no guaranteed background service. */
    fun enableAuto(ai: AiController, passphrase: CharArray) {
        if (passphrase.size < 12 || token == null) {
            passphrase.fill(' '); authError("Connect Drive and enter a recovery passphrase of at least 12 characters."); return
        }
        disableAuto()
        autoSecret = passphrase
        _state.value = _state.value.copy(autoBackup = true,
            message = "Auto backup enabled until app process ends or Drive disconnects.")
        autoJob = scope.launch {
            while (true) {
                delay(30_000)
                if (!_state.value.busy && !ai.busy.value && !ai.loading.value && ai.data.value.threads.isNotEmpty()) {
                    val payload = runCatching { ai.snapshot() }.getOrNull() ?: continue
                    val hash = withContext(Dispatchers.IO) { java.security.MessageDigest.getInstance("SHA-256").digest(payload) }
                    payload.fill(0)
                    if (!(lastBackupHash?.contentEquals(hash) ?: false)) {
                        autoSecret?.let { backup(ai, it.copyOf()) }
                    }
                }
            }
        }
    }

    fun disableAuto() {
        autoJob?.cancel()
        autoJob = null
        autoSecret?.fill(' ')
        autoSecret = null
        lastBackupHash = null
        _state.value = _state.value.copy(autoBackup = false)
    }

    private fun progress(done: Long, total: Long) {
        _state.value = _state.value.copy(message = "Transferring ${done / 1024} / ${total / 1024} KiB")
    }
}
