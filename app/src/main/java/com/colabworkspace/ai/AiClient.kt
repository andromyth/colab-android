package com.colabworkspace.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** OpenAI-compatible protocol, not a hosted API dependency. */
class AiClient {
    private val cancelled = AtomicBoolean(false)
    private val active = AtomicReference<HttpURLConnection?>(null)

    fun stop() {
        cancelled.set(true)
        active.getAndSet(null)?.disconnect()
    }

    suspend fun generate(
        endpoint: String, model: String, token: String, messages: List<ChatMessage>,
        systemPrompt: String, onChunk: suspend (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val url = AiEndpoint.completionUrl(endpoint) ?: error("Enter a valid HTTPS or loopback model endpoint.")
        val conversation = JSONArray()
        if (systemPrompt.isNotBlank()) conversation.put(JSONObject().put("role", "system").put("content", systemPrompt))
        var budget = 24_000
        val recent = messages.asReversed().takeWhile { message ->
            budget -= message.content.length
            budget >= 0
        }.asReversed()
        require(recent.isNotEmpty()) { "Prompt is too large for the configured context budget." }
        recent.forEach { conversation.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject().put("model", model).put("messages", conversation)
            .put("stream", true).put("max_tokens", 1024).toString().toByteArray(Charsets.UTF_8)
        check(!cancelled.get()) { "Generation cancelled." }
        val connection = URL(url).openConnection() as HttpURLConnection
        active.set(connection)
        try {
            check(!cancelled.get()) { "Generation cancelled." }
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 120_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "text/event-stream, application/json")
            if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status !in 200..299) error("Model server returned HTTP $status. Check its address, model and credentials.")
            var finished = false
            var total = 0
            suspend fun emit(value: String) {
                if (value.isEmpty()) return
                total += value.length
                require(total <= 65_536) { "Response exceeded the local output limit." }
                onChunk(value)
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                if (connection.contentType.orEmpty().contains("text/event-stream", ignoreCase = true)) {
                    while (true) {
                        ensureActive()
                        check(!cancelled.get()) { "Generation cancelled." }
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val value = line.substringAfter("data:").trim()
                        if (value == "[DONE]") { finished = true; break }
                        val chunk = JSONObject(value)
                        if (chunk.has("error")) error("The model server reported an error.")
                        val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: continue
                        emit(choice.optJSONObject("delta")?.optString("content").orEmpty())
                        if (!choice.isNull("finish_reason") && choice.optString("finish_reason").isNotBlank()) finished = true
                    }
                } else {
                    // Some compatible servers return a single completion object.
                    val buffer = CharArray(4096)
                    val text = StringBuilder()
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        require(text.length + count <= 256_000) { "Server response too large." }
                        text.append(buffer, 0, count)
                    }
                    val choice = JSONObject(text.toString()).getJSONArray("choices").getJSONObject(0)
                    emit(choice.getJSONObject("message").getString("content"))
                    finished = true
                }
            }
            require(finished && total > 0) { "Model response was incomplete or empty." }
        } finally {
            active.compareAndSet(connection, null)
            connection.disconnect()
        }
    }
}
