package nl.lijstr.movienight.calculation

import kotlin.random.Random

/** Short codes people can read out loud: a Dutch snack word and two digits ("KAAS-42"). */
object Codes {
    val WORDS =
        listOf(
            "KAAS",
            "CHIPS",
            "NOOTJE",
            "POPCORN",
            "DROP",
            "BITTERBAL",
            "FRIET",
            "STROOP",
            "KOEK",
            "BONBON",
            "WAFEL",
            "TOMPOUCE",
            "SPRITS",
            "PINDA",
            "OLIEBOL",
            "KROKET",
            "NACHO",
            "SNOEP",
            "LOLLY",
            "MUNT",
        )
    private const val DIGITS = 100

    fun random(random: Random = Random.Default): String =
        "${WORDS.random(random)}-${random.nextInt(DIGITS).toString().padStart(2, '0')}"

    /** Lenient on input: any case, spaces or no dash ("kaas 42"). */
    fun normalize(code: String): String {
        val compact = code.uppercase().filter { it.isLetterOrDigit() }
        val digits = compact.takeLastWhile { it.isDigit() }
        val word = compact.dropLast(digits.length)
        return if (digits.isEmpty()) word else "$word-$digits"
    }
}
