package nl.lijstr.integrations.server

/** Where Seerr sends a request: a Radarr / Sonarr server in Seerr with its profiles and folders. */
data class SeerrTarget(
    val serverId: Int,
    val name: String,
    val is4k: Boolean,
    val isDefault: Boolean,
    val profiles: List<SeerrOption>,
    val rootFolders: List<String>,
)

data class SeerrOption(
    val id: Int,
    val name: String,
)

/** The request defaults an owner picks per kind; null fields mean "Seerr's own default". */
data class SeerrDefaults(
    val serverId: Int? = null,
    val profileId: Int? = null,
    val rootFolder: String? = null,
    val is4k: Boolean = false,
)

data class SeerrRequest(
    val tmdbId: Long,
    val show: Boolean,
    /** Show seasons to request; empty = all. */
    val seasons: List<Int>,
    val seerrUserId: Int,
    val defaults: SeerrDefaults,
)

data class SeerrRequestResult(
    val id: Long?,
    /** Seerr's request status: 1 pending, 2 approved, 3 declined. */
    val status: Int?,
)

/** Seerr (the merged Overseerr / Jellyseerr) v1 API with an admin API key (`X-Api-Key`). */
class SeerrServer(
    private val http: ServerHttp,
) {
    constructor(baseUrl: String, apiKey: String, policy: HostPolicy) :
        this(ServerHttp(baseUrl, mapOf("X-Api-Key" to apiKey), policy))

    fun test(): ServerInfo {
        val status = http.get("/api/v1/status")
        // The status call is public; this one proves the key.
        http.get("/api/v1/user", mapOf("take" to 1))
        return ServerInfo(null, "Seerr", status.text("version"))
    }

    fun users(): List<ServerUser> =
        http.get("/api/v1/user", mapOf("take" to USER_PAGE)).items("results").map { u ->
            val name =
                u.text("displayName") ?: u.text("username") ?: u.text("jellyfinUsername") ?: u.text("plexUsername")
                    ?: u.text("email")
            ServerUser(u.get("id").asInt().toString(), name ?: u.get("id").asString(), u.text("email"))
        }

    fun targets(show: Boolean): List<SeerrTarget> {
        val service = if (show) "sonarr" else "radarr"
        return http.get("/api/v1/service/$service").toList().map { s ->
            val id = s.get("id").asInt()
            val detail = http.get("/api/v1/service/$service/$id")
            SeerrTarget(
                serverId = id,
                name = s.text("name") ?: service,
                is4k = s.get("is4k")?.asBoolean() == true,
                isDefault = s.get("isDefault")?.asBoolean() == true,
                profiles =
                    detail
                        .items(
                            "profiles",
                        ).map { SeerrOption(it.get("id").asInt(), it.text("name").orEmpty()) },
                rootFolders = detail.items("rootFolders").mapNotNull { it.text("path") },
            )
        }
    }

    fun request(r: SeerrRequest): SeerrRequestResult {
        val body =
            buildMap {
                put("mediaType", if (r.show) "tv" else "movie")
                put("mediaId", r.tmdbId)
                put("userId", r.seerrUserId)
                put("is4k", r.defaults.is4k)
                if (r.show) put("seasons", r.seasons.ifEmpty { "all" })
                r.defaults.serverId?.let { put("serverId", it) }
                r.defaults.profileId?.let { put("profileId", it) }
                r.defaults.rootFolder?.let { put("rootFolder", it) }
            }
        val answer = http.post("/api/v1/request", body)
        return SeerrRequestResult(answer.get("id")?.asLong(), answer.get("status")?.asInt())
    }

    private companion object {
        const val USER_PAGE = 500
    }
}
