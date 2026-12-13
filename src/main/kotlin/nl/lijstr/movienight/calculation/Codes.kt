package nl.lijstr.movienight.calculation

import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Codes people can read out loud: three Dutch snack words and three digits ("KAAS-DROP-WAFEL-427"),
 * 64³ × 1000 ≈ 2.6 × 10⁸ codes (28 bits). Guessing is further held back by the per-IP limits on
 * lookups and guest joins.
 */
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
            "FRIKANDEL",
            "KIBBELING",
            "POFFERTJE",
            "SPECULAAS",
            "HAGELSLAG",
            "MUISJES",
            "BOSSCHEBOL",
            "BOTERKOEK",
            "APPELFLAP",
            "ZOUTJE",
            "KANEEL",
            "NOUGAT",
            "MARSEPEIN",
            "KRENTENBOL",
            "TOFFEE",
            "ZUURTJE",
            "SATE",
            "LOEMPIA",
            "BAMIBAL",
            "NASIBAL",
            "DUBBELZOUT",
            "SALMIAK",
            "ZOETHOUT",
            "WINEGUM",
            "SPEKKIE",
            "KAUWGOM",
            "SUIKERSPIN",
            "SORBET",
            "TAART",
            "SOEZEN",
            "BROWNIE",
            "MUFFIN",
            "DONUT",
            "CRACKER",
            "TOSTI",
            "PIZZA",
            "BURRITO",
            "TACO",
            "SUSHI",
            "HUMMUS",
            "OLIJF",
            "DADEL",
            "VIJG",
            "ROZIJN",
        )
    private const val PARTS = 3
    private const val DIGITS = 1000
    private const val DIGIT_COUNT = 3
    private val secure = SecureRandom().asKotlinRandom()

    fun random(random: Random = secure): String {
        val words = List(PARTS) { WORDS.random(random) }
        return (words + random.nextInt(DIGITS).toString().padStart(DIGIT_COUNT, '0')).joinToString("-")
    }

    /**
     * Lenient on input: any case, spaces, dashes or none at all ("kaas drop wafel 427",
     * "KaasDropWafel427"); run-together words are split by the word list.
     */
    fun normalize(code: String): String =
        Regex("[A-Z]+|[0-9]+")
            .findAll(code.uppercase())
            .map { it.value }
            .flatMap { if (it.first().isLetter()) split(it) else listOf(it) }
            .joinToString("-")

    /** [letters] as known words if it reads as some run of them, else as is. */
    private fun split(letters: String): List<String> {
        val ways = arrayOfNulls<List<String>>(letters.length + 1)
        ways[0] = emptyList()
        for (end in 1..letters.length) {
            ways[end] =
                WORDS.firstNotNullOfOrNull { word ->
                    val start = end - word.length
                    if (start >= 0 && letters.startsWith(word, start)) ways[start]?.plus(word) else null
                }
        }
        return ways[letters.length] ?: listOf(letters)
    }
}
