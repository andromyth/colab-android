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

    fun forUrlBar(input: String): Urls.Check = Urls.normalizeUserInput(input)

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

    fun isTrustedHost(host: String?): Boolean = host in TRUSTED_DEEP_LINK_HOSTS
}
