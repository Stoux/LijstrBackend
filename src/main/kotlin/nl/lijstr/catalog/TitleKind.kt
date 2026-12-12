package nl.lijstr.catalog

enum class TitleKind(
    val db: String,
) {
    MOVIE("movie"),
    SHOW("show"),
    ;

    companion object {
        fun of(db: String): TitleKind = entries.first { it.db == db }
    }
}
