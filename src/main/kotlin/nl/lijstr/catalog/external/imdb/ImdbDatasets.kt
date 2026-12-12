package nl.lijstr.catalog.external.imdb

import nl.lijstr.catalog.external.ExternalApiException
import java.io.InputStream
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.zip.GZIPInputStream

/**
 * IMDb's daily datasets (https://datasets.imdbws.com), streamed: `title.ratings` (~1.6M rows) and
 * `title.episode` (~9M rows) never sit in memory whole.
 */
class ImdbDatasets(
    private val baseUrl: URI,
    private val http: HttpClient,
) {
    fun ratings(consumer: (ImdbRating) -> Unit) = download(RATINGS) { ImdbTsv.ratings(it, consumer) }

    /** Episodes of the given shows only (by the show's IMDb id). */
    fun episodes(
        showImdbIds: Set<String>,
        consumer: (ImdbEpisode) -> Unit,
    ) = download(EPISODES) { ImdbTsv.episodes(it, showImdbIds, consumer) }

    private fun download(
        file: String,
        read: (InputStream) -> Unit,
    ) {
        val request = HttpRequest.newBuilder(URI("${baseUrl.toString().trimEnd('/')}/$file")).GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            if (response.statusCode() != HTTP_OK) throw ExternalApiException("imdb", response.statusCode())
            GZIPInputStream(body, BUFFER).use(read)
        }
    }

    private companion object {
        const val RATINGS = "title.ratings.tsv.gz"
        const val EPISODES = "title.episode.tsv.gz"
        const val HTTP_OK = 200
        const val BUFFER = 64 * 1024
    }
}

data class ImdbRating(
    val imdbId: String,
    val rating: BigDecimal,
    val votes: Int,
)

data class ImdbEpisode(
    val imdbId: String,
    val showImdbId: String,
    val season: Int?,
    val episode: Int?,
)

/** Parsers for the plain TSV (header row, `\N` for null). */
object ImdbTsv {
    private const val NULL = "\\N"
    private const val RATING_COLUMNS = 3
    private const val EPISODE_COLUMNS = 4

    fun ratings(
        input: InputStream,
        consumer: (ImdbRating) -> Unit,
    ) = rows(input, RATING_COLUMNS) { cols ->
        val votes = cols[2].toIntOrNull()
        val rating = cols[1].toBigDecimalOrNull()
        if (votes != null && rating != null) consumer(ImdbRating(cols[0], rating, votes))
    }

    fun episodes(
        input: InputStream,
        showImdbIds: Set<String>,
        consumer: (ImdbEpisode) -> Unit,
    ) = rows(input, EPISODE_COLUMNS) { cols ->
        val (id, show, season, episode) = cols
        if (show in showImdbIds) consumer(ImdbEpisode(id, show, season.intOrNull(), episode.intOrNull()))
    }

    private fun String.intOrNull() = takeUnless { it == NULL }?.toIntOrNull()

    private fun rows(
        input: InputStream,
        columns: Int,
        row: (List<String>) -> Unit,
    ) {
        input.bufferedReader().useLines { lines ->
            lines.drop(1).forEach { line ->
                val cols = line.split('\t')
                if (cols.size >= columns) row(cols)
            }
        }
    }
}
