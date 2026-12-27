package com.colabworkspace.util

/** HTML accept lists may contain extensions; SAF expects MIME types. */
object UploadMimeTypes {
    private val mime = Regex("^[A-Za-z0-9.+_-]+/(?:[A-Za-z0-9.+_-]+|\\*)$")
    private val extensions = mapOf(
        ".csv" to "text/csv", ".txt" to "text/plain", ".json" to "application/json",
        ".pdf" to "application/pdf", ".png" to "image/png", ".jpg" to "image/jpeg",
        ".jpeg" to "image/jpeg", ".zip" to "application/zip",
    )

    fun normalize(raw: Array<String>?): Array<String> {
        val values = raw.orEmpty().flatMap { it.split(',') }.map { it.trim().lowercase(java.util.Locale.ROOT) }
            .filter { it.isNotEmpty() }
        if (values.isEmpty() || values.any { it == "*/*" }) return arrayOf("*/*")
        val normalized = values.map { extensions[it] ?: it }
        // Unknown extensions (e.g. .ipynb/.gguf) may be reported as generic
        // octet-stream by cloud providers. Let the website validate the file.
        if (normalized.any { !mime.matches(it) }) return arrayOf("*/*")
        return normalized.distinct().toTypedArray()
    }
}
