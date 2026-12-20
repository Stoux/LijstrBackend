package nl.lijstr.integrations.server

import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

@Schema(enumAsRef = true)
enum class ConnectionKind(
    @get:JsonValue val db: String,
) {
    JELLYFIN("jellyfin"),
    PLEX("plex"),
    SEERR("seerr"),
    ;

    val mediaServer: Boolean get() = this != SEERR

    companion object {
        fun of(db: String): ConnectionKind = entries.first { it.db == db }
    }
}

data class ServerInfo(
    /** Jellyfin server id / Plex machine identifier, for links; Seerr: null. */
    val serverId: String?,
    val name: String,
    val version: String?,
)

data class ServerUser(
    val id: String,
    val name: String,
    val email: String? = null,
)

/** External ids as the servers give them. */
data class ExternalIds(
    val tmdb: Long? = null,
    val imdb: String? = null,
    val tvdb: Long? = null,
) {
    val empty: Boolean get() = tmdb == null && imdb == null && tvdb == null
}

/** A movie or show on the server ("op server"). */
data class LibraryEntry(
    val serverItemId: String,
    val show: Boolean,
    val ids: ExternalIds,
    val addedAt: Instant?,
)

/**
 * A playback as a server reports it, before we know the Lijstr user or title. Episodes carry the
 * show's ids and the season and episode number.
 */
data class RawPlay(
    val serverUserId: String,
    val serverItemId: String,
    val episode: Boolean,
    val ids: ExternalIds,
    val showIds: ExternalIds? = null,
    /** The show's id on the server, to look its external ids up when [showIds] is missing. */
    val showServerId: String? = null,
    val season: Int? = null,
    val number: Int? = null,
    /** The last episode when one file holds more (S01E04-E05). */
    val lastNumber: Int? = null,
    val playedAt: Instant,
    /** Scrobbled, or stopped at 90 % or more. */
    val finished: Boolean,
) {
    /** One play per episode in the file. */
    fun perEpisode(): List<RawPlay> {
        val first = number ?: return listOf(this)
        val numbers = first..(lastNumber ?: first)
        return if (numbers.count() in 2..MAX_IN_FILE) {
            numbers.map { copy(number = it, lastNumber = null) }
        } else {
            listOf(this)
        }
    }

    private companion object {
        /** More than this in one file is a numbering mistake. */
        const val MAX_IN_FILE = 10
    }
}

/** What Lijstr needs from Jellyfin and Plex. */
interface MediaServer {
    fun test(): ServerInfo

    fun users(): List<ServerUser>

    fun library(): List<LibraryEntry>

    /** Finished plays after [since] for these server users, oldest first. */
    fun playedSince(
        since: Instant,
        serverUserIds: Set<String>,
    ): List<RawPlay>

    /** External ids of one item (a show, for webhook episodes that only name their show's server id). */
    fun itemIds(serverItemId: String): ExternalIds
}

/** Webhook episodes only know their show's server id; this fills in the show's external ids. */
fun MediaServer.withShowIds(play: RawPlay): RawPlay =
    if (!play.episode || play.showIds != null ||
        play.showServerId == null
    ) {
        play
    } else {
        play.copy(showIds = itemIds(play.showServerId))
    }
