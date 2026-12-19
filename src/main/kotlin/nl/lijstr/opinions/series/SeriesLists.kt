package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.NetworkRef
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
import nl.lijstr.opinions.calculation.ScoreKind
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Tier
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/** One main season in a season bar: seen %, score and how it came about, vague state. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class Bar(
    val n: Int,
    val p: Int,
    val s: Double?,
    /** 0 none, 1 explicit, 2 calculated, 3 tentative, 4 thumbs. */
    val k: Int,
    /** some or unsure when entered vaguely. */
    val v: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SeriesOp(
    val u: Long,
    val a: Answer,
    val w: Boolean?,
    /** Series score: explicit, else the mean of the season scores. */
    val s: Double?,
    val sx: Boolean?,
    val r: Boolean?,
    /** How many of their season reviews the viewer may read; absent = none. */
    val sr: Int?,
    val d: LocalDate?,
    /** Progress text, see `Progress.text`. */
    val t: String?,
    val pct: Int,
    /** Episodes seen; "X is N verder" is the difference. */
    val seen: Int,
    val tier: Tier,
    val st: ShowStatus?,
    val bars: List<Bar>,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class NextAir(
    val s: Int,
    val e: Int,
    val at: LocalDate?,
    /** Exact moment when TVmaze knows it. */
    val airAt: OffsetDateTime?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ShowRow(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val imdb: Double?,
    /** returning, ended or canceled. */
    val status: String?,
    val genres: List<Int>,
    /** Network ids, main one first; names in the snapshot's `networks`. */
    val networks: List<Int>,
    val seasons: Int,
    val nextAir: NextAir?,
    /** On the group list; false = only here because a member tracks it. */
    val listed: Boolean,
    val addedAt: LocalDate?,
    val addedBy: Long?,
    val groupAvg: Double?,
    val groupN: Int,
    val comments: Int,
    val ops: List<SeriesOp>,
)

data class ShowSnapshot(
    val groupId: Long,
    val version: String,
    val members: List<UserRef>,
    val genres: Map<Int, String>,
    val networks: Map<Int, NetworkRef>,
    val rows: List<ShowRow>,
)

data class ShowOverlay(
    val version: String,
    /** Your op per title id. */
    val mine: Map<Long, SeriesOp>,
    /** "Op server": per title id, the media servers you may use that have it. */
    val servers: Map<Long, List<ServerCopy>>,
    val pins: List<Long>,
    /** Shows with an episode waiting in Up next. */
    val upNext: Int,
    /** Aired episodes you haven't seen of the shows you watch ("Achterstand"). */
    val behind: Int,
)

data class ShowSnapshotView(
    val etag: String,
    val snapshot: () -> ShowSnapshot,
)

/** The Series list of a group: one shared snapshot plus your own overlay (m4-series.md "Contract"). */
@Service
class SeriesLists(
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val catalog: Catalog,
    private val shows: ShowCatalogReads,
    private val schedule: SeriesSchedule,
    private val servers: ServerLibrary,
    private val progress: SeriesProgress,
    private val scoring: ShowScoring,
    private val opinions: GroupOpinionReads,
    private val users: UserDirectory,
    private val versions: ContentVersions,
    private val pins: ReviewerPins,
) {
    private val cache: Cache<String, ShowSnapshot> = Caffeine.newBuilder().maximumSize(CACHED).build()

    fun snapshot(
        group: ViewedGroup,
        lang: Lang,
    ): ShowSnapshotView {
        val version = versions.of(group.ref.id)
        val key = "shows-${group.ref.id}-$version-${if (group.member) "m" else "p"}-${lang.code}"
        return ShowSnapshotView(key) { cache.get(key) { build(group, version, lang) } }
    }

    fun overlay(
        group: ViewedGroup,
        viewer: Long,
        lang: Lang,
    ): ShowOverlay {
        val ids = snapshot(group, lang).snapshot().rows.map { it.id }
        val mine = ops(listOf(viewer), ids, membersOnly = true)
        val people = progress.of(listOf(viewer), ids).values.filter { it.progress.status == ShowStatus.WATCHING }
        return ShowOverlay(
            version = versions.of(group.ref.id),
            mine = mine.mapNotNull { (id, ops) -> ops.firstOrNull()?.let { id to it } }.toMap(),
            servers = servers.serverAvailability(ids, viewer),
            pins = pins.of(viewer),
            upNext = people.count { it.progress.next != null },
            behind = people.sumOf { it.progress.aired - it.progress.seen },
        )
    }

    private fun build(
        group: ViewedGroup,
        version: String,
        lang: Lang,
    ): ShowSnapshot {
        val owners = visibility.sharedOwners(ContentKind.SHOWS, group.ref.id, group.member)
        val entries = groupLists.titles(group.ref.id).associateBy { it.titleId }
        // Shows a visible member tracks show up too, also when nobody put them on the list.
        val tracked = schedule.tracked(owners).let { ids -> shows.skeletons(ids).filterValues { it.isNotEmpty() }.keys }
        val meta = catalog.listMeta(entries.keys + tracked, lang)
        val titles = meta.titles.filterValues { it.kind == TitleKind.SHOW && it.show != null }
        val ids = titles.keys
        val ops = ops(owners, ids, group.member)
        val comments = opinions.read(ids, owners, group.member).comments
        val rows =
            titles.values.map { film ->
                val show = requireNotNull(film.show)
                val entry = entries[film.id]
                val rowOps = ops[film.id].orEmpty()
                val avg = Scores.average(rowOps.mapNotNull { it.s })
                ShowRow(
                    film.id,
                    film.title,
                    film.subtitle,
                    film.year,
                    film.poster,
                    film.imdb?.toDouble(),
                    show.status,
                    film.genres,
                    show.networks,
                    show.seasons,
                    show.nextEpisode?.let { NextAir(it.season, it.number, it.airDate, it.airAt) },
                    entry != null,
                    entry?.addedAt?.atZoneSameInstant(AMSTERDAM)?.toLocalDate(),
                    entry?.addedBy,
                    avg?.value,
                    avg?.n ?: 0,
                    comments[film.id] ?: 0,
                    rowOps,
                )
            }
        return ShowSnapshot(
            group.ref.id,
            version,
            users.refs(visibility.listedMembers(group.ref.id, group.member)),
            meta.genres,
            meta.networks,
            rows,
        )
    }

    /** List ops per title for [userIds]: only people with anything on the show. */
    fun ops(
        userIds: Collection<Long>,
        titleIds: Collection<Long>,
        membersOnly: Boolean,
    ): Map<Long, List<SeriesOp>> {
        val people = progress.of(userIds, titleIds)
        val facts = progress.facts(titleIds)
        val scores = scoring.of(userIds, facts, progress.today())
        return people.values
            .filter { it.tracked || scores[it.userId to it.titleId]?.seriesRating != null }
            .groupBy { it.titleId }
            .mapValues { (_, list) ->
                list.sortedBy { it.userId }.map { op(it, scores.getValue(it.userId to it.titleId), membersOnly) }
            }
    }

    private fun op(
        person: PersonShow,
        scores: PersonScores,
        membersOnly: Boolean,
    ): SeriesOp {
        val rating = scores.seriesRating
        val vague = person.states.filter { it.vague }.associate { it.season to it.kind.code }
        val bars =
            scores.seasons.toSortedMap().map { (n, score) ->
                Bar(n, person.seasonPct[n] ?: 0, score.value, score.kind.ordinal, vague[n])
            }
        val activity = listOfNotNull(person.progress.lastAt, rating?.createdAt).maxOrNull()
        val readable = { r: RatingRecord -> r.review != null && (membersOnly || r.visibility == "public") }
        return SeriesOp(
            u = person.userId,
            a = person.answer,
            w = person.wantToSee.takeIf { it },
            s = scores.series.value,
            sx = (scores.series.kind == ScoreKind.EXPLICIT).takeIf { it },
            r = rating?.let(readable)?.takeIf { it },
            sr =
                scores.seasonRatings.values
                    .count(readable)
                    .takeIf { it > 0 },
            d = activity?.atZoneSameInstant(AMSTERDAM)?.toLocalDate(),
            t = person.progress.text,
            pct = person.progress.pct,
            seen = person.progress.seen,
            tier = person.progress.tier,
            st = person.progress.status,
            bars = bars,
        )
    }

    private companion object {
        const val CACHED = 32L
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
