package com.colabworkspace.diagnostics

import com.colabworkspace.util.Urls

/**
 * Defense-in-depth redaction for local diagnostics.
 *
 * Diagnostics are local-only and the call sites avoid sensitive data in the first
 * place. This layer exists so a future careless log statement cannot silently
 * write cookies, OAuth values, emails or full URLs to disk.
 */
object Redactor {
    private val URL = Regex("""(?i)\bhttps?://[^\s"'<>]+""")
    private val EMAIL = Regex("""(?i)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b""")
    private val SECRET_PAIR = Regex(
        """(?i)\b(cookie|set-cookie|authorization|oauth[_-]?code|access[_-]?token|refresh[_-]?token|id[_-]?token|password|passwd|secret|api[_-]?key|sid|hsid|ssid|apisid|sapisid|__secure-[a-z0-9_-]+)\b\s*[:=]\s*([^\s&,;]+)"""
    )
    private val BEARER = Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/-]+=*""")

    fun redact(input: String): String {
        var output = input.replace('\n', ' ').replace('\r', ' ')
        output = URL.replace(output) { match ->
            Urls.originOf(match.value) ?: "[url]"
        }
        output = EMAIL.replace(output, "[email]")
        output = BEARER.replace(output, "Bearer [redacted]")
        output = SECRET_PAIR.replace(output) { match ->
            "${match.groupValues[1]}=[redacted]"
        }
        return output.take(500)
    }
}
