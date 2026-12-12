package nl.lijstr.integrations.connection

import nl.lijstr.integrations.server.ServerUser
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountMatcherTest {
    private val people =
        listOf(
            Candidate(1, "kasper", "Kasper Testman", "kasper@example.test"),
            Candidate(2, "rémi", "Rémi Proef", null),
            Candidate(3, "noor_k", "Noor Kok", "n.kok@example.test"),
            Candidate(4, "noor2", "Noor Fictief", null),
        )

    @Test
    fun `matches on e-mail first, ignoring case`() {
        assertEquals(3L, AccountMatcher.suggest(ServerUser("a", "whoever", " N.Kok@Example.test"), people))
    }

    @Test
    fun `matches on username, display name or first name, ignoring accents and punctuation`() {
        assertEquals(1L, AccountMatcher.suggest(ServerUser("a", "Kasper"), people))
        assertEquals(1L, AccountMatcher.suggest(ServerUser("a", "kasper.testman"), people))
        assertEquals(2L, AccountMatcher.suggest(ServerUser("a", "Remi"), people))
        assertEquals(3L, AccountMatcher.suggest(ServerUser("a", "Noor-K"), people))
        assertEquals(3L, AccountMatcher.suggest(ServerUser("a", "n.kok"), people))
    }

    @Test
    fun `ambiguous or unknown names suggest nobody`() {
        assertNull(AccountMatcher.suggest(ServerUser("a", "Noor"), people))
        assertNull(AccountMatcher.suggest(ServerUser("a", "Kees"), people))
        assertNull(AccountMatcher.suggest(ServerUser("a", "..."), people))
        assertNull(AccountMatcher.suggest(ServerUser("a", "x", "nobody@example.test"), people.take(1)))
    }
}
