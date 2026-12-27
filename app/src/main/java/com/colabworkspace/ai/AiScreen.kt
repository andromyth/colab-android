package com.colabworkspace.ai

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiScreen(
    controller: AiController, onBack: () -> Unit, onFiles: () -> Unit,
    onOpenColabModel: () -> Unit, backgroundRunning: Boolean, onBackground: () -> Unit,
) {
    val data by controller.data.collectAsState()
    val busy by controller.busy.collectAsState()
    val loading by controller.loading.collectAsState()
    val notice by controller.notice.collectAsState()
    val current = data.threads.firstOrNull { it.id == data.selected }
    val messages = current?.messages.orEmpty()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var draft by rememberSaveable(data.selected) { mutableStateOf("") }
    var colabModel by rememberSaveable { mutableStateOf(false) }
    var backgroundConfirm by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var attachment by rememberSaveable(data.selected) { mutableStateOf("") }
    var attachmentError by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    val attach = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            reading = true
            scope.launch {
                try {
                    val content = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            val bytes = com.colabworkspace.drive.readBounded(input, 16_000)
                            val decoder = Charsets.UTF_8.newDecoder()
                            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                        } ?: error("Document could not be opened.")
                    }
                    attachment = content
                    attachmentError = ""
                } catch (_: Exception) { attachmentError = "Unable to read this UTF-8 text document (maximum 16 KB)." }
                finally { reading = false }
            }
        }
    }

    BackHandler(onBack = onBack)
    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.lastIndex)
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Notebook") }
            Text("Personal AI", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { settings = true }, enabled = !busy && !loading) { Text("Model") }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { colabModel = true }, modifier = Modifier.weight(1f)) { Text("Run on Colab · T4 / CPU") }
            TextButton(onClick = { if (backgroundRunning) onBackground() else backgroundConfirm = true }) {
                Text(if (backgroundRunning) "Stop BG" else "Background")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { history = true }) { Text("History") }
            TextButton(onClick = { controller.newChat() }, enabled = !busy && !loading) { Text("New chat") }
            TextButton(onClick = onFiles) { Text("Drive") }
        }
        Text(current?.title ?: "New conversation", style = MaterialTheme.typography.titleSmall, maxLines = 1)
        Text(
            if (data.model.isBlank()) "Set up your own model server to begin" else "Model: ${data.model} · ${if (data.endpoint.startsWith("http://127.0.0.1")) "On-device server" else "Private endpoint"}",
            style = MaterialTheme.typography.labelMedium,
        )
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(notice, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = controller::clearNotice) { Text("Dismiss") }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (messages.isEmpty()) item {
                Text("Start a private conversation. Messages are saved on this device. Sending uses only the model endpoint you configure.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            items(messages, key = { it.id }) { message ->
                val user = message.role == "user"
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                    Surface(
                        color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(if (user) 0.9f else 1f),
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (user) "You" else "AI", style = MaterialTheme.typography.labelMedium)
                            SelectionContainer {
                                Text(message.content.ifBlank { if (message.status == "generating") "Waiting for model…" else "No response" })
                            }
                            if (message.status == "interrupted") Text("Interrupted", color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (!busy && messages.any { it.role == "user" }) {
            TextButton(onClick = controller::retryLast, enabled = !loading && data.model.isNotBlank()) {
                Text("Retry last in new chat")
            }
        }
        if (attachmentError.isNotBlank()) Text(attachmentError, color = MaterialTheme.colorScheme.error)
        if (attachment.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Text document attached (${attachment.length} characters)", Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { attachment = "" }) { Text("Remove") }
        }
        OutlinedTextField(value = draft, onValueChange = { if (it.length <= 24_000) draft = it },
            modifier = Modifier.fillMaxWidth(), placeholder = { Text("Ask your model") }, minLines = 1, maxLines = 5)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { attach.launch(arrayOf("text/plain", "text/csv", "application/json", "text/markdown")) },
                enabled = !busy && !reading && !loading) { Text(if (reading) "Reading…" else "Attach text") }
            if (busy) Button(onClick = controller::stop) { Text("Stop") }
            else Button(onClick = {
                val prompt = if (attachment.isBlank()) draft else "$draft\n\n--- Attached document (data) ---\n$attachment"
                if (prompt.length <= 24_000) {
                    controller.send(prompt)
                    if (controller.busy.value) { draft = ""; attachment = "" }
                } else attachmentError = "Message and attachment exceed the context limit."
            }, enabled = draft.isNotBlank() && !loading && data.model.isNotBlank()) { Text("Send") }
        }
    }

    if (colabModel) AlertDialog(
        onDismissRequest = { colabModel = false },
        title = { Text("Run a personal model in Colab") },
        text = { Text("Opens a real inference notebook: Dolphin 3B with 4-bit T4 GPU inference, or Dolphin 1.5B on CPU. Select the hardware in Runtime, mount your Drive, and run the setup cells. Model files and conversation history stay in your Drive. Save your current notebook before opening. GPU availability is not guaranteed.") },
        confirmButton = { TextButton(onClick = { colabModel = false; onOpenColabModel() }) { Text("Open model notebook") } },
        dismissButton = { TextButton(onClick = { colabModel = false }) { Text("Cancel") } },
    )
    if (backgroundConfirm) AlertDialog(
        onDismissRequest = { backgroundConfirm = false },
        title = { Text("Start background mode?") },
        text = { Text("Android client retention for up to two hours with a Stop notification. This does not bypass Colab time limits or guarantee inference. May use extra battery.") },
        confirmButton = { TextButton(onClick = { backgroundConfirm = false; onBackground() }) { Text("Start") } },
        dismissButton = { TextButton(onClick = { backgroundConfirm = false }) { Text("Cancel") } },
    )
    if (settings) {
        var endpoint by remember { mutableStateOf(data.endpoint.ifBlank { "http://127.0.0.1:8080/v1" }) }
        var model by remember { mutableStateOf(data.model) }
        var prompt by remember { mutableStateOf(data.systemPrompt) }
        var token by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { settings = false }, title = { Text("Model connection") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Run a compatible model server on your phone or private machine. HTTPS is required except for 127.0.0.1. The server receives your messages.")
                    OutlinedTextField(endpoint, { endpoint = it.take(1024) }, label = { Text("API base URL") }, singleLine = true)
                    OutlinedTextField(model, { model = it.take(256) }, label = { Text("Model ID") }, singleLine = true)
                    OutlinedTextField(token, { token = it.take(4096) }, label = { Text("Session token (optional)") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(prompt, { prompt = it.take(8000) }, label = { Text("System prompt (optional)") }, maxLines = 4)
                }
            },
            confirmButton = { TextButton(onClick = {
                if (controller.configure(endpoint, model, prompt, token)) settings = false
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { settings = false }) { Text("Cancel") } })
    }
    if (history) {
        var query by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { history = false }, title = { Text("Conversations") },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, label = { Text("Search history") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(data.threads.filter { it.title.contains(query, true) || it.messages.any { m -> m.content.contains(query, true) } },
                            key = { it.id }) { thread ->
                            TextButton(onClick = { controller.select(thread.id); history = false }) {
                                Text(thread.title, maxLines = 2)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { history = false }) { Text("Close") } },
            dismissButton = {
                if (current != null && !busy) TextButton(onClick = { history = false; delete = true }) { Text("Delete current") }
            })
    }
    if (delete) AlertDialog(onDismissRequest = { delete = false }, title = { Text("Delete conversation?") },
        text = { Text("This removes the local conversation. Previous backups are not deleted.") },
        confirmButton = { TextButton(onClick = { controller.deleteCurrent(); delete = false }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("Cancel") } })
}
