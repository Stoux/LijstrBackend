package nl.lijstr.catalog.external.tvmaze

import nl.lijstr.catalog.external.ExternalApi
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** TVmaze (no key, CC BY-SA): air dates for airing and upcoming shows only. */
class TvmazeClient(
    private val api: ExternalApi,
) {
    fun lookupByImdb(imdbId: String): TvmazeShow? = lookup("imdb", imdbId)

    fun lookupByTvdb(tvdbId: Long): TvmazeShow? = lookup("thetvdb", tvdbId)

    fun episodes(showId: Long): List<TvmazeEpisode> =
        api
            .get<List<TvmazeEpisode>> { it.path("/shows/{id}/episodes").queryParam("specials", 1).build(showId) }
            .orEmpty()

    /** TVmaze show id to last update (epoch seconds) for shows changed in the last day. */
    fun updatedToday(): Map<Long, Long> =
        api.get<Map<Long, Long>> { it.path("/updates/shows").queryParam("since", "day").build() }.orEmpty()

    // A hit answers with a redirect to the show, which the HTTP client follows.
    private fun lookup(
        source: String,
        id: Any,
    ): TvmazeShow? = api.get { it.path("/lookup/shows").queryParam(source, id).build() }
}

data class TvmazeShow(
    val id: Long,
    val name: String,
    val status: String? = null,
    val externals: TvmazeExternals = TvmazeExternals(),
    val network: TvmazeChannel? = null,
    val webChannel: TvmazeChannel? = null,
)

data class TvmazeExternals(
    val imdb: String? = null,
    val thetvdb: Long? = null,
)

data class TvmazeChannel(
    val id: Long,
    val name: String,
)

data class TvmazeEpisode(
    val id: Long,
    val season: Int,
    /** Null for specials. */
    val number: Int? = null,
    val type: String? = null,
    val airdate: String? = null,
    val airtime: String? = null,
    val airstamp: String? = null,
) {
    /**
     * When it lands in NL. Broadcasts have a real time: the Amsterdam date of the airstamp. Streaming
     * drops have no time (the airstamp is a 12:00 UTC placeholder), so the advertised date as is.
     */
    fun airing(): TvmazeAiring? {
        val stamp = airstamp?.takeIf { it.isNotBlank() }?.let { OffsetDateTime.parse(it).toInstant() }
        val date = airdate?.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
        return when {
            stamp != null && !airtime.isNullOrBlank() -> TvmazeAiring(stamp.atZone(AMSTERDAM).toLocalDate(), stamp)
            date != null -> TvmazeAiring(date, null)
            else -> null
        }
    }

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}

data class TvmazeAiring(
    val date: LocalDate,
    val instant: Instant?,
)
