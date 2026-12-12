package nl.lijstr.support

import nl.lijstr.identity.Permission
import nl.lijstr.platform.jooq.Tables.APP_USER
import nl.lijstr.platform.jooq.Tables.EPISODE
import nl.lijstr.platform.jooq.Tables.GROUP_MEMBER
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.SEASON
import nl.lijstr.platform.jooq.Tables.SEEN_SUGGESTION
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.Tables.USER_PERMISSION
import nl.lijstr.platform.jooq.Tables.USER_SETTING
import org.jooq.DSLContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicInteger

/** Fictional people and groups, straight into the database (like the importer would). */
class Fixtures(
    private val db: DSLContext,
) {
    data class User(
        val id: Long,
        val username: String,
        val email: String,
        val password: String,
    )

    fun user(
        displayName: String = "Test Persoon",
        permissions: Set<Permission> = setOf(Permission.MOVIES),
        passwordHash: String? = IMPORTED_HASH,
        password: String = IMPORTED_PASSWORD,
        deactivated: Boolean = false,
        profilePublic: Boolean = false,
    ): User {
        val n = counter.incrementAndGet()
        val username = "user$n-${System.nanoTime() % 100_000}"
        val email = "$username@lijstr.test"
        val id =
            db
                .insertInto(APP_USER)
                .set(APP_USER.USERNAME, username)
                .set(APP_USER.DISPLAY_NAME, displayName)
                .set(APP_USER.EMAIL, email)
                .set(APP_USER.PASSWORD_HASH, passwordHash)
                .set(APP_USER.PROFILE_PUBLIC, profilePublic)
                .set(APP_USER.DEACTIVATED_AT, if (deactivated) OffsetDateTime.now() else null)
                .returning(APP_USER.ID)
                .fetchOne()!!
                .id
        db.insertInto(USER_SETTING).set(USER_SETTING.USER_ID, id).execute()
        permissions.forEach {
            db
                .insertInto(USER_PERMISSION)
                .set(USER_PERMISSION.USER_ID, id)
                .set(USER_PERMISSION.PERMISSION, it.code)
                .execute()
        }
        return User(id, username, email, password)
    }

    fun admin(): User = user("Ada Admin", setOf(Permission.MOVIES, Permission.SHOWS, Permission.ADMIN))

    fun group(
        public: Boolean = false,
        moviesEnabled: Boolean = true,
        showsEnabled: Boolean = true,
        vararg members: User,
    ): Pair<Long, String> {
        val slug = "groep-${counter.incrementAndGet()}-${System.nanoTime() % 100_000}"
        val id =
            db
                .insertInto(USER_GROUP)
                .set(USER_GROUP.NAME, "Groep $slug")
                .set(USER_GROUP.SLUG, slug)
                .set(USER_GROUP.PUBLIC, public)
                .set(USER_GROUP.MOVIES_ENABLED, moviesEnabled)
                .set(USER_GROUP.SHOWS_ENABLED, showsEnabled)
                .returning(USER_GROUP.ID)
                .fetchOne()!!
                .id
        members.forEach { addMember(id, it) }
        return id to slug
    }

    fun addMember(
        groupId: Long,
        user: User,
    ) {
        db
            .insertInto(GROUP_MEMBER)
            .set(GROUP_MEMBER.GROUP_ID, groupId)
            .set(GROUP_MEMBER.USER_ID, user.id)
            .execute()
    }

    /** Episode ids by (season, number); season ids by number. */
    data class Show(
        val id: Long,
        val seasons: Map<Int, Long>,
        val episodes: Map<Pair<Int, Int>, Long>,
    ) {
        fun ep(
            season: Int,
            number: Int,
        ): Long = episodes.getValue(season to number)
    }

    /**
     * A show with [episodeCounts] episodes per season (season 1 upward, plus [specials] in season
     * 0). Everything aired a year ago except the last [unaired] episodes of the last season.
     */
    fun show(
        title: String = "Testserie",
        episodeCounts: List<Int> = listOf(3, 3),
        unaired: Int = 0,
        specials: Int = 0,
        status: String = "returning",
        vararg groupIds: Long,
    ): Show {
        val id =
            db
                .insertInto(TITLE)
                .set(TITLE.KIND, "show")
                .set(TITLE.TMDB_ID, tmdbCounter.incrementAndGet())
                .set(TITLE.ORIGINAL_TITLE, title)
                .set(TITLE.YEAR, 2020.toShort())
                .set(TITLE.STATUS, status)
                .returning(TITLE.ID)
                .fetchOne()!!
                .id
        listOf("en", "nl").forEach {
            db
                .insertInto(
                    TITLE_TEXT,
                ).set(TITLE_TEXT.TITLE_ID, id)
                .set(TITLE_TEXT.LANG, it)
                .set(TITLE_TEXT.TITLE, title)
                .execute()
        }
        val aired = LocalDate.now().minusYears(1)
        val future = LocalDate.now().plusMonths(1)
        val counts = listOf(specials) + episodeCounts
        val seasons = mutableMapOf<Int, Long>()
        val episodes = mutableMapOf<Pair<Int, Int>, Long>()
        counts.forEachIndexed { season, count ->
            if (season == 0 && count == 0) return@forEachIndexed
            val seasonId =
                db
                    .insertInto(SEASON)
                    .set(SEASON.TITLE_ID, id)
                    .set(SEASON.NUMBER, season.toShort())
                    .set(SEASON.EPISODE_COUNT, count.toShort())
                    .returning(SEASON.ID)
                    .fetchOne()!!
                    .id
            seasons[season] = seasonId
            (1..count).forEach { number ->
                val last = season == counts.lastIndex && number > count - unaired
                val airDate = if (last) future.plusDays(number.toLong()) else aired.plusDays(season * 10L + number)
                episodes[season to number] = episode(id, seasonId, season, number, airDate)
            }
        }
        groupIds.forEach { onGroupList(it, id) }
        return Show(id, seasons, episodes)
    }

    private fun episode(
        titleId: Long,
        seasonId: Long,
        season: Int,
        number: Int,
        airDate: LocalDate,
    ): Long =
        db
            .insertInto(EPISODE)
            .set(EPISODE.SEASON_ID, seasonId)
            .set(EPISODE.TITLE_ID, titleId)
            .set(EPISODE.NUMBER, number.toShort())
            .set(EPISODE.NAME, "S${season}E$number")
            .set(EPISODE.AIR_DATE, airDate)
            .set(EPISODE.IMDB_RATING, BigDecimal.valueOf(8.0))
            .set(EPISODE.IMDB_VOTES, 100)
            .returning(EPISODE.ID)
            .fetchOne()!!
            .id

    /** A catalog movie with English and Dutch text, optionally on group lists. */
    fun movie(
        title: String = "Testfilm",
        year: Int = 2020,
        imdb: Double? = 7.0,
        nlTitle: String? = null,
        vararg groupIds: Long,
    ): Long {
        val id =
            db
                .insertInto(TITLE)
                .set(TITLE.KIND, "movie")
                .set(TITLE.TMDB_ID, tmdbCounter.incrementAndGet())
                .set(TITLE.ORIGINAL_TITLE, title)
                .set(TITLE.YEAR, year.toShort())
                .set(TITLE.RUNTIME_MIN, 110)
                .set(TITLE.IMDB_RATING, imdb?.let(BigDecimal::valueOf))
                .returning(TITLE.ID)
                .fetchOne()!!
                .id
        db
            .insertInto(
                TITLE_TEXT,
            ).set(TITLE_TEXT.TITLE_ID, id)
            .set(TITLE_TEXT.LANG, "en")
            .set(TITLE_TEXT.TITLE, title)
            .execute()
        db
            .insertInto(TITLE_TEXT)
            .set(TITLE_TEXT.TITLE_ID, id)
            .set(TITLE_TEXT.LANG, "nl")
            .set(TITLE_TEXT.TITLE, nlTitle ?: title)
            .execute()
        groupIds.forEach { onGroupList(it, id) }
        return id
    }

    fun onGroupList(
        groupId: Long,
        titleId: Long,
    ) {
        db
            .insertInto(GROUP_TITLE)
            .set(GROUP_TITLE.GROUP_ID, groupId)
            .set(GROUP_TITLE.TITLE_ID, titleId)
            .execute()
    }

    fun suggestions(
        userId: Long,
        titleId: Long,
    ): Int = db.fetchCount(SEEN_SUGGESTION, SEEN_SUGGESTION.USER_ID.eq(userId), SEEN_SUGGESTION.TITLE_ID.eq(titleId))

    companion object {
        private val tmdbCounter = AtomicInteger(1_000_000)

        private val counter = AtomicInteger()

        /** A legacy-style `$2a$10$` BCrypt hash, as the old site stored them. */
        const val IMPORTED_HASH = "\$2a\$10\$Xn31vJNv8jMxIZVIDWfThOSYr57M2w7qaKqyeT8xgvF4aylEdM2s2"
        const val IMPORTED_PASSWORD = "lijstr-member"
    }
}
