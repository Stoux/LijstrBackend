package nl.lijstr.integrations.secret

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Server API keys at rest: AES-256-GCM with a key derived from `LIJSTR_APP_KEY`, a fresh 12-byte IV
 * per value (stored in front of the ciphertext). Without an app key the app still runs, but no
 * connection can be saved or used.
 */
@Component
class SecretBox(
    @Value("\${LIJSTR_APP_KEY:}") appKey: String,
) {
    private val key = appKey.takeIf { it.isNotBlank() }?.let { SecretKeySpec(sha256(it.toByteArray()), "AES") }
    private val random = SecureRandom()

    val enabled: Boolean get() = key != null

    fun encrypt(plain: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, iv)
        val sealed = cipher.doFinal(plain.toByteArray())
        return ByteBuffer
            .allocate(iv.size + sealed.size)
            .put(iv)
            .put(sealed)
            .array()
    }

    fun decrypt(box: ByteArray): String {
        val iv = box.copyOfRange(0, IV_BYTES)
        return String(cipher(Cipher.DECRYPT_MODE, iv).doFinal(box, IV_BYTES, box.size - IV_BYTES))
    }

    private fun cipher(
        mode: Int,
        iv: ByteArray,
    ): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                mode,
                key ?: throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "LIJSTR_APP_KEY is not set"),
                GCMParameterSpec(TAG_BITS, iv),
            )
        }

    private companion object {
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/** Webhook tokens: 32 random bytes, URL-safe; only the SHA-256 is stored. */
object WebhookTokens {
    private const val TOKEN_BYTES = 32
    private val random = SecureRandom()

    fun generate(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    fun hash(token: String): ByteArray = sha256(token.toByteArray())
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
