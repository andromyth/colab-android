package com.colabworkspace.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactorTest {

    @Test
    fun `full urls are reduced to origins`() {
        assertEquals(
            "GET https://colab.research.google.com",
            Redactor.redact("GET https://colab.research.google.com/drive/secret-id?token=abc"),
        )
    }

    @Test
    fun `email addresses are replaced`() {
        assertEquals(
            "user [email] signed in",
            Redactor.redact("user someone@example.com signed in"),
        )
    }

    @Test
    fun `cookie pairs are redacted`() {
        val output = Redactor.redact("Cookie: SID=abc123; theme=dark")
        assertFalse(output.contains("abc123"))
        assertTrue(output.contains("Cookie=[redacted]"))
    }

    @Test
    fun `oauth tokens are redacted`() {
        val output = Redactor.redact("access_token=ya29.super-secret&scope=drive")
        assertFalse(output.contains("ya29.super-secret"))
        assertTrue(output.contains("access_token=[redacted]"))
    }

    @Test
    fun `authorization headers are redacted`() {
        val output = Redactor.redact("Authorization: Bearer abc.def.ghi")
        assertFalse(output.contains("abc.def.ghi"))
        assertTrue(output.contains("[redacted]"))
    }

    @Test
    fun `google session cookies are redacted`() {
        val output = Redactor.redact("__Secure-3PSID=very-secret-value")
        assertFalse(output.contains("very-secret-value"))
        assertTrue(output.contains("[redacted]"))
    }

    @Test
    fun `newlines are collapsed`() {
        assertEquals("first second", Redactor.redact("first\nsecond"))
    }

    @Test
    fun `output is bounded`() {
        val output = Redactor.redact("a".repeat(2_000))
        assertEquals(500, output.length)
    }

    @Test
    fun `ordinary detail survives`() {
        assertEquals(
            "page_stop success=true origin=https://colab.research.google.com",
            Redactor.redact("page_stop success=true origin=https://colab.research.google.com"),
        )
    }
}
