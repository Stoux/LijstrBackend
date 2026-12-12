package nl.lijstr.catalog.external

import nl.lijstr.catalog.external.imdb.ImdbDatasets
import nl.lijstr.catalog.external.mdblist.MdbListClient
import nl.lijstr.catalog.external.tmdb.TmdbClient
import nl.lijstr.catalog.external.tvmaze.TvmazeClient
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

@ConfigurationProperties("lijstr.external")
data class ExternalApiProperties(
    val tmdb: Tmdb = Tmdb(),
    val mdblist: MdbList = MdbList(),
    val tvmaze: Tvmaze = Tvmaze(),
    val imdb: Imdb = Imdb(),
) {
    data class Tmdb(
        val apiKey: String = "",
        val baseUrl: URI = URI("https://api.themoviedb.org/3"),
        val requestsPerSecond: Double = 35.0,
    )

    /** Free tier: 1,000 requests a day, at most 1,000 reads per 5 minutes. */
    data class MdbList(
        val apiKey: String = "",
        val baseUrl: URI = URI("https://api.mdblist.com"),
        val requestsPerSecond: Double = 2.0,
        val dailyBudget: Int = 200,
    )

    /** At least 20 calls per 10 seconds per IP. */
    data class Tvmaze(
        val baseUrl: URI = URI("https://api.tvmaze.com"),
        val requestsPerSecond: Double = 1.5,
    )

    data class Imdb(
        val baseUrl: URI = URI("https://datasets.imdbws.com"),
    )
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExternalApiProperties::class)
class ExternalApiConfiguration {
    @Bean
    fun tmdbClient(properties: ExternalApiProperties): TmdbClient {
        val tmdb = properties.tmdb
        val api = ExternalApi("tmdb", restClient(tmdb.baseUrl), snakeCaseMapper(), RateLimiter(tmdb.requestsPerSecond))
        return TmdbClient(api, tmdb.apiKey)
    }

    @Bean
    fun mdbListClient(properties: ExternalApiProperties): MdbListClient {
        val mdb = properties.mdblist
        val api = ExternalApi("mdblist", restClient(mdb.baseUrl), snakeCaseMapper(), RateLimiter(mdb.requestsPerSecond))
        return MdbListClient(api, mdb.apiKey, mdb.dailyBudget)
    }

    @Bean
    fun tvmazeClient(properties: ExternalApiProperties): TvmazeClient {
        val tvmaze = properties.tvmaze
        val limiter = RateLimiter(tvmaze.requestsPerSecond)
        return TvmazeClient(ExternalApi("tvmaze", restClient(tvmaze.baseUrl), plainMapper(), limiter))
    }

    @Bean
    fun imdbDatasets(properties: ExternalApiProperties) = ImdbDatasets(properties.imdb.baseUrl, httpClient())

    companion object {
        private val CONNECT_TIMEOUT = Duration.ofSeconds(10)
        private val READ_TIMEOUT = Duration.ofSeconds(30)

        fun httpClient(): HttpClient =
            HttpClient
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build()

        fun restClient(baseUrl: URI): RestClient = restClientBuilder(baseUrl).build()

        fun restClientBuilder(baseUrl: URI): RestClient.Builder =
            RestClient
                .builder()
                .baseUrl(baseUrl.toString())
                .requestFactory(JdkClientHttpRequestFactory(httpClient()).apply { setReadTimeout(READ_TIMEOUT) })

        fun snakeCaseMapper(): ObjectMapper =
            jacksonMapperBuilder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .build()

        fun plainMapper(): ObjectMapper =
            jacksonMapperBuilder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .build()
    }
}
