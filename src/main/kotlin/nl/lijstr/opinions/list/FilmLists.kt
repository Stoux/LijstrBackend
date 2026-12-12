package nl.lijstr.opinions.list

import com.fasterxml.jackson.annotation.JsonInclude
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ProviderRef
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.ReviewerPins
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserRef
import nl.lijstr.integrations.ServerCopy
import nl.lijstr.integrations.ServerLibrary
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Filled
import nl.lijstr.opinions.calculation.OpenBuckets
import nl.lijstr.opinions.calculation.OpenTitle
import nl.lijstr.opinions.calculation.Outstanding
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.langFor
import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.watching.Watches
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

@JsonInclude(JsonInclude.Include.NON_NULL)
data class FilmRow(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val runtime: Int?,
    val imdb: Double?,
    val imdbVotes: Int?,
    val mc: Int?,
    val genres: List<Int>,
    val providers: List<Int>,
    val people: List<Long>,
    val addedAt: LocalDate,
    val addedBy: Long?,
    val groupAvg: Double?,
    val groupN: Int,
    val comments: Int,
    val ops: List<Op>,
    /** Newest day of: added, anyone's answer, score, review or comment. The default sort (newest first). */
    val activity: LocalDate,
)

/** The shared part of the Films list: the same for every member, cached per version. */
data class FilmSnapshot(
    val groupId: Long,
    val version: String,
    val members: List<UserRef>,
    val people: Map<Long, String>,
    val genres: Map<Int, String>,
    val providers: Map<Int, ProviderRef>,
    val rows: List<FilmRow>,
)

data class OpenCounts(
    val todo: Int,
    val forYou: Int,
    val noScore: Int,
    val notSeen: Int,
)

/** The viewer's own part: small, never cached. */
data class FilmOverlay(
    val version: String,
    /** Your op per title id. */
    val mine: Map<Long, Op>,
    /** "Op server": per title id, the media servers you may use that have it. */
    val servers: Map<Long, List<ServerCopy>>,
    val pins: List<Long>,
    val open: OpenCounts,
    val filled: Filled,
)

data class SnapshotView(
    val etag: String,
    val snapshot: () -> FilmSnapshot,
)

/** The Films list of a group as one snapshot plus a per-user overlay (m3-films.md "Contract"). */
@Service
class FilmLists(
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val catalog: Catalog,
    private val users: UserDirectory,
    private val versions: ContentVersions,
    private val pins: ReviewerPins,
    private val watches: Watches,
    private val servers: ServerLibrary,
) {
    private val cache: Cache<String, FilmSnapshot> = Caffeine.newBuilder().maximumSize(CACHED).build()

    /** The ETag is known before the (possibly cached) snapshot gets built, so a 304 costs nothing. */
    fun snapshot(
        group: ViewedGroup,
        lang: Lang,
    ): SnapshotView {
        val version = versions.of(group.ref.id)
        val key = "films-${group.ref.id}-$version-${if (group.member) "m" else "p"}-${lang.code}"
        return SnapshotView(key) { cache.get(key) { build(group, version, lang) } }
    }

    /**
     * The [n] most recently active rows (the default sort), for a first paint before the full
     * snapshot: cut from the cached snapshot when there is one, else built for just those titles.
     */
    fun head(
        group: ViewedGroup,
        lang: Lang,
        n: Int,
    ): FilmSnapshot {
        val version = versions.of(group.ref.id)
        val key = "films-${group.ref.id}-$version-${if (group.member) "m" else "p"}-${lang.code}"
        val full = cache.getIfPresent(key) ?: build(group, version, lang, n)
        return full.copy(rows = full.rows.sortedWith(ACTIVITY_ORDER).take(n))
    }

    fun overlay(
        group: ViewedGroup,
        viewer: Long,
    ): FilmOverlay {
        val titles = open(group, viewer)
        val mine =
            opinions
                .read(titles.map { it.titleId }, listOf(viewer), membersOnly = true)
                .ops
                .mapNotNull { (id, ops) -> ops.firstOrNull()?.let { id to it } }
                .toMap()
        val buckets = Outstanding.buckets(titles)
        return FilmOverlay(
            version = versions.of(group.ref.id),
            mine = mine,
            servers = servers.serverAvailability(titles.map { it.titleId }, viewer),
            pins = pins.of(viewer),
            open = OpenCounts(buckets.todo.size, buckets.forYou.size, buckets.noScore.size, buckets.notSeen.size),
            filled = Outstanding.filled(titles),
        )
    }

    fun outstanding(
        group: ViewedGroup,
        viewer: Long,
    ): Pair<OpenBuckets, Map<Long, Long?>> {
        val suggested = watches.openSuggestions(viewer)
        return Outstanding.buckets(open(group, viewer, suggested.keys)) to suggested
    }

    /** Every title on the list as Openstaand sees it for [viewer]. */
    private fun open(
        group: ViewedGroup,
        viewer: Long,
        suggested: Set<Long> = watches.openSuggestions(viewer).keys,
    ): List<OpenTitle> {
        // The (cached) snapshot already knows which titles on the list are films.
        val titleIds = snapshot(group, users.langFor(viewer)).snapshot().rows.map { it.id }
        val others = visibility.visibleOwners(viewer, ContentKind.MOVIES, group.ref.id) - viewer
        val read = opinions.read(titleIds, others + viewer, membersOnly = group.member).ops
        return titleIds.map { id ->
            val ops = read[id].orEmpty()
            val mine = ops.firstOrNull { it.u == viewer }
            val theirs = ops.filter { it.u != viewer }
            OpenTitle(
                titleId = id,
                mine = mine?.a ?: Answer.NONE,
                wantToSee = mine?.w == true,
                hasScore = mine?.s != null,
                noScoreOk = mine?.noScoreOk == true,
                seenBy = theirs.count { it.a == Answer.YES },
                groupAverage = Scores.average(ops.mapNotNull { it.s })?.value,
                suggested = id in suggested,
            )
        }
    }

    private fun build(
        group: ViewedGroup,
        version: String,
        lang: Lang,
        head: Int? = null,
    ): FilmSnapshot {
        val listed = groupLists.titles(group.ref.id)
        val owners = visibility.sharedOwners(ContentKind.MOVIES, group.ref.id, group.member)
        // A head takes the most recently active; shows share the group list, so keep a margin of candidates.
        val all =
            head?.let { n ->
                val active = opinions.lastActivity(listed.map { it.titleId }, owners, group.member)
                listed
                    .sortedByDescending { maxOf(day(it.addedAt), active[it.titleId] ?: LocalDate.MIN) }
                    .take(n * HEAD_MARGIN)
            } ?: listed
        val listMeta = catalog.listMeta(all.map { it.titleId }, lang)
        val meta = listMeta.titles.filterValues { it.kind == TitleKind.MOVIE }
        val entries = all.filter { it.titleId in meta }
        val read = opinions.read(meta.keys, owners, membersOnly = group.member)
        val rows =
            entries.mapNotNull { entry ->
                val film = meta[entry.titleId] ?: return@mapNotNull null
                val ops = read.ops[film.id].orEmpty().map { it.copy(noScoreOk = null) }
                val avg = Scores.average(ops.mapNotNull { it.s })
                val added = day(entry.addedAt)
                val activity = (listOfNotNull(added, read.commented[film.id]) + ops.mapNotNull { it.d }).max()
                FilmRow(
                    film.id,
                    film.title,
                    film.subtitle,
                    film.year,
                    film.poster,
                    film.runtime,
                    film.imdb?.toDouble(),
                    film.imdbVotes,
                    film.mc,
                    film.genres,
                    film.providers,
                    film.people,
                    added,
                    entry.addedBy,
                    avg?.value,
                    avg?.n ?: 0,
                    read.comments[film.id] ?: 0,
                    ops,
                    activity,
                )
            }
        return FilmSnapshot(
            groupId = group.ref.id,
            version = version,
            members = users.refs(visibility.listedMembers(group.ref.id, group.member)),
            people = listMeta.people,
            genres = listMeta.genres,
            providers = listMeta.providers,
            rows = rows,
        )
    }

    private fun day(at: OffsetDateTime): LocalDate = at.atZoneSameInstant(AMSTERDAM).toLocalDate()

    private companion object {
        const val CACHED = 32L
        const val HEAD_MARGIN = 3
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")

        /** The default sort: most recent activity, then most recently added, then id. */
        val ACTIVITY_ORDER =
            compareByDescending<FilmRow> { it.activity }.thenByDescending { it.addedAt }.thenByDescending { it.id }
    }
}
