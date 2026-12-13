package ir.hfathi.sdk.security

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class RedactionTest {
    @Test fun `credential validation rejects empty oversized Unicode and header injection`() {
        for (value in listOf("", " ", "a".repeat(8193), "Synthetic\r\nInjected: secret", "سلام", "\u0000")) {
            assertThrows(IllegalArgumentException::class.java) { AccessToken(value, 1) }
        }
        for (expiry in listOf(0L, -1L)) assertThrows(IllegalArgumentException::class.java) { AccessToken("Synthetic", expiry) }
        val token = AccessToken("Synthetic.AZaz09-._~+/=", Long.MAX_VALUE)
        assertEquals("Bearer Synthetic.AZaz09-._~+/=", token.authorizationHeader())
        assertEquals(Long.MAX_VALUE, token.expiresAtEpochMs)
        assertFalse(token.toString().contains("Synthetic"))
        assertTrue(token.toString().contains(Redaction.REDACTED))
        AccessToken("a".repeat(8192), 1)
    }

    @Test fun `auth headers transcript and nested errors have safe diagnostic projections`() {
        val synthetic = "Synthetic.sensitive.payload"
        val oldLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            for (name in listOf("Authorization", "PROXY-AUTHORIZATION", "Cookie", "Set-Cookie",
                "X-API-KEY", "API-Key", "X-Auth-Token", "X-Access-Token")) {
                assertEquals(Redaction.REDACTED, Redaction.header(name, synthetic))
            }
        } finally { Locale.setDefault(oldLocale) }
        assertEquals("audio/pcm", Redaction.header("Content-Type", "audio/pcm"))
        assertEquals(Redaction.REDACTED, Redaction.transcript(synthetic))
        assertEquals(Redaction.REDACTED, Redaction.transcript(""))
        assertEquals("SDK operation failed", Redaction.error(IllegalStateException(synthetic)))
        assertEquals("Authentication failed", Redaction.error(TokenException(IllegalStateException(synthetic))))
    }
}
