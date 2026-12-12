package nl.lijstr.catalog.external.imdb

import com.sun.net.httpserver.HttpServer
import nl.lijstr.catalog.external.ExternalApiConfiguration
import nl.lijstr.catalog.external.ExternalApiException
import nl.lijstr.catalog.external.fixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.net.URI
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals

class ImdbDatasetsTest {
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val name =
                    exchange.requestURI.path
                        .removePrefix("/")
                        .removeSuffix(".gz")
                val body = runCatching { gzip(fixture("imdb/$name")) }.getOrNull()
                exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
                exchange.responseBody.use { out -> body?.let(out::write) }
            }
            start()
        }
    private val datasets =
        ImdbDatasets(URI("http://127.0.0.1:${server.address.port}"), ExternalApiConfiguration.httpClient())

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `streams ratings and skips broken rows`() {
        val ratings = mutableListOf<ImdbRating>()
        datasets.ratings { ratings += it }
        assertEquals(listOf("tt0113247", "tt6751668", "tt11280740"), ratings.map { it.imdbId })
        assertEquals(ImdbRating("tt0113247", BigDecimal("8.1"), 210345), ratings.first())
    }

    @Test
    fun `episodes of the asked shows only`() {
        val episodes = mutableListOf<ImdbEpisode>()
        datasets.episodes(setOf("tt11280740")) { episodes += it }
        assertEquals(3, episodes.size)
        assertEquals(ImdbEpisode("tt11650330", "tt11280740", 1, 2), episodes[1])
        assertEquals(ImdbEpisode("tt99999990", "tt11280740", null, null), episodes[2])
    }

    @Test
    fun `a failed download throws`() {
        val base = URI("http://127.0.0.1:${server.address.port}/missing")
        val broken = ImdbDatasets(base, ExternalApiConfiguration.httpClient())
        val error = assertThrows<ExternalApiException> { broken.ratings { } }
        assertEquals(404, error.status)
    }

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
}
