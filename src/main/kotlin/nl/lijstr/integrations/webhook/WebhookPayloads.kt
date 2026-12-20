package nl.lijstr.integrations.webhook

import nl.lijstr.integrations.playback.PlaybackRules
import nl.lijstr.integrations.server.ExternalIds
import nl.lijstr.integrations.server.JellyfinServer
import nl.lijstr.integrations.server.LibraryEntry
import nl.lijstr.integrations.server.PlexServer
import nl.lijstr.integrations.server.RawPlay
import nl.lijstr.integrations.server.text
import tools.jackson.databind.JsonNode
import java.time.Instant

/** What a webhook said, once read. */
sealed interface WebhookEvent {
    val kind: String

    data class Played(
        override val kind: String,
        val play: RawPlay,
    ) : WebhookEvent

    /** Something new in the library; for an episode only its show's server id is known. */
    data class Added(
        override val kind: String,
        val entry: LibraryEntry?,
        val showServerId: String?,
    ) : WebhookEvent

    data class Ignored(
        override val kind: String,
    ) : WebhookEvent
}

/**
 * The Jellyfin webhook plugin, Generic destination with "Send All Properties": `NotificationType`
 * plus the item's fields (`Provider_tmdb`, `SeriesId`, `SeasonNumber`, ...).
 */
object JellyfinWebhook {
    private val PLAY_TYPES = setOf("Movie", "Episode")

    /** `UserDataSaved` also comes for a favourite or a rating on something seen long ago. */
    private val PLAY_REASONS = setOf(null, "PlaybackFinished", "TogglePlayed")

    fun parse(
        json: JsonNode,
        now: Instant,
    ): WebhookEvent {
        val type = json.text("NotificationType") ?: "Unknown"
        val itemType = json.text("ItemType")
        return when {
            type == "PlaybackStop" && itemType in PLAY_TYPES -> {
                WebhookEvent.Played(type, play(json, now, finished(json)))
            }

            // "Mark played" in a client.
            type == "UserDataSaved" && itemType in PLAY_TYPES && bool(json, "Played") == true &&
                json.text("SaveReason") in PLAY_REASONS -> {
                WebhookEvent.Played(type, play(json, now, true))
            }

            type == "ItemAdded" && itemType == "Episode" -> {
                WebhookEvent.Added(type, null, id(json, "SeriesId"))
            }

            type == "ItemAdded" && itemType in setOf("Movie", "Series") -> {
                WebhookEvent.Added(
                    type,
                    LibraryEntry(id(json, "ItemId")!!, itemType == "Series", ids(json), now),
                    null,
                )
            }

            else -> {
                WebhookEvent.Ignored(type)
            }
        }
    }

    private fun play(
        json: JsonNode,
        now: Instant,
        finished: Boolean,
    ): RawPlay {
        val episode = json.text("ItemType") == "Episode"
        return RawPlay(
            serverUserId = id(json, "UserId").orEmpty(),
            serverItemId = id(json, "ItemId").orEmpty(),
            episode = episode,
            ids = ids(json),
            showServerId = id(json, "SeriesId").takeIf { episode },
            season = int(json, "SeasonNumber"),
            number = int(json, "EpisodeNumber"),
            lastNumber = int(json, "EpisodeNumberEnd"),
            playedAt = json.text("UtcTimestamp")?.let(JellyfinServer::instant) ?: now,
            finished = finished,
        )
    }

    private fun finished(json: JsonNode) =
        PlaybackRules.finished(
            bool(json, "PlayedToCompletion"),
            long(json, "PlaybackPositionTicks"),
            long(json, "RunTimeTicks"),
        )

    private fun ids(json: JsonNode) =
        ExternalIds(
            json.text("Provider_tmdb")?.toLongOrNull(),
            json.text("Provider_imdb"),
            json.text("Provider_tvdb")?.toLongOrNull(),
        )

    /** The API writes ids without dashes, older plugins with. */
    private fun id(
        json: JsonNode,
        field: String,
    ) = json.text(field)?.replace("-", "")

    // The plugin sends some values as strings, depending on version and template.
    private fun bool(
        json: JsonNode,
        field: String,
    ) = json.text(field)?.lowercase()?.toBooleanStrictOrNull()

    private fun long(
        json: JsonNode,
        field: String,
    ) = json.text(field)?.toLongOrNull()

    private fun int(
        json: JsonNode,
        field: String,
    ) = json.text(field)?.toIntOrNull()
}

/** Plex's own webhooks (Plex Pass): `media.scrobble` is a finished play, `library.new` an addition. */
object PlexWebhook {
    fun parse(
        json: JsonNode,
        now: Instant,
    ): WebhookEvent {
        val event = json.text("event") ?: "unknown"
        val m = json.get("Metadata")
        val type = m.text("type")
        return when {
            event == "media.scrobble" && type in setOf(PlexServer.MOVIE, PlexServer.EPISODE) -> {
                WebhookEvent.Played(event, play(json, m!!, now))
            }

            event == "library.new" && type == PlexServer.EPISODE -> {
                WebhookEvent.Added(event, null, m.text("grandparentRatingKey"))
            }

            event == "library.new" && type in setOf(PlexServer.MOVIE, PlexServer.SHOW) -> {
                WebhookEvent.Added(
                    event,
                    LibraryEntry(m.text("ratingKey")!!, type == PlexServer.SHOW, PlexServer.guids(m), now),
                    null,
                )
            }

            else -> {
                WebhookEvent.Ignored(event)
            }
        }
    }

    private fun play(
        json: JsonNode,
        m: JsonNode,
        now: Instant,
    ): RawPlay {
        val episode = m.text("type") == PlexServer.EPISODE
        return RawPlay(
            serverUserId =
                json
                    .get("Account")
                    ?.get("id")
                    ?.asLong()
                    ?.toString()
                    .orEmpty(),
            serverItemId = m.text("ratingKey").orEmpty(),
            episode = episode,
            ids = PlexServer.guids(m),
            showServerId = m.text("grandparentRatingKey").takeIf { episode },
            season = m.get("parentIndex")?.asInt(),
            number = m.get("index")?.asInt(),
            playedAt = now,
            finished = true,
        )
    }
}
