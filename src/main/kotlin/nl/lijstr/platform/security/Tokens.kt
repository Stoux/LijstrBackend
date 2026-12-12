package nl.lijstr.platform.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Random URL-safe tokens for links in mails, and their hashes for storage. */
object Tokens {
    private const val BYTES = 32
    private val random = SecureRandom()

    fun random(): String =
        ByteArray(BYTES).also(random::nextBytes).let {
            Base64.getUrlEncoder().withoutPadding().encodeToString(it)
        }

    fun sha256(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
}
