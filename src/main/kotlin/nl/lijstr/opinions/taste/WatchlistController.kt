package nl.lijstr.opinions.taste

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.opinions.catalog.CatalogReads
import nl.lijstr.opinions.catalog.ProviderInfo
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import org.jooq.DSLContext
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class WatchlistRow(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val runtime: Int?,
    val imdb: Double?,
    val genres: List<Int>,
    val providers: List<Int>,
    val since: OffsetDateTime,
    val expected: Double?,
)

data class Watchlist(
    val rows: List<WatchlistRow>,
    val genres: Map<Int, String>,
    val providers: Map<Int, ProviderInfo>,
)

@RestController
@Tag(name = "films")
class WatchlistController(
    private val db: DSLContext,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val catalog: CatalogReads,
    private val taste: Taste,
) {
    @GetMapping("/me/watchlist")
    @Operation(operationId = "getWatchlist", summary = "Wil zien, newest first, with Verwacht")
    fun watchlist(): Watchlist {
        val viewer = currentUsers.require().id
        val lang = users.uiLang(viewer)
        val since =
            db
                .select(TITLE_STATE.TITLE_ID, TITLE_STATE.UPDATED_AT)
                .from(TITLE_STATE)
                .where(TITLE_STATE.USER_ID.eq(viewer), TITLE_STATE.WANT_TO_SEE.isTrue)
                .fetchMap(TITLE_STATE.TITLE_ID, TITLE_STATE.UPDATED_AT)
        val expected = taste.expected(viewer, since.keys)
        val rows =
            catalog
                .films(since.keys, lang)
                .map {
                    WatchlistRow(
                        it.id,
                        it.title,
                        it.subtitle,
                        it.year,
                        it.poster,
                        it.runtime,
                        it.imdb,
                        it.genres,
                        it.providers,
                        since.getValue(it.id),
                        expected[it.id],
                    )
                }.sortedByDescending { it.since }
        return Watchlist(
            rows,
            catalog.genreNames(rows.flatMap { it.genres }.toSet(), lang),
            catalog.providers(rows.flatMap { it.providers }.toSet()),
        )
    }
}
