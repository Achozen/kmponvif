package com.achozen.kmponvif

import io.ktor.util.date.GMTDate
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random

/**
 * Builds a WS-Security UsernameToken SOAP header (OASIS Web Services Security
 * UsernameToken Profile 1.0). The password is transmitted as
 * `Base64(SHA1(nonce + created + password))`, which is the ONVIF-standard authentication
 * mechanism and is computed entirely in pure Kotlin so it works on every Ktor engine —
 * including Darwin/iOS, which does not support HTTP digest auth.
 */
internal object OnvifWsSecurity {
    private const val WSSE_NS =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
    private const val WSU_NS =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
    private const val PASSWORD_DIGEST_TYPE =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest"
    private const val BASE64_ENCODING_TYPE =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary"

    /** Builds a fresh header (new nonce + current timestamp) for a single request. */
    fun buildHeader(credentials: OnvifCredentials): String {
        val nonce = Random.nextBytes(16)
        val created = currentUtcTimestamp()
        return buildHeader(
            username = credentials.username,
            password = credentials.password,
            nonce = nonce,
            created = created,
        )
    }

    /** Deterministic variant — explicit nonce/created so it can be unit-tested. */
    @OptIn(ExperimentalEncodingApi::class)
    fun buildHeader(
        username: String,
        password: String,
        nonce: ByteArray,
        created: String,
    ): String {
        val passwordDigest = passwordDigest(nonce, created, password)
        val nonceB64 = Base64.encode(nonce)
        return "<soap:Header>" +
            "<wsse:Security soap:mustUnderstand=\"1\" " +
            "xmlns:wsse=\"$WSSE_NS\" xmlns:wsu=\"$WSU_NS\">" +
            "<wsse:UsernameToken>" +
            "<wsse:Username>${xmlEscape(username)}</wsse:Username>" +
            "<wsse:Password Type=\"$PASSWORD_DIGEST_TYPE\">$passwordDigest</wsse:Password>" +
            "<wsse:Nonce EncodingType=\"$BASE64_ENCODING_TYPE\">$nonceB64</wsse:Nonce>" +
            "<wsu:Created>$created</wsu:Created>" +
            "</wsse:UsernameToken>" +
            "</wsse:Security>" +
            "</soap:Header>"
    }

    /** PasswordDigest = Base64(SHA1(nonce + created(UTF-8) + password(UTF-8))). */
    @OptIn(ExperimentalEncodingApi::class)
    fun passwordDigest(nonce: ByteArray, created: String, password: String): String {
        val message = nonce + created.encodeToByteArray() + password.encodeToByteArray()
        return Base64.encode(sha1(message))
    }

    private fun currentUtcTimestamp(): String {
        val now = GMTDate()
        // GMTDate is always UTC. Format as ISO-8601 "YYYY-MM-DDThh:mm:ssZ".
        val month = now.month.ordinal + 1
        return buildString {
            append(now.year.toString().padStart(4, '0'))
            append('-')
            append(month.pad2())
            append('-')
            append(now.dayOfMonth.pad2())
            append('T')
            append(now.hours.pad2())
            append(':')
            append(now.minutes.pad2())
            append(':')
            append(now.seconds.pad2())
            append('Z')
        }
    }

    private fun Int.pad2(): String = toString().padStart(2, '0')

    private fun xmlEscape(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
}

/**
 * Minimal, dependency-free SHA-1 (RFC 3174). Used only for the WS-Security password digest;
 * not intended as a general-purpose crypto primitive.
 */
internal fun sha1(message: ByteArray): ByteArray {
    var h0 = 0x67452301
    var h1 = 0xEFCDAB89.toInt()
    var h2 = 0x98BADCFE.toInt()
    var h3 = 0x10325476
    var h4 = 0xC3D2E1F0.toInt()

    val originalBitLen = message.size.toLong() * 8

    // Pad: append 0x80, then zeros, then 64-bit big-endian length, to a multiple of 64 bytes.
    val paddedLen = ((message.size + 8) / 64 + 1) * 64
    val padded = ByteArray(paddedLen)
    message.copyInto(padded)
    padded[message.size] = 0x80.toByte()
    for (i in 0 until 8) {
        padded[paddedLen - 1 - i] = (originalBitLen ushr (8 * i)).toByte()
    }

    val w = IntArray(80)
    var offset = 0
    while (offset < paddedLen) {
        for (i in 0 until 16) {
            val j = offset + i * 4
            w[i] = ((padded[j].toInt() and 0xFF) shl 24) or
                ((padded[j + 1].toInt() and 0xFF) shl 16) or
                ((padded[j + 2].toInt() and 0xFF) shl 8) or
                (padded[j + 3].toInt() and 0xFF)
        }
        for (i in 16 until 80) {
            w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
        }

        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4

        for (i in 0 until 80) {
            val (f, k) = when {
                i < 20 -> ((b and c) or (b.inv() and d)) to 0x5A827999
                i < 40 -> (b xor c xor d) to 0x6ED9EBA1
                i < 60 -> ((b and c) or (b and d) or (c and d)) to 0x8F1BBCDC.toInt()
                else -> (b xor c xor d) to 0xCA62C1D6.toInt()
            }
            val temp = a.rotateLeft(5) + f + e + k + w[i]
            e = d
            d = c
            c = b.rotateLeft(30)
            b = a
            a = temp
        }

        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
        offset += 64
    }

    val digest = ByteArray(20)
    intArrayOf(h0, h1, h2, h3, h4).forEachIndexed { idx, h ->
        digest[idx * 4] = (h ushr 24).toByte()
        digest[idx * 4 + 1] = (h ushr 16).toByte()
        digest[idx * 4 + 2] = (h ushr 8).toByte()
        digest[idx * 4 + 3] = h.toByte()
    }
    return digest
}
