package ai.blizi.core.common.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretRedactorTest {

    @Test
    fun `replaces exact known secrets`() {
        val secret = "sk-fish-abc123XYZ"
        val out = SecretRedactor.redact("calling with key $secret now", listOf(secret))
        assertFalse(out.contains(secret))
        assertTrue(out.contains(SecretRedactor.PLACEHOLDER))
        assertEquals("calling with key [REDACTED] now", out)
    }

    @Test
    fun `ignores blank and very short known secrets`() {
        val out = SecretRedactor.redact("a b ab abc", listOf("", "  ", "abc"))
        assertEquals("a b ab abc", out)
    }

    @Test
    fun `redacts nvidia key shapes`() {
        val out = SecretRedactor.redact("auth failed for nvapi-AbCdEf123456_7890-x")
        assertEquals("auth failed for [REDACTED]", out)
    }

    @Test
    fun `redacts fish key shapes`() {
        val out = SecretRedactor.redact("token sk-fish-1234abcd5678efgh rejected")
        assertEquals("token [REDACTED] rejected", out)
    }

    @Test
    fun `redacts bearer tokens but keeps the scheme`() {
        val out = SecretRedactor.redact("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig")
        assertEquals("Authorization: Bearer [REDACTED]", out)
    }

    @Test
    fun `redacts json secret fields`() {
        val out = SecretRedactor.redact(
            """{"api_key":"supersecretvalue","authorization":"Bearer abcdefgh","password":"hunter22222","voice":"v1"}"""
        )
        assertFalse(out.contains("supersecretvalue"))
        assertFalse(out.contains("abcdefgh"))
        assertFalse(out.contains("hunter22222"))
        assertTrue(out.contains(""""voice":"v1""""))
        assertTrue(out.contains(""""api_key":"[REDACTED]""""))
    }

    @Test
    fun `redacts query parameters`() {
        val out = SecretRedactor.redact("GET https://example.test/v1/tts?api_key=abcdef123456&voice=abc")
        assertEquals("GET https://example.test/v1/tts?api_key=[REDACTED]&voice=abc", out)
    }

    @Test
    fun `redacts assignment style secrets`() {
        val out = SecretRedactor.redact("NVIDIA_API_KEY=my-secret-value FISH_API_KEY: anotherSecret")
        assertFalse(out.contains("my-secret-value"))
        assertFalse(out.contains("anotherSecret"))
        assertTrue(out.contains("NVIDIA_API_KEY=[REDACTED]"))
        assertTrue(out.contains("FISH_API_KEY: [REDACTED]"))
    }

    @Test
    fun `redaction is idempotent`() {
        val once = SecretRedactor.redact("Authorization: Bearer abcdef123456 and nvapi-1234567890")
        val twice = SecretRedactor.redact(once)
        assertEquals(once, twice)
        assertEquals("Authorization: Bearer [REDACTED] and [REDACTED]", once)
    }

    @Test
    fun `leaves ordinary log lines untouched`() {
        val line = "NVIDIA connection test failed: Key rejected (HTTP 403)."
        assertEquals(line, SecretRedactor.redact(line))
    }

    @Test
    fun `empty input returns empty`() {
        assertEquals("", SecretRedactor.redact(""))
    }
}
