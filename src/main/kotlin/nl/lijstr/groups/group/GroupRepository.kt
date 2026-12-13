package nl.lijstr.groups.group

import nl.lijstr.groups.MemberJoined
import nl.lijstr.identity.GroupRef
import nl.lijstr.platform.cache.ContentVersions
import nl.lijstr.platform.db.eqCitext
import nl.lijstr.platform.jooq.Tables.GROUP_MEMBER
import nl.lijstr.platform.jooq.Tables.GROUP_TITLE
import nl.lijstr.platform.jooq.Tables.INVITE
import nl.lijstr.platform.jooq.Tables.USER_GROUP
import nl.lijstr.platform.jooq.tables.records.UserGroupRecord
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Repository

data class GroupRow(
    val id: Long,
    val name: String,
    val slug: String,
    val public: Boolean,
    val moviesEnabled: Boolean,
    val showsEnabled: Boolean,
) {
    fun ref() = GroupRef(id, slug, name)
}

data class GroupChanges(
    val name: String? = null,
    val slug: String? = null,
    val public: Boolean? = null,
    val moviesEnabled: Boolean? = null,
    val showsEnabled: Boolean? = null,
)

@Repository
class GroupRepository(
    private val db: DSLContext,
    private val versions: ContentVersions,
    private val events: ApplicationEventPublisher,
) {
    fun findById(id: Long): GroupRow? =
        db
            .selectFrom(USER_GROUP)
            .where(USER_GROUP.ID.eq(id))
            .fetchOne()
            ?.toRow()

    fun findBySlug(slug: String): GroupRow? =
        db
            .selectFrom(USER_GROUP)
            .where(USER_GROUP.SLUG.eqCitext(slug))
            .fetchOne()
            ?.toRow()

    fun findAll(): List<GroupRow> = db.selectFrom(USER_GROUP).orderBy(USER_GROUP.NAME).fetch { it.toRow() }

    fun findPublic(): List<GroupRow> =
        db.selectFrom(USER_GROUP).where(USER_GROUP.PUBLIC.isTrue).orderBy(USER_GROUP.NAME).fetch {
            it.toRow()
        }

    fun slugTaken(
        slug: String,
        exceptId: Long? = null,
    ): Boolean = findBySlug(slug)?.let { it.id != exceptId } ?: false

    fun insert(group: GroupChanges): Long =
        db
            .insertInto(USER_GROUP)
            .set(USER_GROUP.NAME, group.name)
            .set(USER_GROUP.SLUG, group.slug)
            .set(USER_GROUP.PUBLIC, group.public ?: false)
            .set(USER_GROUP.MOVIES_ENABLED, group.moviesEnabled ?: true)
            .set(USER_GROUP.SHOWS_ENABLED, group.showsEnabled ?: true)
            .returning(USER_GROUP.ID)
            .fetchOne()!!
            .id

    fun update(
        id: Long,
        changes: GroupChanges,
    ) {
        val values =
            buildMap {
                changes.name?.let { put(USER_GROUP.NAME, it) }
                changes.slug?.let { put(USER_GROUP.SLUG, it) }
                changes.public?.let { put(USER_GROUP.PUBLIC, it) }
                changes.moviesEnabled?.let { put(USER_GROUP.MOVIES_ENABLED, it) }
                changes.showsEnabled?.let { put(USER_GROUP.SHOWS_ENABLED, it) }
            }
        if (values.isNotEmpty()) {
            db
                .update(USER_GROUP)
                .set(values)
                .where(USER_GROUP.ID.eq(id))
                .execute()
            versions.bump(listOf(id))
        }
    }

    fun memberIds(groupId: Long): Set<Long> =
        db
            .select(GROUP_MEMBER.USER_ID)
            .from(GROUP_MEMBER)
            .where(GROUP_MEMBER.GROUP_ID.eq(groupId))
            .fetchSet(GROUP_MEMBER.USER_ID)

    fun isMember(
        groupId: Long,
        userId: Long,
    ): Boolean = db.fetchExists(GROUP_MEMBER, GROUP_MEMBER.GROUP_ID.eq(groupId), GROUP_MEMBER.USER_ID.eq(userId))

    fun addMember(
        groupId: Long,
        userId: Long,
    ) {
        val joined =
            db
                .insertInto(GROUP_MEMBER)
                .set(GROUP_MEMBER.GROUP_ID, groupId)
                .set(GROUP_MEMBER.USER_ID, userId)
                .onConflictDoNothing()
                .execute() > 0
        versions.bump(listOf(groupId))
        if (joined) events.publishEvent(MemberJoined(groupId, userId))
    }

    /** Members or titles on the list: what keeps a group from being deleted. */
    fun inUse(groupId: Long): Boolean =
        db.fetchExists(GROUP_MEMBER, GROUP_MEMBER.GROUP_ID.eq(groupId)) ||
            db.fetchExists(GROUP_TITLE, GROUP_TITLE.GROUP_ID.eq(groupId))

    /** The group and its invite links; anything else still pointing at it makes this fail. */
    fun delete(groupId: Long) {
        db.deleteFrom(INVITE).where(INVITE.GROUP_ID.eq(groupId)).execute()
        db.deleteFrom(USER_GROUP).where(USER_GROUP.ID.eq(groupId)).execute()
    }

    fun removeMember(
        groupId: Long,
        userId: Long,
    ) {
        db.deleteFrom(GROUP_MEMBER).where(GROUP_MEMBER.GROUP_ID.eq(groupId), GROUP_MEMBER.USER_ID.eq(userId)).execute()
        versions.bump(listOf(groupId))
    }

    fun groupsOf(userId: Long): List<GroupRow> =
        db
            .select(USER_GROUP.asterisk())
            .from(USER_GROUP)
            .join(GROUP_MEMBER)
            .on(GROUP_MEMBER.GROUP_ID.eq(USER_GROUP.ID))
            .where(GROUP_MEMBER.USER_ID.eq(userId))
            .orderBy(USER_GROUP.NAME)
            .fetch { it.into(USER_GROUP).toRow() }

    fun coMemberIds(userId: Long): Set<Long> {
        val other = GROUP_MEMBER.`as`("other")
        return db
            .selectDistinct(other.USER_ID)
            .from(GROUP_MEMBER)
            .join(other)
            .on(other.GROUP_ID.eq(GROUP_MEMBER.GROUP_ID))
            .where(GROUP_MEMBER.USER_ID.eq(userId))
            .fetchSet(other.USER_ID)
    }

    private fun UserGroupRecord.toRow() = GroupRow(id, name, slug, public, moviesEnabled, showsEnabled)
}
