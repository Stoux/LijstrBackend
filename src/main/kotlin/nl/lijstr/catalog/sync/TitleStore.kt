package nl.lijstr.catalog.sync

import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.platform.jooq.Tables.CREDIT
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.NETWORK
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.PROVIDER
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_GENRE
import nl.lijstr.platform.jooq.Tables.TITLE_NETWORK
import nl.lijstr.platform.jooq.Tables.TITLE_PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import nl.lijstr.platform.jooq.Tables.VIDEO
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Writes [TitleSnapshot]s: the title row is upserted, its TMDB children replaced. Seasons and episodes are kept. */
@Component
class TitleStore(
    private val dsl: DSLContext,
) {
    /** Upserts by (kind, tmdb_id); a new row takes [preferredId] when given (old movie ids on import). */
    fun upsert(
        snapshot: TitleSnapshot,
        preferredId: Long? = null,
    ): Long =
        dsl.transactionResult { tx ->
            val db = tx.dsl()
            val known = db.fetchExists(TITLE, TITLE.KIND.eq(snapshot.kind.db), TITLE.TMDB_ID.eq(snapshot.tmdbId))
            val id = upsertTitle(db, snapshot, preferredId)
            writeTexts(db, id, snapshot)
            writeGenres(db, id, snapshot.genres)
            writeCredits(db, id, snapshot.credits)
            writeVideos(db, id, snapshot.videos)
            writeProviders(db, id, snapshot.providers, known)
            writeNetworks(db, id, snapshot.networks)
            writeSeasons(db, id, snapshot.seasons)
            id
        }

    /** A title's kind and TMDB id. */
    fun tmdbOf(titleId: Long): Pair<TitleKind, Long>? =
        dsl
            .select(TITLE.KIND, TITLE.TMDB_ID)
            .from(TITLE)
            .where(TITLE.ID.eq(titleId))
            .fetchOne { TitleKind.of(it.value1()!!) to it.value2()!!.toLong() }

    /**
     * Points a title at another TMDB id (a wrong match), dropping what came from the old one's IMDb
     * entry; the next sync fills it in for the new one.
     */
    fun retarget(
        titleId: Long,
        tmdbId: Long,
    ) {
        dsl
            .update(TITLE)
            .set(TITLE.TMDB_ID, tmdbId.toInt())
            .setNull(TITLE.IMDB_ID)
            .setNull(TITLE.IMDB_RATING)
            .setNull(TITLE.IMDB_VOTES)
            .where(TITLE.ID.eq(titleId))
            .execute()
    }

    fun find(
        kind: TitleKind,
        tmdbId: Long,
    ): Long? =
        dsl
            .select(TITLE.ID)
            .from(TITLE)
            .where(TITLE.KIND.eq(kind.db), TITLE.TMDB_ID.eq(tmdbId.toInt()))
            .fetchOne(TITLE.ID)

    /** Sets the Dutch title only where TMDB has none (the stored one is still the original title). */
    fun fallbackDutchTitle(
        titleId: Long,
        dutchTitle: String,
    ) {
        dsl
            .update(TITLE_TEXT)
            .set(TITLE_TEXT.TITLE, dutchTitle)
            .where(TITLE_TEXT.TITLE_ID.eq(titleId), TITLE_TEXT.LANG.eq(Lang.NL.code))
            .and(TITLE_TEXT.TITLE.eq(DSL.select(TITLE.ORIGINAL_TITLE).from(TITLE).where(TITLE.ID.eq(titleId))))
            .execute()
    }

    /** Full episode lists; TVmaze dates stay when TVmaze set them. */
    fun upsertEpisodes(
        titleId: Long,
        episodes: List<EpisodeSnapshot>,
    ) {
        dsl.transaction { tx ->
            val db = tx.dsl()
            val seasonIds =
                db
                    .select(SEASON.NUMBER, SEASON.ID)
                    .from(SEASON)
                    .where(SEASON.TITLE_ID.eq(titleId))
                    .fetchMap(SEASON.NUMBER, SEASON.ID)
            episodes.filter { seasonIds[it.season.toShort()] != null }.chunked(BATCH).forEach { chunk ->
                val insert =
                    chunk.fold(
                        db.insertInto(
                            EPISODE,
                            EPISODE.SEASON_ID,
                            EPISODE.TITLE_ID,
                            EPISODE.NUMBER,
                            EPISODE.NAME,
                            EPISODE.OVERVIEW,
                            EPISODE.AIR_DATE,
                            EPISODE.RUNTIME_MIN,
                            EPISODE.STILL_PATH,
                            EPISODE.TMDB_RATING,
                            EPISODE.TMDB_VOTES,
                        ),
                    ) { q, e ->
                        q.values(
                            seasonIds[e.season.toShort()],
                            titleId,
                            e.number.toShort(),
                            e.name,
                            e.overview,
                            e.airDate,
                            e.runtimeMin,
                            e.stillPath,
                            e.tmdbRating,
                            e.tmdbVotes,
                        )
                    }
                insert
                    .onConflict(EPISODE.SEASON_ID, EPISODE.NUMBER)
                    .doUpdate()
                    .set(EPISODE.NAME, DSL.excluded(EPISODE.NAME))
                    .set(EPISODE.OVERVIEW, DSL.excluded(EPISODE.OVERVIEW))
                    .set(
                        EPISODE.AIR_DATE,
                        DSL.`when`(EPISODE.AIR_DATE_TVMAZE, EPISODE.AIR_DATE).otherwise(DSL.excluded(EPISODE.AIR_DATE)),
                    ).set(EPISODE.RUNTIME_MIN, DSL.excluded(EPISODE.RUNTIME_MIN))
                    .set(EPISODE.STILL_PATH, DSL.excluded(EPISODE.STILL_PATH))
                    .set(EPISODE.TMDB_RATING, DSL.excluded(EPISODE.TMDB_RATING))
                    .set(EPISODE.TMDB_VOTES, DSL.excluded(EPISODE.TMDB_VOTES))
                    .execute()
            }
            db
                .update(TITLE)
                .set(TITLE.EPISODES_SYNCED_AT, now())
                .where(TITLE.ID.eq(titleId))
                .execute()
        }
    }

    private fun upsertTitle(
        db: DSLContext,
        s: TitleSnapshot,
        preferredId: Long?,
    ): Long {
        val existing =
            db
                .select(TITLE.ID)
                .from(TITLE)
                .where(TITLE.KIND.eq(s.kind.db), TITLE.TMDB_ID.eq(s.tmdbId))
                .fetchOne(TITLE.ID)
        val values =
            mapOf(
                TITLE.KIND to s.kind.db,
                TITLE.TMDB_ID to s.tmdbId,
                TITLE.ORIGINAL_TITLE to s.originalTitle,
                TITLE.ORIGINAL_LANGUAGE to s.originalLanguage,
                TITLE.YEAR to s.year?.toShort(),
                TITLE.RELEASE_DATE to s.releaseDate,
                TITLE.RUNTIME_MIN to s.runtimeMin,
                TITLE.STATUS to s.status,
                TITLE.NL_CERTIFICATION to s.nlCertification,
                TITLE.POSTER_PATH to s.posterPath,
                TITLE.BACKDROP_PATH to s.backdropPath,
                TITLE.LOGO_PATH to s.logoPath,
                TITLE.REFRESH_TIER to s.refreshTier.db,
                TITLE.REFRESHED_AT to now(),
            ) + listOfNotNull(s.imdbId?.let { TITLE.IMDB_ID to it })
        if (existing != null) {
            db
                .update(TITLE)
                .set(values)
                .where(TITLE.ID.eq(existing))
                .execute()
            return existing
        }
        val withId = if (preferredId != null) values + (TITLE.ID to preferredId) else values
        return checkNotNull(
            db
                .insertInto(TITLE)
                .set(withId)
                .returning(TITLE.ID)
                .fetchOne()
                ?.id,
        )
    }

    private fun writeTexts(
        db: DSLContext,
        id: Long,
        s: TitleSnapshot,
    ) {
        Lang.entries.forEach { lang ->
            val text = s.texts[lang] ?: TextSnapshot(null, null, null)
            val update =
                db
                    .insertInto(TITLE_TEXT)
                    .set(TITLE_TEXT.TITLE_ID, id)
                    .set(TITLE_TEXT.LANG, lang.code)
                    .set(TITLE_TEXT.TITLE, text.title ?: s.originalTitle)
                    .set(TITLE_TEXT.OVERVIEW, text.overview)
                    .set(TITLE_TEXT.TAGLINE, text.tagline)
                    .onConflict(TITLE_TEXT.TITLE_ID, TITLE_TEXT.LANG)
                    .doUpdate()
                    .set(TITLE_TEXT.OVERVIEW, DSL.excluded(TITLE_TEXT.OVERVIEW))
                    .set(TITLE_TEXT.TAGLINE, DSL.excluded(TITLE_TEXT.TAGLINE))
            // Without a TMDB title the stored one stays (it may be the old Lijstr Dutch title).
            if (text.title != null) update.set(TITLE_TEXT.TITLE, text.title).execute() else update.execute()
        }
    }

    private fun writeGenres(
        db: DSLContext,
        id: Long,
        genres: List<GenreSnapshot>,
    ) {
        db.deleteFrom(TITLE_GENRE).where(TITLE_GENRE.TITLE_ID.eq(id)).execute()
        if (genres.isEmpty()) return
        genres
            .distinctBy { it.id }
            .fold(db.insertInto(TITLE_GENRE, TITLE_GENRE.TITLE_ID, TITLE_GENRE.GENRE_ID)) { q, g -> q.values(id, g.id) }
            .execute()
    }

    private fun writeCredits(
        db: DSLContext,
        id: Long,
        credits: List<CreditSnapshot>,
    ) {
        db.deleteFrom(CREDIT).where(CREDIT.TITLE_ID.eq(id)).execute()
        if (credits.isEmpty()) return
        val personIds = mutableMapOf<Int, Long>()
        // Shared rows are upserted in id order, so parallel syncs lock them in the same order (no deadlocks).
        credits.distinctBy { it.personTmdbId }.sortedBy { it.personTmdbId }.chunked(BATCH).forEach { chunk ->
            chunk
                .fold(db.insertInto(PERSON, PERSON.TMDB_ID, PERSON.NAME, PERSON.PROFILE_PATH)) { q, c ->
                    q.values(c.personTmdbId, c.name, c.profilePath)
                }.onConflict(PERSON.TMDB_ID)
                .doUpdate()
                .set(PERSON.NAME, DSL.excluded(PERSON.NAME))
                .set(PERSON.PROFILE_PATH, DSL.excluded(PERSON.PROFILE_PATH))
                .returningResult(PERSON.TMDB_ID, PERSON.ID)
                .fetch()
                .forEach { personIds[it.value1()!!] = it.value2()!! }
        }
        credits.chunked(BATCH).forEach { chunk ->
            chunk
                .fold(
                    db.insertInto(CREDIT, CREDIT.TITLE_ID, CREDIT.PERSON_ID, CREDIT.ROLE, CREDIT.CHARACTER, CREDIT.ORD),
                ) { q, c ->
                    q.values(id, personIds.getValue(c.personTmdbId), c.role.db, c.character, c.ord?.toShort())
                }.execute()
        }
    }

    private fun writeVideos(
        db: DSLContext,
        id: Long,
        videos: List<VideoSnapshot>,
    ) {
        db.deleteFrom(VIDEO).where(VIDEO.TITLE_ID.eq(id)).execute()
        if (videos.isEmpty()) return
        videos
            .fold(
                db.insertInto(VIDEO, VIDEO.TITLE_ID, VIDEO.YOUTUBE_KEY, VIDEO.LANG, VIDEO.KIND, VIDEO.OFFICIAL),
            ) { q, v ->
                q.values(id, v.youtubeKey, v.lang, v.kind, v.official)
            }.execute()
    }

    /**
     * Keeps the rows that are still offered (with their first-seen time), drops the gone ones and
     * adds the new ones: seen now on a title we already had ([known]), else null (not news).
     */
    private fun writeProviders(
        db: DSLContext,
        id: Long,
        providers: List<ProviderSnapshot>,
        known: Boolean,
    ) {
        val offered = providers.distinctBy { it.id to it.offer }
        val current =
            db
                .select(TITLE_PROVIDER.PROVIDER_ID, TITLE_PROVIDER.OFFER)
                .from(TITLE_PROVIDER)
                .where(TITLE_PROVIDER.TITLE_ID.eq(id))
                .fetchSet { it.value1() to it.value2() }
        val wanted = offered.map { it.id to it.offer }.toSet()
        (current - wanted).forEach { (provider, offer) ->
            db
                .deleteFrom(TITLE_PROVIDER)
                .where(
                    TITLE_PROVIDER.TITLE_ID.eq(id),
                    TITLE_PROVIDER.PROVIDER_ID.eq(provider),
                    TITLE_PROVIDER.OFFER.eq(offer),
                ).execute()
        }
        if (offered.isEmpty()) return
        offered
            .distinctBy { it.id }
            .sortedBy { it.id }
            .fold(db.insertInto(PROVIDER, PROVIDER.ID, PROVIDER.NAME, PROVIDER.LOGO_PATH)) { q, p ->
                q.values(p.id, p.name, p.logoPath)
            }.onConflict(PROVIDER.ID)
            .doUpdate()
            .set(PROVIDER.NAME, DSL.excluded(PROVIDER.NAME))
            .set(PROVIDER.LOGO_PATH, DSL.excluded(PROVIDER.LOGO_PATH))
            .execute()
        val firstSeen = if (known) DSL.currentOffsetDateTime() else DSL.inline(null, TITLE_PROVIDER.FIRST_SEEN_AT)
        offered
            .fold(
                db.insertInto(
                    TITLE_PROVIDER,
                    TITLE_PROVIDER.TITLE_ID,
                    TITLE_PROVIDER.PROVIDER_ID,
                    TITLE_PROVIDER.OFFER,
                    TITLE_PROVIDER.FIRST_SEEN_AT,
                ),
            ) { q, p ->
                q.values(DSL.inline(id), DSL.inline(p.id), DSL.inline(p.offer), firstSeen)
            }.onConflict(TITLE_PROVIDER.TITLE_ID, TITLE_PROVIDER.PROVIDER_ID, TITLE_PROVIDER.OFFER)
            .doUpdate()
            .set(TITLE_PROVIDER.UPDATED_AT, DSL.currentOffsetDateTime())
            .execute()
    }

    private fun writeNetworks(
        db: DSLContext,
        id: Long,
        networks: List<NetworkSnapshot>,
    ) {
        db.deleteFrom(TITLE_NETWORK).where(TITLE_NETWORK.TITLE_ID.eq(id)).execute()
        val unique = networks.distinctBy { it.id }
        if (unique.isEmpty()) return
        // Sorted ids: concurrent syncs take the row locks in the same order.
        unique
            .sortedBy { it.id }
            .fold(db.insertInto(NETWORK, NETWORK.ID, NETWORK.NAME, NETWORK.LOGO_PATH)) { q, n ->
                q.values(n.id, n.name, n.logoPath)
            }.onConflict(NETWORK.ID)
            .doUpdate()
            .set(NETWORK.NAME, DSL.excluded(NETWORK.NAME))
            .set(NETWORK.LOGO_PATH, DSL.excluded(NETWORK.LOGO_PATH))
            .execute()
        unique
            .withIndex()
            .fold(
                db.insertInto(TITLE_NETWORK, TITLE_NETWORK.TITLE_ID, TITLE_NETWORK.NETWORK_ID, TITLE_NETWORK.ORD),
            ) { q, (i, n) ->
                q.values(id, n.id, i.toShort())
            }.execute()
    }

    private fun writeSeasons(
        db: DSLContext,
        id: Long,
        seasons: List<SeasonSnapshot>,
    ) {
        if (seasons.isEmpty()) return
        seasons
            .fold(
                db.insertInto(
                    SEASON,
                    SEASON.TITLE_ID,
                    SEASON.NUMBER,
                    SEASON.NAME,
                    SEASON.AIR_DATE,
                    SEASON.EPISODE_COUNT,
                    SEASON.POSTER_PATH,
                    SEASON.TMDB_RATING,
                ),
            ) { q, s ->
                q.values(
                    id,
                    s.number.toShort(),
                    s.name,
                    s.airDate,
                    s.episodeCount?.toShort(),
                    s.posterPath,
                    s.tmdbRating,
                )
            }.onConflict(SEASON.TITLE_ID, SEASON.NUMBER)
            .doUpdate()
            .set(SEASON.NAME, DSL.excluded(SEASON.NAME))
            .set(SEASON.AIR_DATE, DSL.excluded(SEASON.AIR_DATE))
            .set(SEASON.EPISODE_COUNT, DSL.excluded(SEASON.EPISODE_COUNT))
            .set(SEASON.POSTER_PATH, DSL.excluded(SEASON.POSTER_PATH))
            .set(SEASON.TMDB_RATING, DSL.excluded(SEASON.TMDB_RATING))
            .execute()
    }

    private fun now() = OffsetDateTime.now(ZoneOffset.UTC)

    private companion object {
        const val BATCH = 500
    }
}
