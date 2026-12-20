package nl.lijstr.importer.site2014

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class Site2014PeopleTest {
    private val users =
        listOf(
            Candidate(1, "anna", "Anna Proef"),
            Candidate(2, "b.proef", "Bram Proef"),
            Candidate(3, "cees", "Cees Een"),
            Candidate(4, "c.twee", "Cees Twee"),
            Candidate(5, "dirk", "Dirk Proef"),
            Candidate(6, "e.een", "Eva Een"),
            Candidate(7, "e.twee", "Eva Twee"),
        )

    @Test
    fun `a table belongs to the one user with that username or first name`() {
        val match = Site2014People.match(listOf("Anna", "bram", "zoe"), users, emptyMap(), emptySet())
        assertEquals(mapOf("Anna" to 1L, "bram" to 2L), match.people)
        assertEquals(0 to 1, match.skipped to match.unmatched)
    }

    @Test
    fun `two users with that first name match nobody, unless the username says who`() {
        assertEquals(emptyMap(), Site2014People.match(listOf("eva"), users, emptyMap(), emptySet()).people)
        assertEquals(mapOf("cees" to 3L), Site2014People.match(listOf("cees"), users, emptyMap(), emptySet()).people)
    }

    @Test
    fun `explicit ids win and skipped people stay out`() {
        val match = Site2014People.match(listOf("anna", "dirk", "zoe"), users, mapOf("ZOE" to 4L), setOf("Dirk"))
        assertEquals(mapOf("anna" to 1L, "zoe" to 4L), match.people)
        assertEquals(1 to 0, match.skipped to match.unmatched)
    }
}
