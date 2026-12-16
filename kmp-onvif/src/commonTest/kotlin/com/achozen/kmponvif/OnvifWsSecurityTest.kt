package com.achozen.kmponvif

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OnvifWsSecurityTest {

    private fun ByteArray.toHex(): String =
        joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun sha1MatchesKnownVectors() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", sha1("abc".encodeToByteArray()).toHex())
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", sha1("".encodeToByteArray()).toHex())
        assertEquals(
            "2fd4e1c67a2d28fced849ee1bb76e7391b93eb12",
            sha1("The quick brown fox jumps over the lazy dog".encodeToByteArray()).toHex(),
        )
    }

    @Test
    fun passwordDigestIsDeterministicAndCorrect() {
        // Expected value computed independently with Python hashlib:
        // Base64(SHA1(nonce + created + password))
        val nonce = ByteArray(16) { it.toByte() } // 0x00..0x0f
        val created = "2026-06-23T01:30:00Z"
        val password = "admin123"

        assertEquals(
            "xqZaE8zQmrPf8Uo+gRl/nTQgXfg=",
            OnvifWsSecurity.passwordDigest(nonce, created, password),
        )
    }

    @Test
    fun headerContainsUsernameTokenElements() {
        val nonce = ByteArray(16) { it.toByte() }
        val header = OnvifWsSecurity.buildHeader(
            username = "admin",
            password = "admin123",
            nonce = nonce,
            created = "2026-06-23T01:30:00Z",
        )

        assertTrue(header.startsWith("<soap:Header>"))
        assertTrue(header.contains("<wsse:UsernameToken>"))
        assertTrue(header.contains("<wsse:Username>admin</wsse:Username>"))
        assertTrue(header.contains("#PasswordDigest\">xqZaE8zQmrPf8Uo+gRl/nTQgXfg=</wsse:Password>"))
        assertTrue(header.contains("<wsse:Nonce EncodingType=\""))
        assertTrue(header.contains(">AAECAwQFBgcICQoLDA0ODw==</wsse:Nonce>"))
        assertTrue(header.contains("<wsu:Created>2026-06-23T01:30:00Z</wsu:Created>"))
    }

    @Test
    fun usernameIsXmlEscaped() {
        val header = OnvifWsSecurity.buildHeader(
            username = "a<d&\"min",
            password = "p",
            nonce = ByteArray(16),
            created = "2026-06-23T01:30:00Z",
        )
        assertTrue(header.contains("<wsse:Username>a&lt;d&amp;&quot;min</wsse:Username>"))
    }

    @Test
    fun freshHeadersUseDifferentNonces() {
        val credentials = OnvifCredentials(username = "admin", password = "admin123")
        val first = OnvifWsSecurity.buildHeader(credentials)
        val second = OnvifWsSecurity.buildHeader(credentials)
        // Random nonce per call -> the two headers must differ.
        assertTrue(first != second)
    }

    @Test
    fun formatsAndParsesUtcTimestamps() {
        assertEquals("2026-12-16T13:08:37Z", OnvifWsSecurity.formatUtcTimestamp(1_797_426_517_000))
        assertEquals("1970-01-01T00:00:00Z", OnvifWsSecurity.formatUtcTimestamp(0))
        assertEquals(1_797_426_517, utcEpochSeconds(2026, 12, 16, 13, 8, 37))
        assertEquals(1_709_251_199, utcEpochSeconds(2024, 2, 29, 23, 59, 59))
    }
}
