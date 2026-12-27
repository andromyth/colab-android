package com.colabworkspace.ai

import java.net.URI

object AiEndpoint {
    /** Explicit HTTPS private server, or a loopback-only local model server. */
    fun completionUrl(input: String): String? {
        val uri = runCatching { URI(input.trim()) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        if (uri.scheme != "https" && !(uri.scheme == "http" && host == "127.0.0.1")) return null
        if (uri.rawPath?.contains("..") == true) return null
        val base = uri.toASCIIString().trimEnd('/')
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }
}
