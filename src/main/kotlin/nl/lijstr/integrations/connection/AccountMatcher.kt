package nl.lijstr.integrations.connection

import nl.lijstr.integrations.server.ServerUser
import java.text.Normalizer

/** A Lijstr user a server account could belong to. */
data class Candidate(
    val id: Long,
    val username: String,
    val displayName: String,
    val email: String?,
)

/**
 * Suggests the Lijstr user behind a server account: same e-mail, or the same name (username, full
 * display name or its first word), ignoring case, accents and punctuation. Only an unambiguous
 * match is suggested; the owner confirms either way.
 */
object AccountMatcher {
    private val NON_ALNUM = Regex("[^a-z0-9]")

    fun suggest(
        account: ServerUser,
        candidates: List<Candidate>,
    ): Long? {
        val email = account.email?.trim()
        val byEmail = email?.let { e -> candidates.singleOrNull { it.email.equals(e, ignoreCase = true) } }
        val name = norm(account.name)
        val byName = name.takeIf { it.isNotEmpty() }?.let { n -> candidates.singleOrNull { n in names(it) } }
        return (byEmail ?: byName)?.id
    }

    private fun names(c: Candidate): Set<String> =
        setOf(
            norm(c.username),
            norm(c.displayName),
            norm(c.displayName.trim().substringBefore(' ')),
            norm(c.email?.substringBefore('@').orEmpty()),
        ) - ""

    fun norm(text: String): String =
        Normalizer
            .normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(NON_ALNUM, "")
}
