package nl.lijstr.opinions.comment

import nl.lijstr.catalog.TitleBasics
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.opinions.ReactionAdded
import nl.lijstr.opinions.calculation.Reaction
import nl.lijstr.opinions.calculation.Reactions
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.COMMENT
import nl.lijstr.platform.jooq.Tables.MENTION
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.REACTION
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

/** What reactions and mentions hang on. */
enum class FeedbackTarget(
    val code: String,
) {
    RATING("rating"),
    COMMENT("comment"),
}

/** Emoji reactions on reviews and comments, and @mentions in them. */
@Service
class Feedback(
    private val db: DSLContext,
    private val users: UserDirectory,
    private val coMembers: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val catalog: TitleBasics,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    /** Reactions per target id, as [viewer] sees them. */
    fun reactions(
        target: FeedbackTarget,
        ids: Collection<Long>,
        viewer: Long?,
    ): Map<Long, List<Reaction>> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(REACTION.TARGET_ID, REACTION.USER_ID, REACTION.EMOJI)
                .from(REACTION)
                .where(REACTION.TARGET.eq(target.code), REACTION.TARGET_ID.`in`(ids))
                .orderBy(REACTION.CREATED_AT)
                .fetchGroups({ it.value1() }, { it.value2() to it.value3() })
                .mapValues { (_, rows) -> Reactions.summarize(rows, viewer) }
        }

    /** Your reaction on someone's review or comment; only on people you share a group with. */
    fun react(
        userId: Long,
        target: FeedbackTarget,
        targetId: Long,
        emoji: String,
        on: Boolean,
    ): List<Reaction> {
        if (!Reactions.isEmoji(emoji)) throw ApiException(ErrorCode.BAD_REQUEST, "One emoji", "invalid_emoji")
        val (owner, titleId) =
            ownerOf(target, targetId)?.takeIf { (owner, _) ->
                owner == userId || owner in coMembers.coMemberIds(userId)
            }
                ?: throw ApiException(ErrorCode.NOT_FOUND)
        if (on) {
            val added =
                db
                    .insertInto(REACTION)
                    .set(REACTION.USER_ID, userId)
                    .set(REACTION.TARGET, target.code)
                    .set(REACTION.TARGET_ID, targetId)
                    .set(REACTION.EMOJI, emoji)
                    .set(REACTION.CREATED_AT, OffsetDateTime.now(clock))
                    .onConflictDoNothing()
                    .execute()
            if (added > 0) events.publishEvent(ReactionAdded(userId, target.code, targetId, emoji, owner, titleId))
        } else {
            db
                .deleteFrom(REACTION)
                .where(
                    REACTION.USER_ID.eq(userId),
                    REACTION.TARGET.eq(target.code),
                    REACTION.TARGET_ID.eq(targetId),
                    REACTION.EMOJI.eq(emoji),
                ).execute()
        }
        return reactions(target, listOf(targetId), userId)[targetId].orEmpty()
    }

    /**
     * Stores the people [body] mentions (yourself and strangers left out) for [target] / [id];
     * returns who is new compared to before, so an edit only notifies the added ones. [replaces]: the
     * review version this one took over from, whose people were told already.
     */
    fun mention(
        author: Long,
        target: FeedbackTarget,
        id: Long,
        body: String,
        replaces: Long? = null,
    ): Set<Long> {
        val allowed = coMembers.coMemberIds(author)
        val now =
            Reactions
                .mentions(body)
                .mapNotNull(users::idOf)
                .filter { it != author && it in allowed }
                .toSet()
                .let { candidates -> if (candidates.isEmpty()) candidates else seeing(author, target, id, candidates) }
        val before = mentioned(target, id)
        db
            .deleteFrom(MENTION)
            .where(MENTION.SOURCE.eq(target.code), MENTION.SOURCE_ID.eq(id), MENTION.USER_ID.notIn(now))
            .execute()
        (now - before).forEach {
            db
                .insertInto(MENTION)
                .set(MENTION.SOURCE, target.code)
                .set(MENTION.SOURCE_ID, id)
                .set(MENTION.USER_ID, it)
                .execute()
        }
        return now - before - replaces?.let { mentioned(target, it) }.orEmpty()
    }

    /** Of [candidates], the ones who see [author]'s films or series (as the title is) in a shared group. */
    private fun seeing(
        author: Long,
        target: FeedbackTarget,
        id: Long,
        candidates: Set<Long>,
    ): Set<Long> {
        val titleId = ownerOf(target, id)?.second ?: return emptySet()
        val kind =
            if (catalog.kinds(listOf(titleId))[titleId] ==
                TitleKind.SHOW
            ) {
                ContentKind.SHOWS
            } else {
                ContentKind.MOVIES
            }
        val groups = coMembers.groupsOf(author)
        return candidates.filterTo(mutableSetOf()) { who -> groups.any { visibility.canSee(who, author, kind, it.id) } }
    }

    private fun mentioned(
        target: FeedbackTarget,
        id: Long,
    ): Set<Long> =
        db
            .select(MENTION.USER_ID)
            .from(MENTION)
            .where(MENTION.SOURCE.eq(target.code), MENTION.SOURCE_ID.eq(id))
            .fetchSet(MENTION.USER_ID)

    /** Who is mentioned per source id. */
    fun mentions(
        target: FeedbackTarget,
        ids: Collection<Long>,
    ): Map<Long, List<UserRef>> {
        if (ids.isEmpty()) return emptyMap()
        val rows =
            db
                .select(MENTION.SOURCE_ID, MENTION.USER_ID)
                .from(MENTION)
                .where(MENTION.SOURCE.eq(target.code), MENTION.SOURCE_ID.`in`(ids))
                .fetchGroups({ it.value1() }, { it.value2() })
        val refs = users.refs(rows.values.flatten().toSet()).associateBy { it.id }
        return rows.mapValues { (_, people) -> people.mapNotNull(refs::get) }
    }

    private fun ownerOf(
        target: FeedbackTarget,
        id: Long,
    ): Pair<Long, Long>? =
        when (target) {
            FeedbackTarget.RATING -> {
                db
                    .select(RATING.USER_ID, RATING.TITLE_ID)
                    .from(RATING)
                    .where(RATING.ID.eq(id))
                    .fetchOne()
                    ?.let { it.value1() to it.value2() }
            }

            FeedbackTarget.COMMENT -> {
                db
                    .select(COMMENT.AUTHOR_ID, COMMENT.TITLE_ID)
                    .from(COMMENT)
                    .where(COMMENT.ID.eq(id), COMMENT.DELETED_AT.isNull, COMMENT.HIDDEN_AT.isNull)
                    .fetchOne()
                    ?.let { it.value1() to it.value2() }
            }
        }
}
