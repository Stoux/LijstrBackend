package nl.lijstr.platform.security

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC-SHA256 signatures for short-lived tokens that need no table (guest links). Keyed by the app
 * key; without one a random key per boot, so tokens only survive until a restart.
 */
@Component
class Signer(
    @Value("\${LIJSTR_APP_KEY:}") appKey: String,
) {
    private val key: ByteArray =
        appKey
            .takeIf { it.isNotBlank() }
            ?.let { MessageDigest.getInstance("SHA-256").digest("signer:$it".toByteArray()) }
            ?: ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)

    /** `{payload}.{signature}`, URL-safe. */
    fun sign(payload: String): String = "$payload.${mac(payload)}"

    /** The payload when [token] carries a valid signature; null otherwise. */
    fun verify(token: String): String? {
        val dot = token.lastIndexOf('.')
        if (dot <= 0) return null
        val payload = token.substring(0, dot)
        val expected = mac(payload).toByteArray()
        return payload.takeIf { MessageDigest.isEqual(expected, token.substring(dot + 1).toByteArray()) }
    }

    private fun mac(payload: String): String {
        val mac = Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.toByteArray()))
    }

    private companion object {
        const val ALGORITHM = "HmacSHA256"
        const val KEY_BYTES = 32
    }
}
