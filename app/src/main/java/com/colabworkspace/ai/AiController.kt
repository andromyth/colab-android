package com.colabworkspace.ai

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** App-scoped native conversations, independent of Gecko and Activity recreation. */
class AiController(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = ChatStore(File(context.filesDir, "personal-ai.json"))
    private val _notice = MutableStateFlow("")
    val notice = _notice.asStateFlow()
    private var storageHealthy = true
    private val _data = MutableStateFlow(ChatData())
    val data = _data.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val saves = Channel<ChatData>(Channel.CONFLATED)
    private var token = "" // session-only; never exported or logged
    private var client: AiClient? = null
    private var generation: Job? = null
    private var stopped = false

    init {
        scope.launch {
            val recovered = withContext(Dispatchers.IO) { runCatching { store.read() } }
            recovered.onSuccess { _data.value = it }.onFailure {
                storageHealthy = false
                _notice.value = "Local chat storage could not be read. It has not been overwritten."
            }
            _loading.value = false
        }
        scope.launch(Dispatchers.IO) {
            for (snapshot in saves) {
                runCatching { store.write(snapshot) }.onFailure {
                    _notice.value = "Chat could not be saved. Check available storage; export before closing."
                }
            }
        }
    }

    private fun id() = UUID.randomUUID().toString()
    private fun update(next: ChatData, persist: Boolean = true): Boolean {
        if (persist && (!storageHealthy || _loading.value)) return false
        if (persist) {
            // Reject invalid/oversized snapshots before replacing the current data.
            if (runCatching { ChatCodec.encode(next) }.isFailure) {
                _notice.value = "Chat storage limit reached. Export or remove an older conversation."
                return false
            }
        }
        _data.value = next
        if (persist) saves.trySend(next)
        return true
    }

    fun configure(endpoint: String, model: String, systemPrompt: String, sessionToken: String): Boolean {
        if (_busy.value || AiEndpoint.completionUrl(endpoint) == null || model.isBlank() ||
            endpoint.length > 1024 || model.length > 256 || systemPrompt.length > 8000 ||
            sessionToken.length > 4096 || sessionToken.any { it == '\r' || it == '\n' }) {
            _notice.value = "Use a valid HTTPS/127.0.0.1 endpoint, model name and bounded settings."
            return false
        }
        val clean = endpoint.trim()
        if (clean != _data.value.endpoint) token = ""
        if (!update(_data.value.copy(endpoint = clean, model = model.trim(), systemPrompt = systemPrompt))) return false
        token = sessionToken
        _notice.value = "Model settings saved. Access token is kept only for this app session."
        return true
    }

    fun newChat() {
        if (_busy.value || _data.value.threads.size >= 500) return
        val thread = ChatThread(id(), "New conversation")
        update(_data.value.copy(threads = listOf(thread) + _data.value.threads, selected = thread.id))
    }

    fun select(threadId: String) {
        if (_data.value.threads.any { it.id == threadId }) update(_data.value.copy(selected = threadId))
    }

    fun deleteCurrent() {
        if (_busy.value) return
        val threads = _data.value.threads.filterNot { it.id == _data.value.selected }
        update(_data.value.copy(threads = threads, selected = threads.firstOrNull()?.id))
    }

    fun send(text: String) {
        if (_busy.value || _loading.value || !storageHealthy || text.isBlank()) return
        if (text.length > 24_000) { _notice.value = "Prompt exceeds the 24,000-character limit."; return }
        if (AiEndpoint.completionUrl(_data.value.endpoint) == null || _data.value.model.isBlank()) {
            _notice.value = "Configure your model server before sending."; return
        }
        if (_data.value.selected == null) newChat()
        val state = _data.value
        val thread = state.threads.firstOrNull { it.id == state.selected } ?: return
        if (thread.messages.size > 998) { _notice.value = "Start a new conversation."; return }
        val user = ChatMessage(id(), "user", text.trim())
        val answer = ChatMessage(id(), "assistant", "", "generating")
        val history = thread.messages.filter { it.status == "complete" } + user
        val titled = thread.copy(title = if (thread.messages.isEmpty()) text.trim().take(60) else thread.title,
            messages = thread.messages + user + answer)
        if (!update(state.copy(threads = state.threads.map { if (it.id == thread.id) titled else it }))) return
        _busy.value = true
        stopped = false
        _notice.value = ""
        val engine = AiClient().also { client = it }
        generation = scope.launch {
            var accumulated = ""
            var lastSave = System.currentTimeMillis()
            fun publishAnswer(status: String, persist: Boolean) {
                replaceAnswer(thread.id, answer.copy(content = accumulated, status = status), persist)
            }
            try {
                engine.generate(state.endpoint, state.model, token, history, state.systemPrompt) { chunk ->
                    withContext(Dispatchers.Main.immediate) {
                        accumulated += chunk
                        val now = System.currentTimeMillis()
                        val checkpoint = now - lastSave >= 1000
                        publishAnswer("generating", checkpoint)
                        if (checkpoint) lastSave = now
                    }
                }
                publishAnswer("complete", true)
            } catch (e: CancellationException) {
                publishAnswer("interrupted", true)
                _notice.value = "Generation stopped."
            } catch (_: Exception) {
                publishAnswer("interrupted", true)
                _notice.value = if (stopped) "Generation stopped." else
                    "Model response failed or was interrupted. Check server, model and network."
            } finally {
                client = null
                generation = null
                _busy.value = false
            }
        }
    }

    private fun replaceAnswer(threadId: String, message: ChatMessage, persist: Boolean) {
        val state = _data.value
        update(state.copy(threads = state.threads.map { thread ->
            if (thread.id == threadId) thread.copy(messages = thread.messages.map {
                if (it.id == message.id) message else it
            }) else thread
        }), persist)
    }

    fun retryLast() {
        if (_busy.value || _loading.value || !storageHealthy) return
        val state = _data.value
        val original = state.threads.firstOrNull { it.id == state.selected } ?: return
        val lastUser = original.messages.indexOfLast { it.role == "user" }
        if (lastUser < 0 || state.threads.size >= 500) return
        val branch = ChatThread(id(), (original.title + " (retry)").take(160), original.messages.take(lastUser))
        if (update(state.copy(threads = listOf(branch) + state.threads, selected = branch.id))) {
            send(original.messages[lastUser].content)
        }
    }

    fun stop() {
        stopped = true
        val engine = client
        generation?.cancel()
        if (engine != null) scope.launch(Dispatchers.IO) { engine.stop() }
    }
    fun clearNotice() { _notice.value = "" }
    fun snapshot(): ByteArray = ChatCodec.encode(_data.value)

    /** Merge without replacing a divergent local conversation. */
    fun restore(bytes: ByteArray) {
        require(!_busy.value && !_loading.value && storageHealthy) { "Chat storage is busy or unavailable." }
        val backup = ChatCodec.decode(bytes)
        val state = _data.value
        val imported = ArrayList<ChatThread>()
        backup.threads.forEach { thread ->
            val local = state.threads.firstOrNull { it.id == thread.id }
            when {
                local == null -> imported += thread
                local == thread || state.threads.any {
                    it.title == (thread.title + " (restored copy)").take(160) && it.messages == thread.messages
                } -> Unit
                else -> imported += thread.copy(id = id(), title = (thread.title + " (restored copy)").take(160))
            }
        }
        val all = state.threads + imported
        require(all.size <= 500) { "Too many restored conversations." }
        val next = if (state.threads.isEmpty()) backup.copy(threads = all, selected = all.firstOrNull()?.id)
        else state.copy(threads = all, selected = state.selected ?: all.firstOrNull()?.id)
        require(update(next)) { "Chat storage unavailable." }
        _notice.value = "Imported ${imported.size} conversation(s). Existing conversations were preserved."
    }
}
