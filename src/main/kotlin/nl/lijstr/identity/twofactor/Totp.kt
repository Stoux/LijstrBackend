package nl.lijstr.identity.twofactor

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Codes from an authenticator app (RFC 6238): HMAC-SHA1 over 30-second steps, 6 digits, one step of
 * drift either way. A code is only accepted for a step newer than the last one used.
 */
object Totp {
    const val STEP_SECONDS = 30L
    private const val DIGITS = 6
    private const val MODULO = 1_000_000
    private const val DRIFT = 1
    private const val SECRET_BYTES = 20
    private const val LONG_BYTES = 8
    private const val LOW_NIBBLE = 0x0f
    private const val LOW_BYTE = 0xff
    private const val NO_SIGN = 0x7f
    private const val ALGORITHM = "HmacSHA1"
    private val random = SecureRandom()

    fun newSecret(): String = Base32.encode(ByteArray(SECRET_BYTES).also(random::nextBytes))

    fun step(epochSeconds: Long): Long = Math.floorDiv(epochSeconds, STEP_SECONDS)

    /** The step [code] is for, within drift of [now] and newer than [lastStep]; null when it isn't. */
    fun match(
        secret: String,
        code: String,
        now: Long,
        lastStep: Long,
    ): Long? {
        val clean = code.filterNot { it.isWhitespace() }
        if (clean.length != DIGITS || !clean.all(Char::isDigit)) return null
        val key = Base32.decode(secret)
        return (now - DRIFT..now + DRIFT).firstOrNull { step ->
            step > lastStep && MessageDigest.isEqual(code(key, step).toByteArray(), clean.toByteArray())
        }
    }

    fun code(
        key: ByteArray,
        step: Long,
    ): String {
        val hash =
            Mac
                .getInstance(ALGORITHM)
                .apply { init(SecretKeySpec(key, ALGORITHM)) }
                .doFinal(ByteBuffer.allocate(LONG_BYTES).putLong(step).array())
        val offset = hash.last().toInt() and LOW_NIBBLE
        val binary =
            ((hash[offset].toInt() and NO_SIGN) shl Byte.SIZE_BITS * 3) or
                ((hash[offset + 1].toInt() and LOW_BYTE) shl Byte.SIZE_BITS * 2) or
                ((hash[offset + 2].toInt() and LOW_BYTE) shl Byte.SIZE_BITS) or
                (hash[offset + 3].toInt() and LOW_BYTE)
        return (binary % MODULO).toString().padStart(DIGITS, '0')
    }

    /** What the QR code holds: apps read the label, secret and issuer from it. */
    fun uri(
        issuer: String,
        account: String,
        secret: String,
    ): String {
        fun enc(text: String) = URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")
        return "otpauth://totp/${enc(issuer)}:${enc(account)}?secret=$secret&issuer=${enc(issuer)}" +
            "&algorithm=SHA1&digits=$DIGITS&period=$STEP_SECONDS"
    }
}

/** RFC 4648 base32 without padding, the way authenticator apps take a secret. */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val BITS = 5
    private const val MASK = 0x1f
    private const val BYTE_MASK = 0xff

    fun encode(bytes: ByteArray): String =
        buildString {
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl Byte.SIZE_BITS) or (b.toInt() and BYTE_MASK)
                bits += Byte.SIZE_BITS
                while (bits >= BITS) {
                    append(ALPHABET[(buffer shr (bits - BITS)) and MASK])
                    bits -= BITS
                }
            }
            if (bits > 0) append(ALPHABET[(buffer shl (BITS - bits)) and MASK])
        }

    fun decode(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in text.uppercase().filterNot { it == '=' || it.isWhitespace() }) {
            val value = ALPHABET.indexOf(c)
            require(value >= 0) { "not base32" }
            buffer = (buffer shl BITS) or value
            bits += BITS
            if (bits >= Byte.SIZE_BITS) {
                out.write((buffer shr (bits - Byte.SIZE_BITS)) and BYTE_MASK)
                bits -= Byte.SIZE_BITS
            }
        }
        return out.toByteArray()
    }
}
