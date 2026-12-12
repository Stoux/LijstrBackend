package nl.lijstr.identity.account

import nl.lijstr.identity.account.Initials.Person
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class InitialsTest {
    private fun assign(vararg names: String) =
        Initials.assign(names.mapIndexed { i, name -> Person(i.toLong(), name) }).values.toList()

    @Test
    fun `a unique first initial is enough`() {
        assertEquals(listOf("R", "K"), assign("Robin", "Kim"))
    }

    @Test
    fun `same initial, other first name takes two letters`() {
        assertEquals(listOf("Je", "Jo"), assign("Jeroen", "Joris"))
    }

    @Test
    fun `same first name adds tussenvoegsel and surname`() {
        assertEquals(listOf("SvD", "SD"), assign("Sanne van Dijk", "Sanne Dekker"))
    }

    @Test
    fun `hyphenated first names take both initials`() {
        assertEquals(listOf("WJ", "K"), assign("Willem-Jan", "Kim"))
    }

    @Test
    fun `a stored override wins`() {
        val people = listOf(Person(1, "Robin", override = "RJ"), Person(2, "Rianne"))

        assertEquals(mapOf(1L to "RJ", 2L to "R"), Initials.assign(people))
    }

    @Test
    fun `a long tussenvoegsel is dropped to stay within three characters`() {
        assertEquals(listOf("AB", "AvD"), assign("Anna van der Berg", "Anna van Dam"))
    }

    @Test
    fun `same first name without a surname falls back to two letters`() {
        assertEquals(listOf("Sa", "Sa"), assign("Sanne", "Sanne"))
    }
}
