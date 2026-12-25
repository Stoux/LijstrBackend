package nl.lijstr.platform.security

import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Secrets at rest (media server keys, authenticator secrets): AES-256-GCM with a key derived from
 * `LIJSTR_APP_KEY`, a fresh 12-byte IV per value (stored in front of the ciphertext). A [purpose]
 * is bound in as associated data, so a value sealed for one use can't be opened as another. Without
 * an app key the app still runs, but nothing can be sealed or opened.
 */
@Component
class SecretBox(
    @Value("\${LIJSTR_APP_KEY:}") appKey: String,
) {
    private val key =
        appKey.takeIf { it.isNotBlank() }?.let {
            SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()), "AES")
        }
    private val random = SecureRandom()

    val enabled: Boolean get() = key != null

    fun encrypt(
        plain: String,
        purpose: String? = null,
    ): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, iv, purpose).doFinal(plain.toByteArray())
        return ByteBuffer
            .allocate(iv.size + sealed.size)
            .put(iv)
            .put(sealed)
            .array()
    }

    fun decrypt(
        box: ByteArray,
        purpose: String? = null,
    ): String {
        val iv = box.copyOfRange(0, IV_BYTES)
        return String(cipher(Cipher.DECRYPT_MODE, iv, purpose).doFinal(box, IV_BYTES, box.size - IV_BYTES))
    }

    private fun cipher(
        mode: Int,
        iv: ByteArray,
        purpose: String?,
    ): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                mode,
                key ?: throw ApiException(ErrorCode.SERVICE_UNAVAILABLE, "LIJSTR_APP_KEY is not set"),
                GCMParameterSpec(TAG_BITS, iv),
            )
            purpose?.let { updateAAD(it.toByteArray()) }
        }

    private companion object {
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
