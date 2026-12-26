package nl.lijstr.opinions.title

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.TitleMerges
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.lists.TitleListEntry
import nl.lijstr.lists.TitleLists
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.opinions.calculation.Scores
import nl.lijstr.opinions.comment.Feedback
import nl.lijstr.opinions.comment.FeedbackTarget
import nl.lijstr.opinions.langFor
import nl.lijstr.opinions.requireLive
import nl.lijstr.opinions.write.MyTitle
import nl.lijstr.opinions.write.MyTitles
import nl.lijstr.opinions.write.RatingVersion
import nl.lijstr.opinions.write.earlier
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE_STATE
import nl.lijstr.platform.jooq.tables.records.RatingRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ListEntry(
    val group: GroupRef,
    val onList: Boolean,
    val addedBy: Long?,
    val addedAt: OffsetDateTime?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Totals(
    val mine: Double?,
    val groupAvg: Double?,
    val groupN: Int,
    val imdb: Double?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PersonOpinion(
    val user: UserRef,
    val a: Answer,
    val w: Boolean,
    val s: Double?,
    val review: String?,
    val spoiler: Boolean,
    val at: OffsetDateTime?,
    val replies: Int,
    val lastReplyAt: OffsetDateTime?,
    /** The current version, to react on. */
    val ratingId: Long?,
    /** "bewerkt" */
    val editedAt: OffsetDateTime?,
    val reactions: List<Reaction>,
    val earlier: List<RatingVersion>,
    /** public or members, of the current version; for the author's and admins' switch. */
    val visibility: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleDetail(
    val title: TitleMeta,
    /** The group whose people show; null when the viewer has none to show. */
    val group: GroupRef?,
    val lists: List<ListEntry>,
    /** Your own and your groups' lists (Lijsten) with whether this title is on them; empty when logged out. */
    val myLists: List<TitleListEntry>,
    val totals: Totals,
    val me: MyTitle?,
    val people: List<PersonOpinion>,
    /** The others in the group: no answer, nothing. */
    val notFilled: List<UserRef>,
)

/** The title page: catalog data, where it's listed, and everyone the viewer may see in the group. */
@Service
class TitleDetails(
    private val db: DSLContext,
    private val catalog: Catalog,
    private val visibility: VisibilityService,
    private val groupLists: GroupLists,
    private val groups: UserGroupsLookup,
    private val users: UserDirectory,
    private val myTitles: MyTitles,
    private val feedback: Feedback,
    private val merges: TitleMerges,
    private val userLists: TitleLists,
) {
    fun of(
        viewer: Long?,
        titleId: Long,
        slug: String?,
    ): TitleDetail {
        merges.requireLive(titleId)
        val meta =
            catalog.detail(titleId, users.langFor(viewer))?.let(TitleMeta::of)
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        val group = group(viewer, titleId, slug)
        val listed = viewerGroups(viewer, group)
        val entries = groupLists.entries(titleId, listed.map { it.id })
        val people = group?.let { people(viewer, it, titleId) }.orEmpty()
        val me = viewer?.let { myTitles.view(it, titleId) }
        val scores = people.mapNotNull { it.s } + listOfNotNull(me?.rating?.s.takeIf { group?.member == true })
        val avg = Scores.average(scores)
        return TitleDetail(
            title = meta,
            group = group?.ref,
            lists = listed.map { ListEntry(it, it.id in entries, entries[it.id]?.addedBy, entries[it.id]?.addedAt) },
            myLists = viewer?.let { userLists.forTitle(it, titleId) }.orEmpty(),
            totals = Totals(me?.rating?.s, avg?.value, avg?.n ?: 0, meta.imdb),
            me = me,
            people = people,
            notFilled =
                group
                    ?.let { visibility.visibleOwners(viewer, ContentKind.MOVIES, it.ref.id) }
                    .orEmpty()
                    .let { users.refs(it - people.map { p -> p.user.id }.toSet() - setOfNotNull(viewer)) }
                    .sortedBy { it.displayName.lowercase() },
        )
    }

    /** The asked group if visible; else the viewer's first group with the title on its list. */
    private fun group(
        viewer: Long?,
        titleId: Long,
        slug: String?,
    ): ViewedGroup? {
        if (slug != null) return visibility.visibleGroup(viewer, slug) ?: throw ApiException(ErrorCode.NOT_FOUND)
        val mine = viewer?.let(groups::groupsOf).orEmpty()
        val on = groupLists.entries(titleId, mine.map { it.id }).keys
        val pick = mine.firstOrNull { it.id in on } ?: mine.firstOrNull()
        return pick?.let { visibility.visibleGroup(viewer, it.slug) }
    }

    private fun viewerGroups(
        viewer: Long?,
        group: ViewedGroup?,
    ): List<GroupRef> = viewer?.let(groups::groupsOf) ?: listOfNotNull(group?.ref)

    private fun people(
        viewer: Long?,
        group: ViewedGroup,
        titleId: Long,
    ): List<PersonOpinion> {
        val owners = visibility.historyOwners(viewer, ContentKind.MOVIES, group.ref.id) - setOfNotNull(viewer)
        if (owners.isEmpty()) return emptyList()
        val states =
            db
                .selectFrom(TITLE_STATE)
                .where(TITLE_STATE.TITLE_ID.eq(titleId), TITLE_STATE.USER_ID.`in`(owners))
                .fetch()
                .associateBy { it.userId }
        val ratings =
            db
                .selectFrom(RATING)
                .where(RATING.TITLE_ID.eq(titleId), RATING.USER_ID.`in`(owners), RATING.SEASON_ID.isNull)
                .orderBy(RATING.CREATED_AT.desc(), RATING.ID.desc())
                .fetchGroups(RATING.USER_ID)
        val answers = myTitles.answerVersions(titleId, owners)
        val readable = { visibilityOf: String -> group.member || visibilityOf == "public" }
        val threads =
            db
                .select(COMMENT.ON_USER_ID, DSL.count(), DSL.max(COMMENT.CREATED_AT))
                .from(COMMENT)
                .where(COMMENT.TITLE_ID.eq(titleId), COMMENT.ON_USER_ID.`in`(owners), COMMENT.DELETED_AT.isNull)
                .and(COMMENT.AUTHOR_ID.`in`(owners + setOfNotNull(viewer)))
                .and(if (group.member) DSL.noCondition() else COMMENT.VISIBILITY.eq("public"))
                .groupBy(COMMENT.ON_USER_ID)
                .fetch()
                .associate { it.value1() to (it.value2() to it.value3()) }
        val refs = users.refs(states.keys + ratings.keys + threads.keys).associateBy { it.id }
        val latestIds = ratings.values.mapNotNull { versions -> versions.firstOrNull { it.latest }?.id }
        val reactions = feedback.reactions(FeedbackTarget.RATING, latestIds, viewer)
        return refs.values
            .map { user ->
                val state = states[user.id]
                val versions = ratings[user.id].orEmpty()
                val latest = versions.firstOrNull { it.latest }
                val thread = threads[user.id]
                PersonOpinion(
                    user = user,
                    a = state?.let { Answer.of(it.answer) } ?: if (latest?.score != null) Answer.YES else Answer.NONE,
                    w = state?.wantToSee ?: false,
                    s = latest?.score?.toDouble(),
                    review = latest?.review?.takeIf { readable(latest.visibility) },
                    spoiler = latest?.reviewSpoiler ?: false,
                    at = latest?.createdAt ?: state?.answeredAt,
                    replies = thread?.first ?: 0,
                    lastReplyAt = thread?.second,
                    ratingId = latest?.id,
                    editedAt = latest?.editedAt,
                    reactions = latest?.let { reactions[it.id] }.orEmpty(),
                    earlier =
                        earlier(
                            versions.filter { !it.latest }.map { it.version(readable(it.visibility)) },
                            answers[user.id].orEmpty(),
                        ),
                    visibility = latest?.visibility,
                )
            }.filterNot { it.blank }
            .sortedWith(ORDER)
    }

    /** A taken-back answer leaves an empty row: not filled in, like someone without one. */
    private val PersonOpinion.blank: Boolean
        get() = a == Answer.NONE && !w && ratingId == null && earlier.isEmpty() && replies == 0

    private fun RatingRecord.version(readable: Boolean) =
        RatingVersion(id, score?.toDouble(), review?.takeIf { readable }, createdAt, supersededAt)

    private companion object {
        /** Scores high to low, then seen, wil zien, niet gezien / weet niet, nothing. */
        val ORDER =
            compareBy<PersonOpinion>(
                {
                    when {
                        it.s != null -> 0
                        it.a == Answer.YES -> 1
                        it.w -> 2
                        it.a != Answer.NONE -> 3
                        else -> 4
                    }
                },
                { -(it.s ?: 0.0) },
                { it.user.displayName.lowercase() },
            )
    }
}
