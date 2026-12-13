package nl.lijstr.integrations.server

import tools.jackson.databind.JsonNode
import java.time.Instant

/**
 * Plex Media Server API with the server token (`X-Plex-Token`). Playback comes from the watch
 * history, which only holds scrobbled plays and needs no Plex Pass.
 */
class PlexServer(
    private val http: ServerHttp,
) : MediaServer {
    constructor(baseUrl: String, apiKey: String, policy: HostPolicy) :
        this(ServerHttp(baseUrl, mapOf("X-Plex-Token" to apiKey), policy))

    override fun test(): ServerInfo {
        val c = http.get("/").get("MediaContainer")
        return ServerInfo(c.text("machineIdentifier"), c.text("friendlyName") ?: "Plex", c.text("version"))
    }

    override fun users(): List<ServerUser> =
        http
            .get("/accounts")
            .get("MediaContainer")
            .items("Account")
            // id 0 is the server itself.
            .filter { (it.get("id")?.asLong() ?: 0) > 0 }
            .map { ServerUser(it.get("id").asLong().toString(), it.text("name") ?: it.get("id").asString()) }

    override fun library(): List<LibraryEntry> =
        http
            .get("/library/sections")
            .get("MediaContainer")
            .items("Directory")
            .filter { it.text("type") in setOf(MOVIE, SHOW) }
            .flatMap { section ->
                http
                    .get("/library/sections/${section.text("key")}/all", mapOf("includeGuids" to 1))
                    .get("MediaContainer")
                    .items("Metadata")
                    .mapNotNull { m ->
                        val key = m.text("ratingKey") ?: return@mapNotNull null
                        LibraryEntry(
                            key,
                            m.text("type") == SHOW,
                            guids(m),
                            m.get("addedAt")?.asLong()?.let(Instant::ofEpochSecond),
                        )
                    }
            }

    override fun playedSince(
        since: Instant,
        serverUserIds: Set<String>,
    ): List<RawPlay> {
        // Newest first and filtered here: the history filter syntax (`viewedAt>=`) varies between versions.
        val query =
            mapOf(
                "sort" to "viewedAt:desc",
                "X-Plex-Container-Start" to 0,
                "X-Plex-Container-Size" to POLL_LIMIT,
            )
        val history =
            http
                .get("/status/sessions/history/all", query)
                .get("MediaContainer")
                .items("Metadata")
                .filter { (it.get("viewedAt")?.asLong() ?: 0) > since.epochSecond }
                .filter { it.text("accountID") in serverUserIds && it.text("type") in setOf(MOVIE, EPISODE) }
                .reversed()
        val guidCache = mutableMapOf<String, ExternalIds>()
        return history.mapNotNull { h ->
            val key = h.text("ratingKey") ?: return@mapNotNull null
            val episode = h.text("type") == EPISODE
            RawPlay(
                serverUserId = h.text("accountID")!!,
                serverItemId = key,
                episode = episode,
                ids = guidCache.getOrPut(key) { metadataIds(key) },
                showIds =
                    if (episode) {
                        h
                            .text(
                                "grandparentRatingKey",
                            )?.let { guidCache.getOrPut(it) { metadataIds(it) } }
                    } else {
                        null
                    },
                showServerId = h.text("grandparentRatingKey").takeIf { episode },
                season = h.get("parentIndex")?.asInt(),
                number = h.get("index")?.asInt(),
                playedAt = Instant.ofEpochSecond(h.get("viewedAt")?.asLong() ?: return@mapNotNull null),
                finished = true,
            )
        }
    }

    override fun itemIds(serverItemId: String): ExternalIds = metadataIds(serverItemId)

    private fun metadataIds(ratingKey: String): ExternalIds =
        guids(
            http
                .get("/library/metadata/$ratingKey")
                .get("MediaContainer")
                .items("Metadata")
                .firstOrNull(),
        )

    companion object {
        const val MOVIE = "movie"
        const val SHOW = "show"
        const val EPISODE = "episode"
        private const val POLL_LIMIT = 200

        /** `Guid: [{id: "tmdb://406"}, {id: "imdb://tt0113247"}, {id: "tvdb://1"}]`. */
        fun guids(metadata: JsonNode?): ExternalIds {
            val all = metadata.items("Guid").mapNotNull { it.text("id") }

            fun of(scheme: String) = all.firstOrNull { it.startsWith("$scheme://") }?.substringAfter("://")
            return ExternalIds(of("tmdb")?.toLongOrNull(), of("imdb"), of("tvdb")?.toLongOrNull())
        }
    }
}
