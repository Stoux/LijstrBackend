package nl.lijstr.opinions.search

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.groups.GroupLists
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.catalog.CatalogReads
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.opinions.list.Op
import nl.lijstr.opinions.taste.Taste
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LocalHit(
    val id: Long,
    val kind: String,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val imdb: Double?,
    /** Ids of your groups that have it on their list. */
    val onGroupLists: List<Long>,
    val mine: Op?,
    val expected: Double?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TmdbHit(
    val tmdbId: Long,
    val kind: String,
    val title: String,
    val year: Int?,
    val poster: String?,
)

data class SearchResult(
    val local: List<LocalHit>,
    /** TMDB fills in what we don't have yet; empty until the catalog search API lands. */
    val tmdb: List<TmdbHit>,
)

/** Search: our own catalog first (trigram on every stored title), TMDB for the rest. */
@RestController
@Tag(name = "films")
class SearchController(
    private val db: DSLContext,
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val catalog: CatalogReads,
    private val taste: Taste,
) {
    @GetMapping("/search")
    fun search(
        @RequestParam q: String,
        @RequestParam(required = false, defaultValue = "movie") kind: String,
    ): SearchResult {
        val viewer = currentUsers.require().id
        val query = q.trim()
        if (query.length < MIN_QUERY ||
            query.length > MAX_QUERY
        ) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Query 2-100 characters", "bad_query")
        }
        val ids = localIds(query, kind)
        val meta = catalog.films(ids, users.uiLang(viewer)).associateBy { it.id }
        val listed = groupLists.listing(ids, groups.groupsOf(viewer).map { it.id })
        val mine = opinions.read(ids, listOf(viewer), membersOnly = true).ops
        val expected = taste.expected(viewer, ids)
        val local =
            ids.mapNotNull { id ->
                meta[id]?.let {
                    LocalHit(
                        it.id,
                        kind,
                        it.title,
                        it.subtitle,
                        it.year,
                        it.poster,
                        it.imdb,
                        listed[id].orEmpty(),
                        mine[id]?.firstOrNull(),
                        expected[id],
                    )
                }
            }
        return SearchResult(local, emptyList())
    }

    /** Best matches first: any stored title (original, nl, en) that contains or resembles the query. */
    private fun localIds(
        query: String,
        kind: String,
    ): List<Long> {
        val similarity = DSL.greatest(similarity(TITLE.ORIGINAL_TITLE, query), similarity(TITLE_TEXT.TITLE, query))
        val pattern = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val matches =
            TITLE.ORIGINAL_TITLE
                .likeIgnoreCase(pattern)
                .or(TITLE_TEXT.TITLE.likeIgnoreCase(pattern))
                .or(DSL.condition("{0} % {1}", TITLE_TEXT.TITLE, query))
                .or(DSL.condition("{0} % {1}", TITLE.ORIGINAL_TITLE, query))
        val best = DSL.max(similarity).`as`("best")
        return db
            .select(TITLE.ID, best, TITLE.IMDB_VOTES)
            .from(TITLE)
            .leftJoin(TITLE_TEXT)
            .on(TITLE_TEXT.TITLE_ID.eq(TITLE.ID))
            .where(TITLE.KIND.eq(kind), matches)
            .groupBy(TITLE.ID, TITLE.IMDB_VOTES)
            .orderBy(best.desc(), TITLE.IMDB_VOTES.desc().nullsLast())
            .limit(LIMIT)
            .fetch(TITLE.ID)
    }

    private fun similarity(
        field: org.jooq.Field<String?>,
        query: String,
    ) = DSL.field("similarity({0}, {1})", Double::class.java, field, DSL.value(query))

    private companion object {
        const val MIN_QUERY = 2
        const val MAX_QUERY = 100
        const val LIMIT = 20
    }
}
