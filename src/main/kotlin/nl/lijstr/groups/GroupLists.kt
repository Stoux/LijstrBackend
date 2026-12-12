package nl.lijstr.groups

import nl.lijstr.groups.group.GroupRepository
import nl.lijstr.identity.GroupRef
import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

data class GroupTitle(
    val titleId: Long,
    val addedBy: Long?,
    val addedAt: OffsetDateTime,
)

/** The titles on a group's list. Opinions only count in a group for titles on its list. */
@Service
class GroupLists(
    private val db: DSLContext,
    private val groups: GroupRepository,
    private val versions: ContentVersions,
    private val events: ApplicationEventPublisher,
) {
    /** Films and shows alike; callers split them on the catalog's kind. */
    fun titles(groupId: Long): List<GroupTitle> =
        db
            .select(GROUP_TITLE.TITLE_ID, GROUP_TITLE.ADDED_BY, GROUP_TITLE.ADDED_AT)
            .from(GROUP_TITLE)
            .where(GROUP_TITLE.GROUP_ID.eq(groupId))
            .fetch { GroupTitle(it.value1(), it.value2(), it.value3()) }

    /** Which of [groupIds] have [titleId] on their list, with who added it. */
    fun entries(
        titleId: Long,
        groupIds: Collection<Long>,
    ): Map<Long, GroupTitle> =
        db
            .selectFrom(GROUP_TITLE)
            .where(GROUP_TITLE.TITLE_ID.eq(titleId), GROUP_TITLE.GROUP_ID.`in`(groupIds))
            .fetch()
            .associate { it.groupId to GroupTitle(it.titleId, it.addedBy, it.addedAt) }

    /** Per title, which of [groupIds] list it; unlisted titles are absent. */
    fun listing(
        titleIds: Collection<Long>,
        groupIds: Collection<Long>,
    ): Map<Long, List<Long>> =
        if (titleIds.isEmpty() || groupIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .select(GROUP_TITLE.TITLE_ID, GROUP_TITLE.GROUP_ID)
                .from(GROUP_TITLE)
                .where(GROUP_TITLE.TITLE_ID.eq(DSL.any(*titleIds.toTypedArray())), GROUP_TITLE.GROUP_ID.`in`(groupIds))
                .fetchGroups(GROUP_TITLE.TITLE_ID, GROUP_TITLE.GROUP_ID)
        }

    /** The groups of [userId] that have [titleId] on their list. */
    fun groupsWith(
        userId: Long,
        titleId: Long,
    ): List<GroupRef> {
        val mine = groups.groupsOf(userId)
        val on = entries(titleId, mine.map { it.id }).keys
        return mine.filter { it.id in on }.map { it.ref() }
    }

    /** False when it was already on the list. */
    fun add(
        groupId: Long,
        titleId: Long,
        by: Long,
    ): Boolean {
        val added =
            db
                .insertInto(GROUP_TITLE)
                .set(GROUP_TITLE.GROUP_ID, groupId)
                .set(GROUP_TITLE.TITLE_ID, titleId)
                .set(GROUP_TITLE.ADDED_BY, by)
                .onConflictDoNothing()
                .execute() > 0
        if (added) {
            versions.bump(listOf(groupId))
            events.publishEvent(GroupTitleAdded(groupId, titleId, by))
        }
        return added
    }

    fun remove(
        groupId: Long,
        titleId: Long,
    ) {
        db.deleteFrom(GROUP_TITLE).where(GROUP_TITLE.GROUP_ID.eq(groupId), GROUP_TITLE.TITLE_ID.eq(titleId)).execute()
        versions.bump(listOf(groupId))
    }

    fun addedBy(
        groupId: Long,
        titleId: Long,
    ): Long? =
        db
            .select(GROUP_TITLE.ADDED_BY)
            .from(GROUP_TITLE)
            .where(GROUP_TITLE.GROUP_ID.eq(groupId), GROUP_TITLE.TITLE_ID.eq(titleId))
            .fetchOne(GROUP_TITLE.ADDED_BY)
}
