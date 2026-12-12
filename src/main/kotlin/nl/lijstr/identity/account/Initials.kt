package nl.lijstr.identity.account

/**
 * Initials, unique among the people shown together (calculations.md §12): a unique first initial →
 * `R`; same initial but another first name → first two letters `Je` / `Jo`; same first name →
 * first initial + lowercase tussenvoegsel + surname `SvD`. Hyphenated first names take both
 * initials `WJ`. Max 3 characters; a stored override always wins.
 */
object Initials {
    private const val MAX_LENGTH = 3
    private val particles =
        setOf("van", "de", "der", "den", "het", "ter", "ten", "te", "in", "op", "'t", "von", "le", "la", "du")

    data class Person(
        val id: Long,
        val displayName: String,
        val override: String? = null,
    )

    fun assign(people: Collection<Person>): Map<Long, String> = people.associate { it.id to of(it, people) }

    fun of(
        person: Person,
        among: Collection<Person>,
    ): String {
        person.override?.takeIf { it.isNotBlank() }?.let { return it }
        val name = Name.parse(person.displayName)
        val others =
            among.filter { it.id != person.id && it.override.isNullOrBlank() }.map {
                Name.parse(
                    it.displayName,
                )
            }
        val clashes = others.filter { it.initial == name.initial }
        val initials =
            when {
                clashes.isEmpty() -> name.initial
                clashes.none { it.first.equals(name.first, ignoreCase = true) } -> name.firstTwo
                else -> name.withSurname
            }
        return initials.take(MAX_LENGTH)
    }

    private data class Name(
        val first: String,
        val particles: List<String>,
        val surname: String?,
    ) {
        val initial: String get() =
            first
                .split(
                    '-',
                ).filter { it.isNotEmpty() }
                .joinToString("") { it.first().uppercase() }
        val firstTwo: String get() = first.take(2).replaceFirstChar { it.uppercase() }

        /** `SvD`; when that's over the limit, the tussenvoegsel goes: `AvdB` → `AB`. */
        val withSurname: String
            get() {
                val last = surname?.first()?.uppercase() ?: return firstTwo
                val full = initial + particles.joinToString("") { it.first().lowercase() } + last
                return if (full.length <= MAX_LENGTH) full else initial + last
            }

        companion object {
            fun parse(displayName: String): Name {
                val words = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) return Name("?", emptyList(), null)
                val rest = words.drop(1)
                return Name(
                    first = words.first(),
                    particles = rest.dropLast(1).filter { it.lowercase() in Initials.particles },
                    surname = rest.lastOrNull(),
                )
            }
        }
    }
}
