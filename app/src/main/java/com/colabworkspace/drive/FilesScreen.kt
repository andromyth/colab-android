package com.colabworkspace.drive

import android.content.ClipData
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.colabworkspace.ai.AiController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    ai: AiController, drive: DriveController, onBack: () -> Unit, onConnect: () -> Unit,
    onChooseAccount: () -> Unit, onOpenDrive: () -> Unit, onOAuthSettings: () -> Unit, signingSha1: String,
) {
    val state by drive.state.collectAsState()
    val chatBusy by ai.busy.collectAsState()
    val chatLoading by ai.loading.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var localBusy by remember { mutableStateOf(false) }
    var localStatus by remember { mutableStateOf("") }
    var selectedDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedRestore by remember { mutableStateOf<DriveFile?>(null) }
    var sourceUri by rememberSaveable { mutableStateOf<String?>(null) }
    var showOAuthDetails by rememberSaveable { mutableStateOf(false) }

    val shareUpload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = context.contentResolver.getType(uri) ?: "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Selected file", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { context.startActivity(Intent.createChooser(share, "Choose Google Drive to upload")) }
                .onFailure { localStatus = "No app can receive the selected file. Use the Drive web/app button." }
        }
    }

    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) drive.upload(uri)
    }
    val download = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = state.files.firstOrNull { it.id == selectedDownloadId }
        selectedDownloadId = null
        if (file != null && uri != null) drive.download(file, uri)
    }
    // SAF fallback: copy explicitly selected file into a chosen provider (e.g.
    // Drive if its DocumentsProvider is exposed), even without native OAuth.
    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val src = sourceUri?.let(android.net.Uri::parse)
        sourceUri = null
        if (src != null && destination != null) {
            localBusy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(src)?.use { input ->
                            context.contentResolver.openOutputStream(destination, "wt")?.use { output -> input.copyTo(output) }
                                ?: error("Destination unavailable.")
                        } ?: error("Source unavailable.")
                    }
                    localStatus = "File copied to the selected destination."
                } catch (_: Exception) { localStatus = "Copy interrupted. The destination may contain a partial file." }
                finally { localBusy = false }
            }
        }
    }
    val pickCopy = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            sourceUri = uri.toString()
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "uploaded-file"
            runCatching { saveCopy.launch(name.take(160)) }.onFailure {
                sourceUri = null; localStatus = "No compatible destination picker."
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && passphrase.length >= 12 && passphrase == confirm) {
            localBusy = true
            val secret = passphrase.toCharArray()
            scope.launch {
                try {
                    val snapshot = ai.snapshot()
                    try {
                        withContext(Dispatchers.IO) {
                            val encrypted = BackupCrypto.encrypt(snapshot, secret)
                            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(encrypted) }
                                ?: error("Destination unavailable.")
                        }
                    } finally { snapshot.fill(0) }
                    localStatus = "Encrypted backup saved to the selected destination."
                } catch (_: Exception) { localStatus = "Backup export failed. Check storage and retry." }
                finally { secret.fill(' '); localBusy = false }
            }
        } else if (uri != null) localStatus = "Recovery passphrase unavailable; enter it again and retry."
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && passphrase.length >= 12 && !chatBusy) {
            localBusy = true
            val secret = passphrase.toCharArray()
            scope.launch {
                try {
                    val plain = withContext(Dispatchers.IO) {
                        val encrypted = context.contentResolver.openInputStream(uri)?.use { readBounded(it, 8 * 1024 * 1024 + 64) }
                            ?: error("Backup unavailable.")
                        BackupCrypto.decrypt(encrypted, secret)
                    }
                    try { ai.restore(plain) } finally { plain.fill(0) }
                    localStatus = "Backup imported. Existing chats were preserved."
                } catch (_: Exception) { localStatus = "Restore failed: wrong passphrase, corrupt or unsupported backup." }
                finally { secret.fill(' '); localBusy = false }
            }
        } else if (uri != null) localStatus = "Enter the recovery passphrase and ensure AI is idle."
    }

    BackHandler(onBack = onBack)
    val idle = !state.busy && !state.authorizing && !localBusy
    val validNewSecret = passphrase.length >= 12 && passphrase == confirm
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Files & Drive", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        }
        if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.message.isNotBlank()) Text(state.message, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(vertical = 4.dp))
        if (localStatus.isNotBlank()) Text(localStatus, style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                Text("Google Drive", style = MaterialTheme.typography.titleMedium)
                Text("Connect Google for app-created Drive files and backups. Colab's runtime mount is separate.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.connected) {
                        Button(onClick = drive::refresh, enabled = idle) { Text("Refresh") }
                        TextButton(onClick = drive::disconnect, enabled = idle) { Text("Disconnect") }
                    } else Button(onClick = onConnect, enabled = idle) {
                        Text(if (state.authorizing) "Waiting for Google…" else "Connect Google")
                    }
                }
                if (!state.connected) OutlinedButton(onClick = onChooseAccount, enabled = idle,
                    modifier = Modifier.fillMaxWidth()) { Text("Choose Google account") }
                if (state.connected) Button(onClick = { upload.launch(arrayOf("*/*")) }, enabled = idle,
                    modifier = Modifier.fillMaxWidth()) { Text("Upload a file to Drive") }
                OutlinedButton(onClick = onOpenDrive, modifier = Modifier.fillMaxWidth()) { Text("Open Google Drive") }
                OutlinedButton(onClick = { shareUpload.launch(arrayOf("*/*")) }, enabled = idle,
                    modifier = Modifier.fillMaxWidth()) { Text("Upload via Drive app") }
                Text("The Drive app or system browser can access your account independently of app-specific OAuth.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { showOAuthDetails = !showOAuthDetails }) {
                    Text(if (showOAuthDetails) "Hide OAuth setup" else "OAuth setup / signing fingerprint")
                }
                if (showOAuthDetails) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("For direct API connection, enable Google Drive API in your Google Cloud project, configure consent, and register an Android OAuth client with this exact installed APK identity.")
                            SelectionContainer {
                                Text("Package: ${context.packageName}\nSigning SHA-1: $signingSha1")
                            }
                            Text("If consent is in testing, add your Google account as a test user.")
                            TextButton(onClick = onOAuthSettings) { Text("Open Google Cloud credentials") }
                        }
                    }
                }
                OutlinedButton(onClick = { pickCopy.launch(arrayOf("*/*")) }, enabled = idle,
                    modifier = Modifier.fillMaxWidth()) { Text("Copy file using Android picker") }
                Text("Choose Drive in the system picker if your device exposes its provider.", style = MaterialTheme.typography.labelSmall)
            }
            item {
                HorizontalDivider()
                Text("Colab runtime mount", style = MaterialTheme.typography.titleMedium)
                Text("In a connected Colab notebook, run the following and complete Google consent. This app will not reload the notebook after consent.")
                SelectionContainer {
                    Text("from google.colab import drive\ndrive.mount('/content/drive')",
                        style = MaterialTheme.typography.bodyMedium)
                }
                Text("Verify the mounted folder in the notebook. A Drive API connection does not establish a VM mount.",
                    style = MaterialTheme.typography.bodySmall)
            }
            item {
                HorizontalDivider()
                Text("AI backup & restore", style = MaterialTheme.typography.titleMedium)
                Text("History and settings are encrypted using your recovery passphrase. Tokens are excluded. Losing the passphrase prevents restore.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(passphrase, { passphrase = it.take(256) }, label = { Text("Recovery passphrase (12+ characters)") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(confirm, { confirm = it.take(256) }, label = { Text("Confirm for new backup") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                if (state.connected) {
                    Button(onClick = { drive.backup(ai, passphrase.toCharArray()) },
                        enabled = idle && !chatBusy && !chatLoading && validNewSecret, modifier = Modifier.fillMaxWidth()) {
                        Text("Back up AI chats to Drive")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = state.autoBackup, onCheckedChange = { value ->
                            if (value) drive.enableAuto(ai, passphrase.toCharArray()) else drive.disableAuto()
                        }, enabled = state.autoBackup || (idle && validNewSecret && !chatLoading))
                        Spacer(Modifier.width(8.dp))
                        Text("Automatic backup while app process is active", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(onClick = { export.launch("colab-ai-backup.caib") },
                    enabled = idle && !chatBusy && !chatLoading && validNewSecret, modifier = Modifier.fillMaxWidth()) { Text("Export encrypted backup using picker") }
                OutlinedButton(onClick = { import.launch(arrayOf("*/*")) },
                    enabled = idle && !chatBusy && !chatLoading && passphrase.length >= 12, modifier = Modifier.fillMaxWidth()) { Text("Restore encrypted backup using picker") }
            }
            if (state.connected) {
                item { HorizontalDivider(); Text("Workspace files", style = MaterialTheme.typography.titleMedium) }
                if (state.files.isEmpty()) item { Text("No files yet. Upload a file or back up your AI conversations.") }
                items(state.files, key = { it.id }) { file ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text(file.name, style = MaterialTheme.typography.titleSmall)
                            Text(if (file.backup) "Encrypted AI backup" else "${if (file.size >= 0) "${file.size / 1024} KiB" else "Size unknown"}",
                                style = MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton(onClick = {
                                    selectedDownloadId = file.id
                                    download.launch(file.name.take(120))
                                }, enabled = idle) { Text("Download") }
                                if (file.backup) TextButton(onClick = { selectedRestore = file },
                                    enabled = idle && !chatBusy && !chatLoading && passphrase.length >= 12) { Text("Restore") }
                            }
                        }
                    }
                }
            }
        }
    }
    selectedRestore?.let { file ->
        AlertDialog(onDismissRequest = { selectedRestore = null }, title = { Text("Restore backup?") },
            text = { Text("Import ${file.name}. Existing conversations will be preserved, and divergent versions imported as copies.") },
            confirmButton = { TextButton(onClick = { selectedRestore = null; drive.restore(ai, file, passphrase.toCharArray()) }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { selectedRestore = null }) { Text("Cancel") } })
    }
}
