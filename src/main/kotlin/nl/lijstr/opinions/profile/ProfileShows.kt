package nl.lijstr.opinions.profile

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.series.SeriesLists
import nl.lijstr.opinions.series.SeriesOp
import nl.lijstr.opinions.series.SeriesSchedule
import nl.lijstr.opinions.series.ShowCatalogReads
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.WatchPrecision
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Tier
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProfileShowStats(
    val shows: Int,
    val watching: Int,
    val finished: Int,
    /** Episodes seen across these shows. */
    val episodes: Int,
    val avg: Double?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProfileShow(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val op: SeriesOp,
    /** The series review text when the viewer may read it. */
    val review: String?,
    val spoiler: Boolean?,
    /** On none of the shared groups' lists: only in the owner's own profile. */
    val ownOnly: Boolean = false,
)

data class ProfileShowsView(
    val user: ProfileUser,
    val stats: ProfileShowStats,
    val shows: List<ProfileShow>,
    /** Dated episode watches on these shows, newest first. */
    val diary: List<EpisodeDiaryEntry>,
)

data class EpisodeDiaryEntry(
    /** The show. */
    val id: Long,
    val episodeId: Long,
    val s: Int,
    val e: Int,
    val at: OffsetDateTime,
    val precision: WatchPrecision,
    val rewatch: Boolean,
)

/** Someone's series as the viewer may see them; same rules as profile films. */
@RestController
@Tag(name = "series")
class ProfileShows(
    private val currentUsers: CurrentUsers,
    private val users: UserDirectory,
    private val profiles: ProfileSupport,
    private val shows: ShowCatalogReads,
    private val groupLists: GroupLists,
    private val catalog: Catalog,
    private val lists: SeriesLists,
    private val schedule: SeriesSchedule,
    private val watches: EpisodeWatches,
) {
    @GetMapping("/users/{username}/shows")
    @Operation(operationId = "getProfileShows")
    fun shows(
        @PathVariable username: String,
    ): ProfileShowsView {
        val viewer = currentUsers.current()?.id
        val access = profiles.access(viewer, username, ContentKind.SHOWS)
        val onLists = access.shared.flatMap { g -> groupLists.titles(g.id).map { it.titleId } }.toSet()
        // Tracked shows are on the group Series lists too, so they show here for everyone who may look.
        // Group lists are mostly films: keep the shows before asking for list meta.
        val ids = shows.skeletons(schedule.candidates(access.owner) + onLists).keys
        val meta =
            catalog
                .listMeta(ids, users.langFor(viewer))
                .titles
                .filterValues { it.kind == TitleKind.SHOW }
        val ops = lists.ops(listOf(access.owner), meta.keys, access.member).mapValues { it.value.single() }
        val reviews = profiles.reviews(access, ops.keys)
        val rows =
            ops
                .mapNotNull { (id, op) ->
                    meta[id]?.let {
                        ProfileShow(
                            it.id,
                            it.title,
                            it.subtitle,
                            it.year,
                            it.poster,
                            op,
                            reviews[id]?.text,
                            reviews[id]?.spoiler,
                            id !in onLists,
                        )
                    }
                }.sortedWith(compareByDescending<ProfileShow> { it.op.d }.thenBy { it.title })
        return ProfileShowsView(
            profiles.header(access, null),
            ProfileShowStats(
                shows = rows.size,
                watching = rows.count { it.op.st == ShowStatus.WATCHING },
                finished = rows.count { it.op.tier == Tier.DONE },
                episodes = rows.sumOf { it.op.seen },
                avg = Scores.average(rows.mapNotNull { it.op.s })?.value,
            ),
            rows,
            diary(access.owner, rows.map { it.id }),
        )
    }

    // "Keek S2E3": numbers in the show's effective order; episodes an episode group leaves out drop.
    private fun diary(
        owner: Long,
        titleIds: List<Long>,
    ): List<EpisodeDiaryEntry> {
        val numbers =
            shows
                .skeletons(titleIds)
                .values
                .flatten()
                .associateBy { it.id }
        return watches.diary(owner, titleIds).mapNotNull { w ->
            numbers[w.episodeId]?.let {
                EpisodeDiaryEntry(
                    w.titleId,
                    w.episodeId,
                    it.season,
                    it.number,
                    w.at,
                    w.precision,
                    w.runId != null,
                )
            }
        }
    }
}
