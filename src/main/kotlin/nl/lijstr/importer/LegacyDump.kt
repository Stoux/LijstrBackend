package nl.lijstr.importer

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.SimpleDriverDataSource
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/** Everything the import needs from the old MySQL database, read in one go (it's small). */
data class LegacyData(
    val users: List<LegacyUser>,
    val permissions: List<LegacyPermission>,
    val lastLogins: Map<Long, OffsetDateTime>,
    val movies: List<LegacyMovie>,
    val ratings: List<LegacyRating>,
    val metas: List<LegacyMeta>,
    val comments: List<LegacyComment>,
    val collections: List<LegacyCollection>,
    val fieldHistory: List<LegacyFieldHistory>,
    val memeQuotes: List<LegacyMemeQuote>,
    val memeImages: List<LegacyMemeImage>,
    val emailSettings: List<LegacyEmailSetting>,
)

data class LegacyUser(
    val id: Long,
    val username: String,
    val displayName: String?,
    val email: String,
    val passwordHash: String,
    val created: OffsetDateTime?,
)

data class LegacyPermission(
    val userId: Long,
    val name: String,
    val created: OffsetDateTime?,
)

data class LegacyMovie(
    val id: Long,
    val imdbId: String,
    val title: String?,
    val dutchTitle: String?,
    val year: Int?,
    val addedById: Long?,
    val created: OffsetDateTime?,
)

/** `seen`: 0 = yes, 1 = no, 2 = unknown (ordinal of the old enum). */
data class LegacyRating(
    val id: Long,
    val userId: Long?,
    val movieId: Long?,
    val seen: Int,
    val score: BigDecimal?,
    val comment: String?,
    val latest: Boolean,
    val created: OffsetDateTime?,
    val lastModified: OffsetDateTime?,
)

data class LegacyMeta(
    val userId: Long?,
    val movieId: Long?,
    val wantToWatch: Boolean,
    val lastModified: OffsetDateTime?,
)

data class LegacyComment(
    val id: Long,
    val userId: Long?,
    val movieId: Long?,
    val text: String,
    val created: OffsetDateTime?,
)

data class LegacyCollection(
    val id: Long,
    val title: String?,
    val description: String?,
    val created: OffsetDateTime?,
    val movieIds: List<Long>,
)

data class LegacyFieldHistory(
    val className: String?,
    val objectId: Long?,
    val field: String?,
    val oldValue: String?,
    val newValue: String?,
    val created: OffsetDateTime?,
)

data class LegacyMemeQuote(
    val id: Long,
    val quote: String?,
)

data class LegacyMemeImage(
    val id: Long,
    val src: String,
    val subtitle: String?,
    val width: Int,
    val height: Int,
)

data class LegacyEmailSetting(
    val userId: Long?,
    val interval: String,
    val dayOfWeek: String?,
    val dayOfMonth: Int?,
)

/** Reads the old schema. Old datetimes are Amsterdam wall-clock time. */
class LegacyDump(
    private val jdbc: JdbcClient,
) {
    constructor(url: String, user: String, password: String) :
        this(
            JdbcClient.create(
                SimpleDriverDataSource(
                    com.mysql.cj.jdbc
                        .Driver(),
                    url,
                    user,
                    password,
                ),
            ),
        )

    fun read(): LegacyData =
        LegacyData(
            users = users(),
            permissions =
                jdbc.rows(
                    PERMISSIONS,
                ) { LegacyPermission(it.getLong("user_id"), it.getString("name"), it.time("created")) },
            lastLogins = lastLogins(),
            movies = movies(),
            ratings = ratings(),
            metas = metas(),
            comments = comments(),
            collections = collections(),
            fieldHistory = fieldHistory(),
            memeQuotes =
                jdbc.rows(
                    "select id, quote from meme_quote",
                ) { LegacyMemeQuote(it.getLong("id"), it.getString("quote")) },
            memeImages = memeImages(),
            emailSettings = emailSettings(),
        )

    private fun users() =
        jdbc.rows("select id, username, display_name, email, hashed_password, created from user order by id") {
            LegacyUser(
                it.getLong("id"),
                it.getString("username"),
                it.getString("display_name"),
                it.getString("email"),
                it.getString("hashed_password"),
                it.time("created"),
            )
        }

    private fun lastLogins() =
        jdbc
            .rows(LAST_LOGINS) { it.getLong("user_id") to it.time("at") }
            .mapNotNull { (id, at) -> at?.let { id to it } }
            .toMap()

    private fun movies() =
        jdbc.rows("select id, imdb_id, title, dutch_title, year, added_by_id, created from movie order by id") {
            LegacyMovie(
                it.getLong("id"),
                it.getString("imdb_id").trim(),
                it.getString("title"),
                it.getString("dutch_title"),
                it.int("year"),
                it.long("added_by_id"),
                it.time("created"),
            )
        }

    private fun ratings() =
        jdbc.rows("select * from movie_rating order by id") {
            LegacyRating(
                it.getLong("id"),
                it.long("user_id"),
                it.long("movie_id"),
                it.getInt("seen"),
                it.getBigDecimal("rating"),
                it.getString("comment"),
                it.getBoolean("latest"),
                it.time("created"),
                it.time("last_modified"),
            )
        }

    private fun metas() =
        jdbc.rows("select user_id, movie_id, want_to_watch, last_modified from movie_user_meta order by id") {
            LegacyMeta(
                it.long("user_id"),
                it.long("movie_id"),
                it.getBoolean("want_to_watch"),
                it.time("last_modified"),
            )
        }

    private fun comments() =
        jdbc.rows("select id, user_id, movie_id, comment, created from movie_comment order by id") {
            LegacyComment(
                it.getLong("id"),
                it.long("user_id"),
                it.long("movie_id"),
                it.getString("comment"),
                it.time("created"),
            )
        }

    private fun collections(): List<LegacyCollection> {
        val items =
            jdbc
                .rows(
                    "select collections_id, movies_id from movie_collection_movies order by collections_id, movies_id",
                ) {
                    it.getLong("collections_id") to it.getLong("movies_id")
                }.groupBy({ it.first }, { it.second })
        return jdbc.rows("select id, title, description, created from movie_collection order by id") {
            val id = it.getLong("id")
            LegacyCollection(
                id,
                it.getString("title"),
                it.getString("description"),
                it.time("created"),
                items[id].orEmpty(),
            )
        }
    }

    private fun fieldHistory() =
        jdbc.rows("select class_name, object_id, field, old_value, new_value, created from field_history order by id") {
            LegacyFieldHistory(
                it.getString("class_name"),
                it.long("object_id"),
                it.getString("field"),
                it.getString("old_value"),
                it.getString("new_value"),
                it.time("created"),
            )
        }

    private fun memeImages() =
        jdbc.rows("select id, img_src, img_subtitle, img_width, img_height from meme_image order by id") {
            LegacyMemeImage(
                it.getLong("id"),
                it.getString("img_src"),
                it.getString("img_subtitle"),
                it.getInt("img_width"),
                it.getInt("img_height"),
            )
        }

    private fun emailSettings() =
        jdbc.rows("select * from user_email_settings order by id") {
            LegacyEmailSetting(
                it.long("user_id"),
                it.getString("update_interval"),
                it.getString("preferred_day_of_week"),
                it.int("preferred_day_of_month"),
            )
        }

    private companion object {
        const val PERMISSIONS =
            "select g.user_id, p.name, g.created from granted_permission g " +
                "join permission p on p.id = g.permission_id where g.user_id is not null order by g.id"

        const val LAST_LOGINS =
            "select user_id, max(timestamp) as at from login_attempt " +
                "where success and user_id is not null group by user_id"
    }
}

private val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")

private fun <T : Any> JdbcClient.rows(
    sql: String,
    row: (ResultSet) -> T,
): List<T> = sql(sql).query { rs, _ -> row(rs) }.list()

private fun ResultSet.time(column: String): OffsetDateTime? =
    getObject(column, LocalDateTime::class.java)?.atZone(AMSTERDAM)?.toOffsetDateTime()

private fun ResultSet.long(column: String): Long? = getLong(column).takeUnless { wasNull() }

private fun ResultSet.int(column: String): Int? = getInt(column).takeUnless { wasNull() }
