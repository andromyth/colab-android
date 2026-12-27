package com.colabworkspace.drive

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class DriveFile(val id: String, val name: String, val size: Long, val mime: String, val backup: Boolean)
class DriveException(val status: Int) : Exception("Google Drive returned HTTP $status.")

/** Only app-created/user-authorized files under drive.file. No browser cookies. */
internal class DriveClient(private val token: String) {
    private val api = "https://www.googleapis.com/drive/v3"
    private val uploadApi = "https://www.googleapis.com/upload/drive/v3/files"
    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
    private fun connection(url: String, method: String): HttpURLConnection {
        val uri = URI(url)
        require(uri.scheme == "https" && uri.host in setOf("www.googleapis.com", "upload.googleapis.com") &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443))
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Authorization", "Bearer $token")
        }
    }

    private fun response(c: HttpURLConnection): JSONObject {
        val code = c.responseCode
        if (code !in 200..299) throw DriveException(code)
        return c.inputStream.use { JSONObject(readBounded(it, 2 * 1024 * 1024).toString(Charsets.UTF_8)) }
    }

    private fun json(url: String, method: String = "GET", value: JSONObject? = null): JSONObject {
        val c = connection(url, method)
        try {
            if (value != null) {
                val bytes = value.toString().toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            return response(c)
        } finally { c.disconnect() }
    }

    fun workspace(): String {
        val query = "trashed = false and mimeType = 'application/vnd.google-apps.folder' and appProperties has { key='workspace' and value='colab-android-v1' }"
        val existing = json("$api/files?q=${enc(query)}&fields=files(id,name)&pageSize=100")
            .optJSONArray("files")
        if (existing != null && existing.length() > 0) return existing.getJSONObject(0).getString("id")
        return json("$api/files?fields=id", "POST", JSONObject()
            .put("name", "ColabAndroidWorkspace")
            .put("mimeType", "application/vnd.google-apps.folder")
            .put("appProperties", JSONObject().put("workspace", "colab-android-v1"))).getString("id")
    }

    fun files(folder: String): List<DriveFile> {
        require(folder.matches(Regex("[A-Za-z0-9_-]+")))
        val result = ArrayList<DriveFile>()
        var page: String? = null
        do {
            val query = "'$folder' in parents and trashed = false"
            val url = "$api/files?q=${enc(query)}&orderBy=createdTime%20desc&pageSize=100&fields=nextPageToken,files(id,name,size,mimeType,appProperties)" +
                (page?.let { "&pageToken=${enc(it)}" } ?: "")
            val payload = json(url)
            val array = payload.getJSONArray("files")
            for (i in 0 until array.length()) {
                val f = array.getJSONObject(i)
                result += DriveFile(f.getString("id"), f.getString("name"),
                    f.optString("size", "-1").toLongOrNull() ?: -1L, f.optString("mimeType"),
                    f.optJSONObject("appProperties")?.optString("kind") == "ai-backup-v1")
            }
            page = payload.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (page != null && result.size < 1000)
        return result
    }

    fun upload(folder: String, file: File, name: String, mime: String, backup: Boolean,
        progress: (Long, Long) -> Unit): String {
        val metadata = JSONObject().put("name", name.take(160)).put("mimeType", mime)
            .put("parents", org.json.JSONArray().put(folder))
        if (backup) metadata.put("appProperties", JSONObject().put("kind", "ai-backup-v1"))
        val total = file.length()
        if (total == 0L) return emptyUpload(metadata, mime)
        val start = connection("$uploadApi?uploadType=resumable&fields=id,size", "POST")
        val session: String
        try {
            val payload = metadata.toString().toByteArray(Charsets.UTF_8)
            start.doOutput = true
            start.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            start.setRequestProperty("X-Upload-Content-Type", mime)
            start.setRequestProperty("X-Upload-Content-Length", total.toString())
            start.setFixedLengthStreamingMode(payload.size)
            start.outputStream.use { it.write(payload) }
            val status = start.responseCode
            if (status !in 200..299) throw DriveException(status)
            session = start.getHeaderField("Location") ?: error("Drive did not return an upload session.")
        } finally { start.disconnect() }
        var offset = 0L
        var stalls = 0
        RandomAccessFile(file, "r").use { input ->
            while (offset < total) {
                val before = offset
                try {
                    val length = minOf(1024L * 1024, total - offset).toInt()
                    val bytes = ByteArray(length)
                    input.seek(offset)
                    input.readFully(bytes)
                    val c = connection(session, "PUT")
                    try {
                        c.doOutput = true
                        c.setRequestProperty("Content-Type", mime)
                        c.setRequestProperty("Content-Range", "bytes $offset-${offset + length - 1}/$total")
                        c.setFixedLengthStreamingMode(length)
                        c.outputStream.use { it.write(bytes) }
                        when (val status = c.responseCode) {
                            200, 201 -> return verifiedId(response(c), total, progress)
                            308 -> offset = received(c, total)
                            else -> throw DriveException(status)
                        }
                    } finally { c.disconnect() }
                } catch (e: Exception) {
                    if (e is DriveException && e.status !in listOf(429, 500, 502, 503, 504)) throw e
                    if (++stalls > 3) throw e
                    Thread.sleep(500L * stalls)
                    // Query the accepted offset rather than resending blindly.
                    val probe = connection(session, "PUT")
                    try {
                        probe.doOutput = true
                        probe.setRequestProperty("Content-Range", "bytes */$total")
                        probe.setFixedLengthStreamingMode(0)
                        probe.outputStream.use { }
                        when (val status = probe.responseCode) {
                            200, 201 -> return verifiedId(response(probe), total, progress)
                            308 -> offset = received(probe, total)
                            else -> throw DriveException(status)
                        }
                    } finally { probe.disconnect() }
                }
                if (offset > before) stalls = 0
                else if (++stalls > 3) error("Upload stopped making progress.")
                progress(offset, total)
            }
        }
        error("Drive did not confirm upload completion.")
    }

    private fun received(c: HttpURLConnection, total: Long): Long {
        val range = c.getHeaderField("Range") ?: return 0
        val end = Regex("bytes=0-(\\d+)").matchEntire(range)?.groupValues?.get(1)?.toLongOrNull()
            ?: error("Unexpected Drive upload range.")
        require(end in 0 until total)
        return end + 1
    }

    private fun verifiedId(response: JSONObject, total: Long, progress: (Long, Long) -> Unit): String {
        require(response.optString("size").toLongOrNull() == total) { "Drive reported an unexpected file length." }
        progress(total, total)
        return response.getString("id")
    }

    private fun emptyUpload(metadata: JSONObject, mime: String): String {
        val boundary = "colab-" + UUID.randomUUID()
        val bytes = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
            metadata + "\r\n--$boundary\r\nContent-Type: $mime\r\n\r\n\r\n--$boundary--\r\n")
            .toByteArray(Charsets.UTF_8)
        val c = connection("$uploadApi?uploadType=multipart&fields=id,size", "POST")
        try {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            return verifiedId(response(c), 0L) { _, _ -> }
        } finally { c.disconnect() }
    }

    fun download(file: DriveFile, output: OutputStream, maxBytes: Long = Long.MAX_VALUE) {
        require(file.id.matches(Regex("[A-Za-z0-9_-]+")))
        val c = connection("$api/files/${file.id}?alt=media", "GET")
        try {
            val code = c.responseCode
            if (code !in 200..299) throw DriveException(code)
            val copied = c.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= maxBytes) { "File exceeds size limit." }
                    output.write(buffer, 0, count)
                }
                total
            }
            require(file.size < 0 || copied == file.size) { "Incomplete download." }
        } finally { c.disconnect() }
    }
}

internal fun readBounded(input: InputStream, max: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        require(output.size() + n <= max) { "File exceeds size limit." }
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}
