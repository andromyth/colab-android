package com.colabworkspace.browser

import com.colabworkspace.util.Urls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlPolicyTest {

    @Test
    fun `top level navigation allows any https origin`() {
        assertTrue(
            UrlPolicy.forTopLevelNavigation("https://github.com/googlecolab/colabtools") is Urls.Check.Valid,
        )
    }

    @Test
    fun `top level navigation rejects http`() {
        assertTrue(
            UrlPolicy.forTopLevelNavigation("http://colab.research.google.com") is Urls.Check.Invalid,
        )
    }

    @Test
    fun `external intents accept colab links`() {
        val result = UrlPolicy.forExternalIntent("https://colab.research.google.com/drive/abc")
        assertEquals("colab.research.google.com", (result as Urls.Check.Valid).host)
    }

    @Test
    fun `external intents accept drive links`() {
        assertTrue(
            UrlPolicy.forExternalIntent("https://drive.google.com/file/d/abc/view") is Urls.Check.Valid,
        )
    }

    @Test
    fun `external intents reject arbitrary hosts`() {
        assertTrue(
            UrlPolicy.forExternalIntent("https://example.com/not-a-notebook") is Urls.Check.Invalid,
        )
    }

    @Test
    fun `shared text extracts the first trusted notebook link`() {
        val result = UrlPolicy.forSharedText("Notebook: https://colab.research.google.com/drive/abc")
        assertEquals("https://colab.research.google.com/drive/abc", (result as Urls.Check.Valid).url)
    }

    @Test
    fun `shared text without a link is rejected`() {
        assertTrue(UrlPolicy.forSharedText("just some text") is Urls.Check.Invalid)
    }

    @Test
    fun `shared text with an untrusted link is rejected`() {
        assertTrue(
            UrlPolicy.forSharedText("https://example.com/phish") is Urls.Check.Invalid,
        )
    }

    @Test
    fun `url bar accepts a bare host`() {
        assertTrue(UrlPolicy.forUrlBar("colab.research.google.com") is Urls.Check.Valid)
    }

    @Test
    fun `trusted host check is exact`() {
        assertTrue(UrlPolicy.isTrustedHost("colab.research.google.com"))
        assertTrue(!UrlPolicy.isTrustedHost("colab.research.google.com.evil.example"))
        assertTrue(!UrlPolicy.isTrustedHost(null))
    }

    @Test
    fun `popup requests allow empty and about blank for delayed oauth redirects`() {
        assertEquals("about:blank", (UrlPolicy.forPopupRequest("") as Urls.Check.Valid).url)
        assertEquals("about:blank", (UrlPolicy.forPopupRequest(null) as Urls.Check.Valid).url)
        assertEquals("about:blank", (UrlPolicy.forPopupRequest("about:blank") as Urls.Check.Valid).url)
    }

    @Test
    fun `popup requests allow https and reject non https`() {
        assertTrue(
            UrlPolicy.forPopupRequest("https://accounts.google.com/o/oauth2/v2/auth") is Urls.Check.Valid,
        )
        assertTrue(
            UrlPolicy.forPopupRequest("http://accounts.google.com/o/oauth2/v2/auth") is Urls.Check.Invalid,
        )
        assertTrue(
            UrlPolicy.forPopupRequest("javascript:alert(1)") is Urls.Check.Invalid,
        )
    }

    @Test
    fun persistedNotebookUrlExcludesAuthAndQuery() {
        org.junit.Assert.assertNull(UrlPolicy.restorableNotebookUrl("https://accounts.google.com/signin?code=secret"))
        org.junit.Assert.assertNull(UrlPolicy.restorableNotebookUrl("https://example.org/path"))
        org.junit.Assert.assertEquals("https://colab.research.google.com/drive/abc",
            UrlPolicy.restorableNotebookUrl("https://colab.research.google.com/drive/abc?state=secret#cell"))
    }

    @Test fun startupSurvivesBlankBeforeAndAfterExtensionReady() {
        val gate = StartupNavigation(UrlPolicy.COLAB_HOME)
        assertTrue(!gate.observe("about:blank"))
        assertEquals(UrlPolicy.COLAB_HOME, gate.takeInitial())
        assertTrue(!gate.observe("about:blank#initial"))
        assertTrue(!gate.hasPage)
        assertEquals(null, gate.takeInitial())
        assertTrue(gate.observe(UrlPolicy.COLAB_HOME))
        assertTrue(gate.hasPage)
        assertEquals(UrlPolicy.COLAB_HOME, (UrlPolicy.forUrlBar("about:blank") as Urls.Check.Valid).url)
    }

    @Test fun startupPreservesExplicitNavigationAndSavedNotebook() {
        val notebook = UrlPolicy.COLAB_HOME + "drive/abc"
        val gate = StartupNavigation(notebook)
        gate.observe("about:blank")
        assertEquals(notebook, gate.takeInitial())
        val explicit = StartupNavigation(notebook)
        explicit.cancel()
        assertEquals(null, explicit.takeInitial())
        val redirected = StartupNavigation(notebook)
        assertTrue(redirected.observe("https://accounts.google.com/"))
        assertEquals(null, redirected.takeInitial())
    }
}
