package com.colabworkspace.ai

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatMessage(val id: String, val role: String, val content: String, val status: String = "complete")
data class ChatThread(val id: String, val title: String, val messages: List<ChatMessage> = emptyList())
data class ChatData(
    val threads: List<ChatThread> = emptyList(),
    val selected: String? = null,
    val endpoint: String = "",
    val model: String = "",
    val systemPrompt: String = "",
)

internal object ChatCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    fun encode(data: ChatData): ByteArray = JSONObject()
        .put("schema", 1).put("selected", data.selected ?: JSONObject.NULL)
        .put("endpoint", data.endpoint).put("model", data.model).put("systemPrompt", data.systemPrompt)
        .put("threads", JSONArray().apply {
            data.threads.forEach { thread ->
                put(JSONObject().put("id", thread.id).put("title", thread.title)
                    .put("messages", JSONArray().apply {
                        thread.messages.forEach { message ->
                            put(JSONObject().put("id", message.id).put("role", message.role)
                                .put("content", message.content).put("status", message.status))
                        }
                    }))
            }
        }).toString().toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) { "Chat storage limit reached. Export or delete older chats." } }

    fun decode(bytes: ByteArray): ChatData {
        require(bytes.size <= MAX_BYTES) { "Backup is too large." }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getInt("schema") == 1) { "Unsupported chat backup version." }
        val array = json.getJSONArray("threads")
        require(array.length() <= 500)
        val threads = (0 until array.length()).map { index ->
            val thread = array.getJSONObject(index)
            val messages = thread.getJSONArray("messages")
            require(messages.length() <= 1000)
            ChatThread(
                id = checkedId(thread.getString("id")),
                title = thread.getString("title").also { require(it.length <= 160) },
                messages = (0 until messages.length()).map { i ->
                    val m = messages.getJSONObject(i)
                    ChatMessage(checkedId(m.getString("id")), m.getString("role").also {
                        require(it == "user" || it == "assistant")
                    }, m.getString("content").also { require(it.length <= 65_536) },
                        when (m.getString("status")) {
                            "complete" -> "complete"
                            else -> "interrupted"
                        })
                }.also { require(it.map { m -> m.id }.distinct().size == it.size) },
            )
        }.also { require(it.map { t -> t.id }.distinct().size == it.size) }
        val endpoint = json.optString("endpoint")
        val model = json.optString("model")
        val prompt = json.optString("systemPrompt")
        require(endpoint.length <= 1024 && model.length <= 256 && prompt.length <= 8_000)
        require(endpoint.isBlank() || AiEndpoint.completionUrl(endpoint) != null)
        return ChatData(threads, json.optString("selected").takeIf { id -> threads.any { it.id == id } },
            endpoint, model, prompt)
    }

    private fun checkedId(id: String): String = UUID.fromString(id).toString().also { require(it == id) }
}

internal class ChatStore(file: File) {
    private val atomic = AtomicFile(file)
    @Synchronized fun read(): ChatData {
        return try {
            ChatCodec.decode(atomic.openRead().use { com.colabworkspace.drive.readBounded(it, ChatCodec.MAX_BYTES) })
        } catch (e: java.io.FileNotFoundException) {
            if (atomic.baseFile.exists()) throw e else ChatData()
        }
    }

    @Synchronized fun write(data: ChatData) {
        val bytes = ChatCodec.encode(data)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }
}
