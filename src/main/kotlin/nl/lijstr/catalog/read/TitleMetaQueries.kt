package nl.lijstr.catalog.read

import nl.lijstr.catalog.CastMember
import nl.lijstr.catalog.CrewMember
import nl.lijstr.catalog.EpisodeRef
import nl.lijstr.catalog.ExternalTimelineRow
import nl.lijstr.catalog.FilmMeta
import nl.lijstr.catalog.GenreRef
import nl.lijstr.catalog.ImdbScore
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ListMeta
import nl.lijstr.catalog.ProviderArrival
import nl.lijstr.catalog.ProviderOffer
import nl.lijstr.catalog.ProviderRef
import nl.lijstr.catalog.TitleDetailMeta
import nl.lijstr.catalog.TitleDisplay
import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.VideoRef
import nl.lijstr.platform.jooq.Tables.CREDIT
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.FIELD_HISTORY
import nl.lijstr.platform.jooq.Tables.GENRE
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.PROVIDER
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_GENRE
import nl.lijstr.platform.jooq.Tables.TITLE_PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import nl.lijstr.platform.jooq.Tables.VIDEO
import nl.lijstr.platform.jooq.tables.records.TitleRecord
import nl.lijstr.platform.jooq.tables.records.TitleTextRecord
import org.jooq.DSLContext
import org.springframework.stereotype.Component
import java.time.OffsetDateTime

/** Title metadata from the catalog tables, a handful of queries per call however many titles. */
@Component
class TitleMetaQueries(
    private val dsl: DSLContext,
) {
    fun listMeta(
        ids: Collection<Long>,
        lang: Lang,
    ): ListMeta {
        if (ids.isEmpty()) return ListMeta(emptyMap(), emptyMap(), emptyMap(), emptyMap())
        val metas = films(ids, lang)
        val genreIds = metas.values.flatMap { it.genres }.toSet()
        val providerIds = metas.values.flatMap { it.providers }.toSet()
        val personIds = metas.values.flatMap { it.people }.toSet()
        return ListMeta(
            titles = metas,
            people =
                dsl
                    .select(
                        PERSON.ID,
                        PERSON.NAME,
                    ).from(PERSON)
                    .where(PERSON.ID.`in`(personIds))
                    .fetchMap(PERSON.ID, PERSON.NAME),
            genres = genreNames(genreIds, lang).associate { it.id to it.name },
            providers =
                dsl.selectFrom(PROVIDER).where(PROVIDER.ID.`in`(providerIds)).fetch().associate {
                    it.id!! to ProviderRef(it.id!!, it.name!!, it.logoPath)
                },
        )
    }

    fun detail(
        id: Long,
        lang: Lang,
    ): TitleDetailMeta? {
        val card = films(listOf(id), lang)[id] ?: return null
        val t = dsl.selectFrom(TITLE).where(TITLE.ID.eq(id)).fetchSingle()
        val texts =
            dsl
                .selectFrom(
                    TITLE_TEXT,
                ).where(TITLE_TEXT.TITLE_ID.eq(id))
                .fetch()
                .associateBy { Lang.of(it.lang!!) }
        val credits = credits(listOf(id))
        return TitleDetailMeta(
            card = card,
            originalTitle = t.originalTitle!!,
            originalLanguage = t.originalLanguage,
            releaseDate = t.releaseDate,
            overview = texts[lang]?.overview ?: texts[Lang.EN]?.overview,
            tagline = texts[lang]?.tagline ?: texts[Lang.EN]?.tagline,
            certification = t.nlCertification,
            backdrop = t.backdropPath,
            logo = t.logoPath,
            genres = genreNames(card.genres.toSet(), lang).sortedBy { card.genres.indexOf(it.id) },
            imdb = t.imdbRating?.let { ImdbScore(it, t.imdbVotes) },
            mc = t.metacritic?.toInt(),
            rt = t.rt?.toInt(),
            letterboxd = t.letterboxd,
            providers = providers(id),
            cast =
                credits
                    .filter { it.role == CAST }
                    .take(DETAIL_CAST)
                    .map { CastMember(it.personId, it.tmdbId, it.name, it.character, it.profile) },
            crew =
                credits.filter { it.role != CAST }.map {
                    CrewMember(
                        it.personId,
                        it.tmdbId,
                        it.name,
                        it.role,
                        it.profile,
                    )
                },
            videos =
                dsl
                    .selectFrom(
                        VIDEO,
                    ).where(VIDEO.TITLE_ID.eq(id))
                    .orderBy(VIDEO.OFFICIAL.desc(), VIDEO.ID)
                    .fetch()
                    .map {
                        VideoRef(it.youtubeKey!!, it.lang, it.kind, it.official == true)
                    },
        )
    }

    fun findLocal(
        kind: TitleKind,
        tmdbId: Long?,
        imdbId: String?,
    ): Long? {
        val byTmdb = tmdbId?.let { TITLE.TMDB_ID.eq(it.toInt()) }
        val byImdb = imdbId?.let { TITLE.IMDB_ID.eq(it) }
        val match = listOfNotNull(byTmdb, byImdb).reduceOrNull { a, b -> a.or(b) } ?: return null
        return dsl
            .select(TITLE.ID)
            .from(TITLE)
            .where(TITLE.KIND.eq(kind.db), match)
            .orderBy(TITLE.ID)
            .limit(1)
            .fetchOne(TITLE.ID)
    }

    fun episode(
        titleId: Long,
        season: Int,
        number: Int,
    ): Long? =
        dsl
            .select(EPISODE.ID)
            .from(EPISODE)
            .join(SEASON)
            .on(SEASON.ID.eq(EPISODE.SEASON_ID))
            .where(
                EPISODE.TITLE_ID.eq(titleId),
                SEASON.NUMBER.eq(season.toShort()),
                EPISODE.NUMBER.eq(number.toShort()),
            ).fetchOne(EPISODE.ID)

    fun providerArrivals(
        ids: Collection<Long>,
        since: OffsetDateTime,
    ): Map<Long, ProviderArrival> {
        if (ids.isEmpty()) return emptyMap()
        return dsl
            .select(
                TITLE_PROVIDER.TITLE_ID,
                TITLE_PROVIDER.FIRST_SEEN_AT,
                PROVIDER.ID,
                PROVIDER.NAME,
                PROVIDER.LOGO_PATH,
            ).from(TITLE_PROVIDER)
            .join(PROVIDER)
            .on(PROVIDER.ID.eq(TITLE_PROVIDER.PROVIDER_ID))
            .where(
                TITLE_PROVIDER.TITLE_ID.`in`(ids),
                TITLE_PROVIDER.OFFER.`in`(STREAMING),
                TITLE_PROVIDER.FIRST_SEEN_AT.gt(since),
            ).orderBy(TITLE_PROVIDER.FIRST_SEEN_AT.desc(), PROVIDER.ID)
            .fetch()
            .groupBy { it.value1() }
            .mapValues { (_, rows) ->
                rows.first().let { ProviderArrival(ProviderRef(it.value3(), it.value4(), it.value5()), it.value2()) }
            }
    }

    fun episodeRefs(ids: Collection<Long>): Map<Long, EpisodeRef> {
        if (ids.isEmpty()) return emptyMap()
        return dsl
            .select(EPISODE.ID, SEASON.NUMBER, EPISODE.NUMBER, EPISODE.NAME)
            .from(EPISODE)
            .join(SEASON)
            .on(SEASON.ID.eq(EPISODE.SEASON_ID))
            .where(EPISODE.ID.`in`(ids))
            .fetch()
            .associate {
                it.value1()!! to
                    EpisodeRef(it.value1()!!, it.value2()!!.toInt(), it.value3()!!.toInt(), it.value4())
            }
    }

    fun showTmdbId(titleId: Long): Long? =
        dsl
            .select(TITLE.TMDB_ID)
            .from(TITLE)
            .where(TITLE.ID.eq(titleId), TITLE.KIND.eq(TitleKind.SHOW.db))
            .fetchOne(TITLE.TMDB_ID)
            ?.toLong()

    fun seasonNumbers(titleId: Long): List<Int> =
        dsl
            .select(SEASON.NUMBER)
            .from(SEASON)
            .where(SEASON.TITLE_ID.eq(titleId))
            .orderBy(SEASON.NUMBER)
            .fetch(SEASON.NUMBER)
            .mapNotNull { it?.toInt() }

    /** Data changes and external score moves; each score row carries the value before it. */
    fun timeline(titleId: Long): List<ExternalTimelineRow> {
        val fields =
            dsl.selectFrom(FIELD_HISTORY).where(FIELD_HISTORY.TITLE_ID.eq(titleId)).fetch().map {
                ExternalTimelineRow(
                    it.at!!,
                    "field",
                    field = it.field,
                    from = it.oldValue,
                    to = it.newValue,
                    source = it.source,
                )
            }
        val scores =
            dsl
                .selectFrom(SCORE_HISTORY)
                .where(SCORE_HISTORY.TITLE_ID.eq(titleId), SCORE_HISTORY.EPISODE_ID.isNull)
                .orderBy(SCORE_HISTORY.AT, SCORE_HISTORY.ID)
                .fetch()
                .groupBy { it.source!! }
                .flatMap { (source, rows) ->
                    rows.mapIndexed { i, r ->
                        ExternalTimelineRow(
                            r.at!!,
                            "score",
                            source = source,
                            value = r.value,
                            previous =
                                rows.getOrNull(i - 1)?.value,
                        )
                    }
                }
        return (fields + scores).sortedByDescending { it.at }
    }

    private fun films(
        ids: Collection<Long>,
        lang: Lang,
    ): Map<Long, FilmMeta> {
        val titles = dsl.selectFrom(TITLE).where(TITLE.ID.`in`(ids)).fetch()
        val texts =
            dsl
                .selectFrom(TITLE_TEXT)
                .where(TITLE_TEXT.TITLE_ID.`in`(ids))
                .fetch()
                .groupBy { it.titleId!! }
        val genres =
            dsl
                .selectFrom(TITLE_GENRE)
                .where(TITLE_GENRE.TITLE_ID.`in`(ids))
                .orderBy(TITLE_GENRE.GENRE_ID)
                .fetch()
                .groupBy({ it.titleId!! }, { it.genreId!! })
        val flatrate =
            dsl
                .selectFrom(TITLE_PROVIDER)
                .where(TITLE_PROVIDER.TITLE_ID.`in`(ids), TITLE_PROVIDER.OFFER.eq("flatrate"))
                .fetch()
                .groupBy({ it.titleId!! }, { it.providerId!! })
        val people =
            credits(ids).groupBy { it.titleId }.mapValues { (_, c) ->
                (
                    c.filter { it.role == DIRECTOR } +
                        c.filter { it.role == CAST }.take(
                            LIST_CAST,
                        )
                ).map { it.personId }.distinct()
            }
        return titles.associate { t ->
            t.id!! to
                film(
                    t,
                    texts[t.id].orEmpty(),
                    lang,
                    genres[t.id].orEmpty(),
                    flatrate[t.id].orEmpty(),
                    people[t.id].orEmpty(),
                )
        }
    }

    private fun film(
        t: TitleRecord,
        texts: List<TitleTextRecord>,
        lang: Lang,
        genres: List<Int>,
        providers: List<Int>,
        people: List<Long>,
    ): FilmMeta {
        val display = TitleDisplay.of(t.originalTitle!!, texts.associate { Lang.of(it.lang!!) to it.title }, lang)
        return FilmMeta(
            id = t.id!!,
            kind = TitleKind.of(t.kind!!),
            title = display.displayTitle,
            subtitle = display.subtitle,
            year = t.year?.toInt(),
            poster = t.posterPath,
            runtime = t.runtimeMin,
            imdb = t.imdbRating,
            imdbVotes = t.imdbVotes,
            mc = t.metacritic?.toInt(),
            backdrop = t.backdropPath,
            genres = genres,
            providers = providers,
            people = people,
        )
    }

    private fun genreNames(
        ids: Set<Int>,
        lang: Lang,
    ): List<GenreRef> =
        dsl.selectFrom(GENRE).where(GENRE.ID.`in`(ids)).fetch().map {
            GenreRef(it.id!!, if (lang == Lang.NL) it.nameNl!! else it.nameEn!!)
        }

    private fun providers(id: Long): List<ProviderOffer> =
        dsl
            .select(PROVIDER.ID, PROVIDER.NAME, PROVIDER.LOGO_PATH, TITLE_PROVIDER.OFFER)
            .from(TITLE_PROVIDER)
            .join(PROVIDER)
            .on(PROVIDER.ID.eq(TITLE_PROVIDER.PROVIDER_ID))
            .where(TITLE_PROVIDER.TITLE_ID.eq(id))
            .orderBy(TITLE_PROVIDER.OFFER, PROVIDER.NAME)
            .fetch()
            .map { ProviderOffer(it.value1()!!, it.value2()!!, it.value3(), it.value4()!!) }

    /** Credits in billing order: cast by `ord`, crew after. */
    private fun credits(ids: Collection<Long>): List<CreditRow> =
        dsl
            .select(
                CREDIT.TITLE_ID,
                CREDIT.ROLE,
                CREDIT.CHARACTER,
                PERSON.ID,
                PERSON.TMDB_ID,
                PERSON.NAME,
                PERSON.PROFILE_PATH,
            ).from(CREDIT)
            .join(PERSON)
            .on(PERSON.ID.eq(CREDIT.PERSON_ID))
            .where(CREDIT.TITLE_ID.`in`(ids))
            .orderBy(CREDIT.TITLE_ID, CREDIT.ORD.asc().nullsLast(), CREDIT.ID)
            .fetch()
            .map {
                CreditRow(
                    it.value1()!!,
                    it.value2()!!,
                    it.value3(),
                    it.value4()!!,
                    it.value5()!!,
                    it.value6()!!,
                    it.value7(),
                )
            }

    private data class CreditRow(
        val titleId: Long,
        val role: String,
        val character: String?,
        val personId: Long,
        val tmdbId: Int,
        val name: String,
        val profile: String?,
    )

    private companion object {
        const val CAST = "cast"
        const val DIRECTOR = "director"
        const val LIST_CAST = 8
        const val DETAIL_CAST = 20

        /** Offers you can just watch: "op NL-diensten". */
        val STREAMING = listOf("flatrate", "free")
    }
}
