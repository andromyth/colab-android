package com.colabworkspace.browser

import com.colabworkspace.util.Urls

/**
 * Navigation policy for the workspace.
 *
 * In-page navigation may reach any HTTPS origin because OAuth, Drive and GitHub
 * import legitimately cross origins. External intents are restricted to the
 * notebook hosts this app claims to handle, so another app cannot use a share
 * intent to force-load an arbitrary page.
 */
object UrlPolicy {
    const val COLAB_HOME = "https://colab.research.google.com/"
    val TRUSTED_DEEP_LINK_HOSTS = setOf(
        "colab.research.google.com",
        "drive.google.com",
    )

    fun forUrlBar(input: String): Urls.Check =
        if (isBlankPage(input)) Urls.Check.Valid(COLAB_HOME, "colab.research.google.com")
        else Urls.normalizeUserInput(input)

    fun isBlankPage(url: String): Boolean =
        url.trim().substringBefore('#').substringBefore('?').equals("about:blank", ignoreCase = true)

    fun forTopLevelNavigation(raw: String): Urls.Check = Urls.checkHttps(raw)

    /**
     * Popups (e.g. OAuth flows) frequently call `window.open("")` or
     * `window.open("about:blank")` and navigate asynchronously afterwards.
     * Every actual navigation inside the popup still passes through
     * [forTopLevelNavigation].
     */
    fun forPopupRequest(raw: String?): Urls.Check {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return Urls.Check.Valid("about:blank", "")
        return forTopLevelNavigation(trimmed)
    }

    fun forExternalIntent(raw: String): Urls.Check = Urls.checkDeepLink(raw, TRUSTED_DEEP_LINK_HOSTS)

    fun forSharedText(text: String): Urls.Check {
        val extracted = Urls.extractHttpsUrl(text)
            ?: return Urls.Check.Invalid("No HTTPS notebook link was found in the shared text.")
        return forExternalIntent(extracted)
    }

    /** Persist only notebook navigation, never authentication redirect parameters. */
    fun restorableNotebookUrl(raw: String): String? {
        val checked = Urls.checkHttps(raw) as? Urls.Check.Valid ?: return null
        if (checked.host != "colab.research.google.com") return null
        val path = java.net.URI(checked.url).rawPath.orEmpty().ifEmpty { "/" }
        return "https://colab.research.google.com$path"
    }

    fun isTrustedHost(host: String?): Boolean = host in TRUSTED_DEEP_LINK_HOSTS
}

/** Only the main session uses this gate. OAuth popups can start blank. */
internal class StartupNavigation(initial: String) {
    private var pending: String? = initial
    var hasPage = false
        private set

    fun takeInitial(): String? = pending.also { pending = null }
    fun cancel() { pending = null }

    fun observe(url: String): Boolean {
        if (url.isBlank() || UrlPolicy.isBlankPage(url)) return false
        cancel()
        hasPage = true
        return true
    }
}
