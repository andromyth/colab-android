package com.colabworkspace.util

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure URL helpers used by navigation policy, diagnostics redaction and downloads.
 *
 * These deliberately avoid android.net.Uri so the rules can be unit-tested on the JVM.
 * They never perform network access and never "fix" a URL after validation.
 */
object Urls {

    sealed interface Check {
        data class Valid(val url: String, val host: String) : Check
        data class Invalid(val reason: String) : Check
    }

    private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val HTTPS_URL = Regex("""(?i)\bhttps://[^\s"'<>]+""")

    /**
     * Normalizes user input from the URL bar. Bare hosts get https://. Anything
     * that already has a scheme is validated as-is so we never silently upgrade
     * or downgrade a scheme chosen by another application.
     */
    fun normalizeUserInput(input: String): Check {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Check.Invalid("Enter a URL.")
        if (trimmed.any { it.isWhitespace() }) return Check.Invalid("A URL cannot contain spaces.")
        val candidate = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            SCHEME_PREFIX.containsMatchIn(trimmed) -> trimmed
            else -> "https://$trimmed"
        }
        return checkHttps(candidate)
    }

    /** Strict top-level navigation check. Only HTTPS and about:blank are allowed. */
    fun checkHttps(raw: String): Check {
        val trimmed = raw.trim()
        if (trimmed == "about:blank") return Check.Valid(trimmed, "")
        val uri = parse(trimmed) ?: return Check.Invalid("This is not a valid URL.")
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return Check.Invalid("Only HTTPS pages can be opened in the workspace.")
        }
        val host = uri.host?.lowercase(Locale.ROOT)
        if (host.isNullOrBlank()) return Check.Invalid("The URL has no host.")
        if (uri.userInfo != null) return Check.Invalid("URLs containing credentials are blocked.")
        val port = uri.port
        if (port != -1 && port != 443) return Check.Invalid("Only the standard HTTPS port is allowed.")
        return Check.Valid(uri.toString(), host)
    }

    /** External intents are limited to known Colab/Drive destinations. */
    fun checkDeepLink(raw: String, trustedHosts: Set<String>): Check {
        val checked = checkHttps(raw)
        if (checked is Check.Invalid) return checked
        val host = (checked as Check.Valid).host
        if (host !in trustedHosts) {
            return Check.Invalid("This link is not a Colab or Drive notebook link.")
        }
        return checked
    }

    fun extractHttpsUrl(text: String): String? =
        HTTPS_URL.find(text)?.value?.trimEnd('.', ',', ')', ']', '>', '"', '\'')

    fun originOf(raw: String): String? {
        val uri = parse(raw) ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https" && scheme != "http") return null
        val port = uri.port
        return if (port == -1 || port == 443 || port == 80) "$scheme://$host" else "$scheme://$host:$port"
    }

    fun pathOf(raw: String): String? = parse(raw)?.path

    /**
     * Produces a safe display/storage file name from Content-Disposition, then
     * the URL path, then a conservative fallback. Never returns a path separator.
     */
    fun downloadFileName(contentDisposition: String?, rawUrl: String, fallback: String = "download.bin"): String {
        val fromHeader = contentDisposition?.let { parseContentDispositionName(it) }
        val fromUrl = parse(rawUrl)?.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val candidate = fromHeader ?: fromUrl ?: fallback
        return sanitizeFileName(candidate).ifBlank { fallback }
    }

    private fun parseContentDispositionName(value: String): String? {
        val extended = Regex("""(?i)filename\*\s*=\s*([^;]+)""").find(value)?.groupValues?.get(1)?.trim()
        if (extended != null) {
            val withoutQuotes = extended.trim('"')
            val encoded = withoutQuotes.substringAfter("''", withoutQuotes)
            return runCatching { URLDecoder.decode(encoded, StandardCharsets.UTF_8.name()) }.getOrNull()
        }
        val plain = Regex("""(?i)filename\s*=\s*("([^"]*)"|[^;]+)""").find(value) ?: return null
        return (plain.groupValues[2].ifBlank { plain.groupValues[1] }).trim().trim('"')
    }

    private fun sanitizeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("""\.{2,}"""), "_")
            .trim()
            .trimStart('.')
            .take(120)
        return cleaned
    }

    private fun parse(raw: String): URI? = try {
        URI(raw)
    } catch (_: Exception) {
        null
    }
}
