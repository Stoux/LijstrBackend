package nl.lijstr.importer.site2014

/** A Lijstr user as the 2014 matching sees them. */
data class Candidate(
    val id: Long,
    val username: String,
    val displayName: String,
)

/** Who each 2014 table belongs to, and who's left out and why (counts only reach the report). */
data class PeopleMatch(
    val people: Map<String, Long>,
    val skipped: Int,
    val unmatched: Int,
)

object Site2014People {
    /**
     * Table prefix → user: [explicit] first, else the user with that username, else the one user with
     * that first name (case ignored). Prefixes in [skip] stay out; no match or several also do.
     */
    fun match(
        prefixes: Collection<String>,
        users: List<Candidate>,
        explicit: Map<String, Long>,
        skip: Set<String>,
    ): PeopleMatch {
        val skipKeys = skip.map(::key).toSet()
        val explicitByKey = explicit.mapKeys { key(it.key) }
        val wanted = prefixes.filter { key(it) !in skipKeys }
        val people =
            wanted
                .mapNotNull { prefix ->
                    (explicitByKey[key(prefix)] ?: byName(key(prefix), users))?.let { prefix to it }
                }.toMap()
        return PeopleMatch(people, prefixes.size - wanted.size, wanted.size - people.size)
    }

    private fun byName(
        prefix: String,
        users: List<Candidate>,
    ): Long? =
        (
            users.singleOrNull { key(it.username) == prefix }
                ?: users.filter { key(it.displayName.trim().substringBefore(' ')) == prefix }.singleOrNull()
        )?.id

    private fun key(name: String) = name.trim().trimEnd('_').lowercase()
}
