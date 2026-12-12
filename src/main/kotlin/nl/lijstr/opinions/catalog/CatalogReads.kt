package nl.lijstr.opinions.catalog

import nl.lijstr.platform.jooq.Tables.CREDIT
import nl.lijstr.platform.jooq.Tables.GENRE
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_GENRE
import nl.lijstr.platform.jooq.Tables.TITLE_PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component

data class FilmMeta(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val runtime: Int?,
    val imdb: Double?,
    val imdbVotes: Int?,
    val mc: Int?,
    val genres: List<Int>,
    val providers: List<Int>,
    val people: List<Long>,
)

data class ProviderInfo(
    val name: String,
    val logo: String?,
)

/**
 * Read-only catalog lookups for lists and pages. Stand-in until the catalog module offers them
 * (asked of Data); every catalog table read lives in this package so the switch stays small.
 */
@Component
class CatalogReads(
    private val db: DSLContext,
) {
    fun films(
        ids: Collection<Long>,
        lang: String,
    ): List<FilmMeta> {
        if (ids.isEmpty()) return emptyList()
        val texts =
            db
                .selectFrom(TITLE_TEXT)
                .where(TITLE_TEXT.TITLE_ID.`in`(ids))
                .fetchGroups(TITLE_TEXT.TITLE_ID)
                .mapValues { (_, rows) -> rows.associate { it.lang to it.title } }
        val genres =
            db
                .selectFrom(
                    TITLE_GENRE,
                ).where(TITLE_GENRE.TITLE_ID.`in`(ids))
                .fetchGroups(TITLE_GENRE.TITLE_ID, TITLE_GENRE.GENRE_ID)
        val providers =
            db
                .selectFrom(TITLE_PROVIDER)
                .where(TITLE_PROVIDER.TITLE_ID.`in`(ids), TITLE_PROVIDER.OFFER.eq("flatrate"))
                .fetchGroups(TITLE_PROVIDER.TITLE_ID, TITLE_PROVIDER.PROVIDER_ID)
        val people = listPeople(ids)
        return db.selectFrom(TITLE).where(TITLE.ID.`in`(ids)).fetch().map {
            val shown = Display.of(it.originalTitle, texts[it.id].orEmpty(), lang)
            FilmMeta(
                id = it.id,
                title = shown.first,
                subtitle = shown.second,
                year = it.year?.toInt(),
                poster = it.posterPath,
                runtime = it.runtimeMin,
                imdb = it.imdbRating?.toDouble(),
                imdbVotes = it.imdbVotes,
                mc = it.metacritic?.toInt(),
                genres = genres[it.id].orEmpty(),
                providers = providers[it.id].orEmpty(),
                people = people[it.id].orEmpty(),
            )
        }
    }

    /** IMDb ratings of the titles that have one. */
    fun imdb(ids: Collection<Long>): Map<Long, Double> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(TITLE.ID, TITLE.IMDB_RATING)
                .from(TITLE)
                .where(TITLE.ID.eq(DSL.any(*ids.toTypedArray())), TITLE.IMDB_RATING.isNotNull)
                .fetchMap({ it.value1() }, { it.value2().toDouble() })
        }

    fun genreNames(
        ids: Collection<Int>,
        lang: String,
    ): Map<Int, String> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db.selectFrom(GENRE).where(GENRE.ID.`in`(ids)).fetch().associate {
                it.id to if (lang == "nl") it.nameNl else it.nameEn
            }
        }

    fun providers(ids: Collection<Int>): Map<Int, ProviderInfo> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db.selectFrom(PROVIDER).where(PROVIDER.ID.`in`(ids)).fetch().associate {
                it.id to
                    ProviderInfo(it.name, it.logoPath)
            }
        }

    fun personNames(ids: Collection<Long>): Map<Long, String> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(PERSON.ID, PERSON.NAME)
                .from(PERSON)
                .where(PERSON.ID.`in`(ids))
                .fetchMap(PERSON.ID, PERSON.NAME)
        }

    /** Directors and the top cast, for the person filter. */
    private fun listPeople(ids: Collection<Long>): Map<Long, List<Long>> =
        db
            .select(CREDIT.TITLE_ID, CREDIT.PERSON_ID)
            .from(CREDIT)
            .where(
                CREDIT.TITLE_ID.`in`(ids),
                CREDIT.ROLE.eq("director").or(CREDIT.ROLE.eq("cast").and(CREDIT.ORD.lt(TOP_CAST))),
            ).orderBy(CREDIT.TITLE_ID, CREDIT.ROLE.desc(), CREDIT.ORD)
            .fetchGroups(CREDIT.TITLE_ID, CREDIT.PERSON_ID)
            .mapValues { (_, people) -> people.distinct() }

    private companion object {
        const val TOP_CAST: Short = 8
    }
}

/**
 * The original title first with the UI-language title as subtitle; non-Latin originals swap.
 * Mirrors the catalog's `TitleDisplay` until that's on v3.
 */
internal object Display {
    fun of(
        original: String,
        localized: Map<String, String>,
        lang: String,
    ): Pair<String, String?> {
        val own = localized[lang]?.takeIf { it.isNotBlank() }
        if (isLatin(original)) return original to own?.takeUnless { it.equals(original, ignoreCase = true) }
        val readable = listOfNotNull(own, localized["en"]).firstOrNull { it.isNotBlank() && it != original }
        return if (readable == null) original to null else readable to original
    }

    private fun isLatin(text: String): Boolean =
        text.codePoints().allMatch { cp ->
            !Character.isLetter(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
        }
}
