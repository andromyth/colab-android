package com.colabworkspace.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlsTest {

    private fun valid(raw: String): Urls.Check.Valid {
        val result = Urls.checkHttps(raw)
        assertTrue("Expected valid URL for $raw, got $result", result is Urls.Check.Valid)
        return result as Urls.Check.Valid
    }

    private fun invalid(raw: String): Urls.Check.Invalid {
        val result = Urls.checkHttps(raw)
        assertTrue("Expected invalid URL for $raw, got $result", result is Urls.Check.Invalid)
        return result as Urls.Check.Invalid
    }

    @Test
    fun `bare host is upgraded to https`() {
        val result = Urls.normalizeUserInput("colab.research.google.com/drive/abc")
        assertTrue(result is Urls.Check.Valid)
        result as Urls.Check.Valid
        assertEquals("https://colab.research.google.com/drive/abc", result.url)
        assertEquals("colab.research.google.com", result.host)
    }

    @Test
    fun `scheme relative input is upgraded to https`() {
        val result = Urls.normalizeUserInput("//drive.google.com/drive/my-drive")
        assertTrue(result is Urls.Check.Valid)
        assertEquals("https://drive.google.com/drive/my-drive", (result as Urls.Check.Valid).url)
    }

    @Test
    fun `whitespace in input is rejected`() {
        assertTrue(Urls.normalizeUserInput("https://example.com/a b") is Urls.Check.Invalid)
    }

    @Test
    fun `blank input is rejected`() {
        assertTrue(Urls.normalizeUserInput("   ") is Urls.Check.Invalid)
    }

    @Test
    fun `http is rejected`() {
        val result = invalid("http://colab.research.google.com")
        assertTrue(result.reason.contains("HTTPS"))
    }

    @Test
    fun `javascript scheme is rejected`() {
        invalid("javascript:alert(1)")
    }

    @Test
    fun `file scheme is rejected`() {
        invalid("file:///sdcard/notebook.ipynb")
    }

    @Test
    fun `credentials in the url are rejected`() {
        val result = invalid("https://user:secret@example.com/")
        assertTrue(result.reason.contains("credentials"))
    }

    @Test
    fun `non standard port is rejected`() {
        invalid("https://example.com:8443/")
    }

    @Test
    fun `standard https port is accepted`() {
        valid("https://example.com:443/")
    }

    @Test
    fun `about blank is accepted`() {
        assertEquals("about:blank", valid("about:blank").url)
    }

    @Test
    fun `missing host is rejected`() {
        invalid("https://")
    }

    @Test
    fun `malformed url is rejected`() {
        invalid("https://example.com/%zz")
    }

    @Test
    fun `origin drops path query and default port`() {
        assertEquals(
            "https://colab.research.google.com",
            Urls.originOf("https://Colab.Research.Google.com:443/drive/abc?x=1#frag"),
        )
    }

    @Test
    fun `origin keeps a non default port`() {
        assertEquals(
            "https://example.com:8443",
            Urls.originOf("https://example.com:8443/path"),
        )
    }

    @Test
    fun `origin ignores non http schemes`() {
        assertNull(Urls.originOf("ftp://example.com/file"))
    }

    @Test
    fun `extracts an https link from shared text and trims punctuation`() {
        assertEquals(
            "https://colab.research.google.com/drive/abc",
            Urls.extractHttpsUrl("Open https://colab.research.google.com/drive/abc."),
        )
    }

    @Test
    fun `returns null when shared text has no https link`() {
        assertNull(Urls.extractHttpsUrl("no link here"))
    }

    @Test
    fun `download name comes from content disposition`() {
        assertEquals(
            "report.ipynb",
            Urls.downloadFileName("attachment; filename=\"report.ipynb\"", "https://host/other.bin"),
        )
    }

    @Test
    fun `download name decodes rfc 5987 encoding`() {
        assertEquals(
            "café.csv",
            Urls.downloadFileName("attachment; filename*=UTF-8''caf%C3%A9.csv", "https://host/x"),
        )
    }

    @Test
    fun `download name falls back to the url path`() {
        assertEquals(
            "data.csv",
            Urls.downloadFileName(null, "https://host/files/data.csv?token=abc"),
        )
    }

    @Test
    fun `download name strips directory traversal`() {
        assertEquals(
            "passwd",
            Urls.downloadFileName(
                "attachment; filename=\"../../etc/passwd\"",
                "https://host/ignored",
            ),
        )
    }

    @Test
    fun `download name replaces unsafe characters`() {
        assertEquals(
            "a_b_c_.txt",
            Urls.downloadFileName("attachment; filename=\"a:b*c?.txt\"", "https://host/x"),
        )
    }

    @Test
    fun `download name falls back when the url has no file component`() {
        assertEquals(
            "download.bin",
            Urls.downloadFileName(null, "https://host/"),
        )
    }
}
