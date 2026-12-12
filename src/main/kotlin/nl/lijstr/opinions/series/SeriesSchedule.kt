package nl.lijstr.opinions.series

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonValue
import io.swagger.v3.oas.annotations.media.Schema
import nl.lijstr.catalog.Airing
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.ShowCatalog
import nl.lijstr.identity.ReviewerPins
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.watching.EpisodeWatches
import nl.lijstr.watching.calculation.Progresses
import nl.lijstr.watching.calculation.ShowStatus
import nl.lijstr.watching.calculation.Viewing
import org.jooq.DSLContext
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ShowCard(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val poster: String?,
    /** Up next only. */
    val backdrop: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class EpisodeBrief(
    val id: Long,
    val s: Int,
    val e: Int,
    val name: String?,
    val airDate: LocalDate?,
    val airAt: OffsetDateTime?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UpNextItem(
    val show: ShowCard,
    val ep: EpisodeBrief,
    /** The rewatch run this belongs to ("↻ rewatch"). */
    val run: Long?,
    /** Aired episodes still to see. */
    val behind: Int,
    val lastAt: OffsetDateTime?,
)

@Schema(enumAsRef = true)
enum class Layer(
    @get:JsonValue val code: String,
) {
    /** Shows you watch. */
    WATCHING("watching"),

    /** Premieres of shows on your Wil zien. */
    WISH("wish"),

    /** New seasons of shows you stopped or archived. */
    RETURNING("returning"),

    /** What your reviewers watch. */
    REVIEWERS("reviewers"),
    ;

    companion object {
        fun of(code: String): Layer? = entries.firstOrNull { it.code == code }
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CalendarItem(
    val date: LocalDate,
    /** Exact time when TVmaze knows it; else the item is all-day. */
    val at: OffsetDateTime?,
    /** episode; premiere for a season's first episode; release for a film on your Wil zien (layer wish, no ep). */
    val kind: String,
    val layer: Layer,
    /** The show, or the film for a release. */
    val show: ShowCard,
    val ep: EpisodeBrief?,
    val seen: Boolean,
)

data class Calendar(
    val items: List<CalendarItem>,
    /** Aired episodes you haven't seen of the shows you watch ("Achterstand"). */
    val backlog: Int,
)

/** Up next and the calendar, both from progress (calculations.md §6, OPEN-QUESTIONS §22). */
@Service
class SeriesSchedule(
    private val db: DSLContext,
    private val shows: ShowCatalogReads,
    private val showCatalog: ShowCatalog,
    private val catalog: Catalog,
    private val progress: SeriesProgress,
    private val watches: EpisodeWatches,
    private val pins: ReviewerPins,
    private val groups: UserGroupsLookup,
) {
    fun upNext(
        userId: Long,
        lang: Lang,
    ): List<UpNextItem> {
        val titles = candidates(userId)
        val people = progress.of(listOf(userId), titles)
        val facts = progress.facts(titles)
        val runs = watches.activeRuns(listOf(userId), titles)
        val today = progress.today()
        val firstRun =
            people.values.filter { it.progress.status == ShowStatus.WATCHING && it.progress.next != null }.map {
                Triple(it.titleId, requireNotNull(it.progress.next).id, null as Long?) to it
            }
        val rewatches =
            runs.mapNotNull { (key, run) ->
                val person = people[key] ?: return@mapNotNull null
                val runWatches = watches.ofRun(run.id)
                val viewing =
                    Viewing(
                        runWatches.episodes,
                        statusSet = ShowStatus.WATCHING,
                        lastAt = runWatches.lastAt,
                        includeSpecials = person.viewing.includeSpecials,
                    )
                val runProgress = Progresses.of(facts.getValue(key.second), viewing, today)
                runProgress.next?.let {
                    Triple(key.second, it.id, run.id as Long?) to
                        person.copy(progress = runProgress)
                }
            }
        val items = firstRun + rewatches
        val cards = cards(items.map { it.first.first }, lang, withBackdrop = true)
        val names = catalog.episodeRefs(items.map { it.first.second })
        val airDates = facts.values.flatMap { it.episodes }.associate { it.id to it.airDate }
        return items
            .mapNotNull { (key, person) ->
                val next = person.progress.next ?: return@mapNotNull null
                val card = cards[key.first] ?: return@mapNotNull null
                UpNextItem(
                    card,
                    EpisodeBrief(next.id, next.s, next.e, names[next.id]?.name, airDates[next.id], null),
                    key.third,
                    person.progress.aired - person.progress.seen,
                    person.progress.lastAt,
                )
            }.sortedWith(compareByDescending<UpNextItem> { it.lastAt }.thenBy { it.show.title })
    }

    fun calendar(
        userId: Long,
        from: LocalDate,
        to: LocalDate,
        layers: Set<Layer>,
        specials: Boolean,
        lang: Lang,
    ): Calendar {
        val reviewers = pins.of(userId).ifEmpty { groups.coMemberIds(userId).toList() }
        val mine = candidates(userId)
        val wish = wished(userId)
        val theirs = reviewers.flatMap { watches.showsOf(it) }.toSet()
        val titles = (mine + wish + theirs).distinct()
        val people = progress.of(listOf(userId), titles)
        val facts = progress.facts(titles)
        val shown =
            titles
                .mapNotNull { title ->
                    layer(people[userId to title]?.progress?.status, title in wish, title in theirs)?.let {
                        title to
                            it
                    }
                }.filter { it.second in layers }
                .toMap()
        // Wil zien holds films too: their release dates join the wish layer.
        val releases = if (Layer.WISH in layers) showCatalog.releases(from, to, wish) else emptyList()
        val cards = cards(shown.keys + releases.map { it.titleId }, lang)
        val seen = people.mapValues { (key, p) -> Progresses.seenIds(facts.getValue(key.second), p.viewing) }
        val airing = showCatalog.airing(from, to, shown.keys).filter { specials || it.season != 0 }
        val names = catalog.episodeRefs(airing.map { it.episodeId })
        val episodes =
            airing.mapNotNull { ep ->
                val brief =
                    EpisodeBrief(ep.episodeId, ep.season, ep.number, names[ep.episodeId]?.name, ep.airDate, ep.airAt)
                item(
                    ep,
                    brief,
                    shown.getValue(ep.titleId),
                    cards[ep.titleId],
                    ep.episodeId in seen[userId to ep.titleId].orEmpty(),
                )
            }
        val films =
            releases.mapNotNull { r ->
                cards[r.titleId]?.let { CalendarItem(r.date, null, RELEASE, Layer.WISH, it, null, false) }
            }
        val items = episodes + films
        val backlog =
            people.values.filter { it.progress.status == ShowStatus.WATCHING }.sumOf {
                it.progress.aired -
                    it.progress.seen
            }
        return Calendar(items.sortedWith(compareBy({ it.date }, { it.at })), backlog)
    }

    private fun layer(
        status: ShowStatus?,
        wished: Boolean,
        reviewers: Boolean,
    ): Layer? =
        when {
            status == ShowStatus.WATCHING -> Layer.WATCHING
            status == ShowStatus.STOPPED || status == ShowStatus.ARCHIVED -> Layer.RETURNING
            wished -> Layer.WISH
            reviewers -> Layer.REVIEWERS
            else -> null
        }

    // Wil zien and stopped shows only show their season premieres.
    private fun item(
        ep: Airing,
        brief: EpisodeBrief,
        layer: Layer,
        card: ShowCard?,
        seen: Boolean,
    ): CalendarItem? {
        val premieresOnly = layer == Layer.WISH || layer == Layer.RETURNING
        if (card == null || (premieresOnly && !ep.premiere)) return null
        return CalendarItem(ep.airDate, ep.airAt, if (ep.premiere) PREMIERE else EPISODE, layer, card, brief, seen)
    }

    /** Shows you have anything on: episodes watched, or answered yes (bulk entry). */
    fun candidates(userId: Long): List<Long> {
        val all = (watches.showsOf(userId) + tracked(listOf(userId))).distinct()
        val withEpisodes = shows.skeletons(all).filterValues { it.isNotEmpty() }.keys
        return all.filter { it in withEpisodes }
    }

    /** Shows any of [userIds] tracks: an episode watched, answered yes or a status set. Films may be in it. */
    fun tracked(userIds: Collection<Long>): Set<Long> {
        if (userIds.isEmpty()) return emptySet()
        val answered =
            db
                .selectDistinct(TITLE_STATE.TITLE_ID)
                .from(TITLE_STATE)
                .where(
                    TITLE_STATE.USER_ID.`in`(userIds),
                    TITLE_STATE.ANSWER.eq(Answer.YES.code).or(TITLE_STATE.SHOW_STATUS.isNotNull),
                ).fetchSet(TITLE_STATE.TITLE_ID)
        return watches.showsOf(userIds) + answered
    }

    private fun wished(userId: Long): Set<Long> =
        db
            .select(TITLE_STATE.TITLE_ID)
            .from(TITLE_STATE)
            .where(TITLE_STATE.USER_ID.eq(userId), TITLE_STATE.WANT_TO_SEE.isTrue)
            .fetchSet(TITLE_STATE.TITLE_ID)

    private fun cards(
        ids: Collection<Long>,
        lang: Lang,
        withBackdrop: Boolean = false,
    ): Map<Long, ShowCard> =
        catalog.listMeta(ids.toSet(), lang).titles.mapValues { (id, m) ->
            // Only the title page meta has backdrops; Up next is a handful of shows.
            val backdrop = if (withBackdrop) catalog.detail(id, lang)?.backdrop else null
            ShowCard(m.id, m.title, m.subtitle, m.poster, backdrop)
        }

    private companion object {
        const val EPISODE = "episode"
        const val PREMIERE = "premiere"
        const val RELEASE = "release"
    }
}
