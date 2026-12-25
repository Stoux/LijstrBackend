package nl.lijstr.catalog.read

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.PersonCredit
import nl.lijstr.catalog.PersonCredits
import nl.lijstr.catalog.Shelf
import nl.lijstr.catalog.TitleDisplay
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TmdbCard
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tmdb.TmdbListItem
import nl.lijstr.catalog.sync.TmdbMapper
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_MERGE
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component

/** Search (local trigram and TMDB), discover shelves and people. */
@Component
class Discovery(
    private val dsl: DSLContext,
    private val tmdb: TmdbClient,
) {
    /** Title ids, best match first: word similarity over original + nl + en titles, contains as fallback. */
    fun searchLocal(
        query: String,
        kind: TitleKind?,
        limit: Int,
    ): List<Long> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val score =
            DSL.field(
                "greatest(word_similarity({0}, {1}), coalesce(max(word_similarity({0}, {2})), 0))",
                Double::class.java,
                DSL.value(q),
                TITLE.ORIGINAL_TITLE,
                TITLE_TEXT.TITLE,
            )
        val whole =
            DSL.field(
                "greatest(similarity({0}, {1}), coalesce(max(similarity({0}, {2})), 0))",
                Double::class.java,
                DSL.value(q),
                TITLE.ORIGINAL_TITLE,
                TITLE_TEXT.TITLE,
            )
        val matches =
            DSL
                .condition("{0} <% {1}", DSL.value(q), TITLE.ORIGINAL_TITLE)
                .or(DSL.condition("{0} <% {1}", DSL.value(q), TITLE_TEXT.TITLE))
                // Plain similarity catches typos across the whole title ("severence").
                .or(DSL.condition("{0} % {1}", DSL.value(q), TITLE.ORIGINAL_TITLE))
                .or(DSL.condition("{0} % {1}", DSL.value(q), TITLE_TEXT.TITLE))
                .or(TITLE.ORIGINAL_TITLE.containsIgnoreCase(q))
                .or(TITLE_TEXT.TITLE.containsIgnoreCase(q))
        return dsl
            .select(TITLE.ID)
            .from(TITLE)
            .leftJoin(TITLE_TEXT)
            .on(TITLE_TEXT.TITLE_ID.eq(TITLE.ID))
            .where(
                matches,
                kind?.let { TITLE.KIND.eq(it.db) } ?: DSL.noCondition(),
                // Merged-away duplicates only live on as redirects.
                DSL.notExists(DSL.selectOne().from(TITLE_MERGE).where(TITLE_MERGE.DROPPED_ID.eq(TITLE.ID))),
            ).groupBy(TITLE.ID)
            // a whole-word tie goes to the closest whole title: "Dark" before "Dark Waters"
            .orderBy(score.desc(), whole.desc(), TITLE.IMDB_VOTES.desc().nullsLast(), TITLE.ID)
            .limit(limit)
            .fetch(TITLE.ID)
            .filterNotNull()
    }

    fun searchTmdb(
        query: String,
        lang: Lang,
        kind: TitleKind?,
    ): List<TmdbCard> {
        // No TMDB key = TMDB off: nothing to find, not an error.
        if (query.isBlank() || !tmdb.enabled) return emptyList()
        val hits =
            tmdb.search(query, language(lang)).results.mapNotNull { item ->
                kindOf(item.mediaType)?.takeIf { kind == null || it == kind }?.let { item to it }
            }
        return cards(hits, lang)
    }

    fun shelf(
        shelf: Shelf,
        kind: TitleKind,
        lang: Lang,
    ): List<TmdbCard> =
        if (!tmdb.enabled) {
            emptyList()
        } else {
            cards(tmdb.shelf(SHELVES.getValue(kind to shelf), language(lang)).results.map { it to kind }, lang)
        }

    fun person(
        tmdbPersonId: Long,
        lang: Lang,
    ): PersonCredits? {
        val person = tmdb.takeIf { it.enabled }?.person(tmdbPersonId, language(lang)) ?: return null
        // TMDB rarely has a Dutch biography.
        val bio = person.biography?.takeIf { it.isNotBlank() } ?: tmdb.person(tmdbPersonId, TmdbClient.EN)?.biography
        val credits =
            person.combinedCredits.cast.map { it to "cast" } + person.combinedCredits.crew.map { it to "crew" }
        val known = known(credits.mapNotNull { (item, _) -> kindOf(item.mediaType)?.let { it to item.id } })
        return PersonCredits(
            personId =
                dsl
                    .select(
                        PERSON.ID,
                    ).from(PERSON)
                    .where(PERSON.TMDB_ID.eq(person.id.toInt()))
                    .fetchOne(PERSON.ID),
            tmdbId = person.id,
            name = person.name,
            profile = person.profilePath,
            bio = bio?.takeIf { it.isNotBlank() },
            credits =
                credits
                    .mapNotNull { (item, role) ->
                        val kind = kindOf(item.mediaType) ?: return@mapNotNull null
                        val card = card(item, kind, known[kind to item.id], lang)
                        PersonCredit(
                            item.id,
                            kind,
                            card.id,
                            card.title,
                            card.subtitle,
                            card.year,
                            card.poster,
                            role,
                            item.character,
                            item.job,
                        )
                    }.sortedByDescending { it.year ?: Int.MIN_VALUE },
        )
    }

    private fun cards(
        hits: List<Pair<TmdbListItem, TitleKind>>,
        lang: Lang,
    ): List<TmdbCard> {
        val known = known(hits.map { (item, kind) -> kind to item.id })
        return hits.map { (item, kind) -> card(item, kind, known[kind to item.id], lang) }
    }

    private fun card(
        item: TmdbListItem,
        kind: TitleKind,
        id: Long?,
        lang: Lang,
    ): TmdbCard {
        val localized = item.title ?: item.name
        val original = item.originalTitle ?: item.originalName ?: localized.orEmpty()
        val display = TitleDisplay.of(original, mapOf(lang to localized), lang)
        val year = TmdbMapper.date(item.releaseDate ?: item.firstAirDate)?.year
        return TmdbCard(item.id, kind, id, display.displayTitle, display.subtitle, year, item.posterPath)
    }

    /** Our ids for (kind, TMDB id) pairs. */
    private fun known(keys: List<Pair<TitleKind, Long>>): Map<Pair<TitleKind, Long>, Long> {
        if (keys.isEmpty()) return emptyMap()
        return dsl
            .select(TITLE.ID, TITLE.KIND, TITLE.TMDB_ID)
            .from(TITLE)
            .where(TITLE.TMDB_ID.`in`(keys.map { it.second.toInt() }.toSet()))
            .fetch()
            .associate { (TitleKind.of(it.value2()!!) to it.value3()!!.toLong()) to it.value1()!! }
    }

    private fun kindOf(mediaType: String?): TitleKind? =
        when (mediaType) {
            "movie" -> TitleKind.MOVIE
            "tv" -> TitleKind.SHOW
            else -> null
        }

    private fun language(lang: Lang) = if (lang == Lang.NL) TmdbClient.NL else TmdbClient.EN

    private companion object {
        val SHELVES =
            mapOf(
                (TitleKind.MOVIE to Shelf.TRENDING) to "trending/movie/week",
                (TitleKind.MOVIE to Shelf.POPULAR) to "movie/popular",
                (TitleKind.MOVIE to Shelf.UPCOMING) to "movie/upcoming",
                (TitleKind.MOVIE to Shelf.TOP) to "movie/top_rated",
                (TitleKind.SHOW to Shelf.TRENDING) to "trending/tv/week",
                (TitleKind.SHOW to Shelf.POPULAR) to "tv/popular",
                (TitleKind.SHOW to Shelf.UPCOMING) to "tv/on_the_air",
                (TitleKind.SHOW to Shelf.TOP) to "tv/top_rated",
            )
    }
}
