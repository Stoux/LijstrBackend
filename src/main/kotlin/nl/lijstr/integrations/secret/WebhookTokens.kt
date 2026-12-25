package nl.lijstr.integrations.secret

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Webhook tokens: 32 random bytes, URL-safe; only the SHA-256 is stored. */
object WebhookTokens {
    private const val TOKEN_BYTES = 32
    private val random = SecureRandom()

    fun generate(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    fun hash(token: String): ByteArray = sha256(token.toByteArray())
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
