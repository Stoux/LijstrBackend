package nl.lijstr.integrations.server

import tools.jackson.databind.JsonNode
import java.time.Instant

/** Jellyfin 10.10+ REST API with an API key. Not `X-Emby-Token`: Jellyfin 12 refuses that one. */
class JellyfinServer(
    private val http: ServerHttp,
) : MediaServer {
    constructor(baseUrl: String, apiKey: String, policy: HostPolicy) :
        this(ServerHttp(baseUrl, mapOf("Authorization" to "MediaBrowser Token=\"$apiKey\""), policy))

    override fun test(): ServerInfo {
        val info = http.get("/System/Info")
        return ServerInfo(info.text("Id"), info.text("ServerName") ?: "Jellyfin", info.text("Version"))
    }

    override fun users(): List<ServerUser> =
        http.get("/Users").toList().mapNotNull { u -> u.text("Id")?.let { ServerUser(it, u.text("Name") ?: it) } }

    override fun library(): List<LibraryEntry> =
        pages(
            "/Items",
            mapOf(
                "Recursive" to true,
                "IncludeItemTypes" to "Movie,Series",
                "Fields" to "ProviderIds,DateCreated",
            ),
        ).mapNotNull { item ->
            val id = item.text("Id") ?: return@mapNotNull null
            LibraryEntry(id, item.text("Type") == SERIES, ids(item), item.text("DateCreated")?.let(::instant))
        }

    override fun playedSince(
        since: Instant,
        serverUserIds: Set<String>,
    ): List<RawPlay> =
        serverUserIds
            .flatMap { user ->
                val query =
                    mapOf(
                        "userId" to user,
                        "Recursive" to true,
                        "IncludeItemTypes" to "Movie,Episode",
                        "Filters" to "IsPlayed",
                        "SortBy" to "DatePlayed",
                        "SortOrder" to "Descending",
                        "Fields" to "ProviderIds",
                        "Limit" to POLL_LIMIT,
                    )
                http
                    .get("/Items", query)
                    .items("Items")
                    .mapNotNull { play(user, it) }
                    .takeWhile { it.playedAt.isAfter(since) }
            }.let(::withShowIds)
            .sortedBy { it.playedAt }

    override fun itemIds(serverItemId: String): ExternalIds =
        ids(http.get("/Items", mapOf("Ids" to serverItemId, "Fields" to "ProviderIds")).items("Items").firstOrNull())

    private fun play(
        user: String,
        item: JsonNode,
    ): RawPlay? {
        val playedAt = item.get("UserData").text("LastPlayedDate")?.let(::instant)
        val id = item.text("Id")
        if (playedAt == null || id == null) return null
        val episode = item.text("Type") == EPISODE
        return RawPlay(
            serverUserId = user,
            serverItemId = id,
            episode = episode,
            ids = ids(item),
            showServerId = item.text("SeriesId").takeIf { episode },
            season = item.get("ParentIndexNumber")?.asInt(),
            number = item.get("IndexNumber")?.asInt(),
            lastNumber = item.get("IndexNumberEnd")?.asInt(),
            playedAt = playedAt,
            finished = true,
        )
    }

    /** One lookup for all shows these episodes belong to. */
    private fun withShowIds(plays: List<RawPlay>): List<RawPlay> {
        val missing = plays.filter { it.episode && it.showIds == null }.mapNotNull { it.showServerId }.toSet()
        if (missing.isEmpty()) return plays
        val shows =
            http
                .get("/Items", mapOf("Ids" to missing.joinToString(","), "Fields" to "ProviderIds"))
                .items("Items")
                .associate { it.text("Id") to ids(it) }
        return plays.map { p -> if (p.episode && p.showIds == null) p.copy(showIds = shows[p.showServerId]) else p }
    }

    private fun pages(
        path: String,
        query: Map<String, Any>,
    ): List<JsonNode> {
        val all = mutableListOf<JsonNode>()
        do {
            val page = http.get(path, query + mapOf("StartIndex" to all.size, "Limit" to PAGE))
            val items = page.items("Items")
            all += items
        } while (items.size == PAGE)
        return all
    }

    companion object {
        private const val SERIES = "Series"
        private const val EPISODE = "Episode"
        private const val PAGE = 500
        private const val POLL_LIMIT = 100

        fun ids(item: JsonNode?): ExternalIds {
            val p = item?.get("ProviderIds")
            return ExternalIds(p.text("Tmdb")?.toLongOrNull(), p.text("Imdb"), p.text("Tvdb")?.toLongOrNull())
        }

        fun instant(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()
    }
}
