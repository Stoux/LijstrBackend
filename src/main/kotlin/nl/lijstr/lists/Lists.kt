package nl.lijstr.lists

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.CurrentUser
import nl.lijstr.identity.GroupRef
import nl.lijstr.identity.Permission
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.LIST
import nl.lijstr.platform.jooq.Tables.LIST_ITEM
import nl.lijstr.platform.jooq.tables.records.ListRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.text.Normalizer
import java.time.OffsetDateTime

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ListOwner(
    val user: UserRef? = null,
    val group: GroupRef? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ListSummary(
    val id: Long,
    val name: String,
    val slug: String,
    val description: String?,
    val owner: ListOwner,
    val count: Int,
    /** The first three posters, for the stacked cover. */
    val posters: List<String>,
    val contributors: List<UserRef>,
    val updatedAt: OffsetDateTime,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ListItem(
    val id: Long,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val poster: String?,
    val imdb: Double?,
    val note: String?,
    val addedBy: UserRef?,
    val addedAt: OffsetDateTime,
    /** movie or show, for the link and the badge. */
    val kind: String,
)

data class ListDetail(
    val list: ListSummary,
    val canEdit: Boolean,
    val items: List<ListItem>,
)

data class ListOverview(
    val mine: List<ListSummary>,
    val groups: List<ListSummary>,
)

/** A title went onto a list; [groupId] set for a group's list. */
data class ListItemAdded(
    val listId: Long,
    val listName: String,
    val titleId: Long,
    val userId: Long,
    val groupId: Long?,
)

/** A list you can put a title on, for "Op een lijst" on the title page. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleListEntry(
    val id: Long,
    val name: String,
    /** Set for a group's list; absent for your own. */
    val group: GroupRef?,
    val onList: Boolean,
)

/**
 * Lists owned by a person or a group (old collections land as group lists). Your own lists are
 * yours to edit; a group's lists any member edits, deleting one takes an admin. People you share
 * a group with can read your lists.
 */
@Service
class Lists(
    private val db: DSLContext,
    private val users: UserDirectory,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val catalog: Catalog,
    private val events: ApplicationEventPublisher,
) {
    fun overview(viewer: Long): ListOverview {
        val groupIds = groups.groupsOf(viewer).map { it.id }
        val records =
            db
                .selectFrom(LIST)
                .where(LIST.OWNER_USER_ID.eq(viewer).or(LIST.OWNER_GROUP_ID.`in`(groupIds)))
                .orderBy(LIST.UPDATED_AT.desc())
                .fetch()
        val summaries = summaries(records, viewer)
        return ListOverview(summaries.filter { it.owner.user != null }, summaries.filter { it.owner.group != null })
    }

    /** [ownerId]'s own lists for their profile; empty unless the viewer shares a group with them. */
    fun ofUser(
        viewer: Long,
        ownerId: Long,
    ): List<ListSummary> {
        if (ownerId != viewer && ownerId !in groups.coMemberIds(viewer)) return emptyList()
        val records =
            db
                .selectFrom(LIST)
                .where(LIST.OWNER_USER_ID.eq(ownerId))
                .orderBy(LIST.UPDATED_AT.desc())
                .fetch()
        return summaries(records, viewer)
    }

    /** Your own lists, then your groups' lists, each saying whether [titleId] is on it. */
    fun forTitle(
        viewer: Long,
        titleId: Long,
    ): List<TitleListEntry> {
        val groupRefs = groups.groupsOf(viewer).associateBy { it.id }
        val records =
            db
                .selectFrom(LIST)
                .where(LIST.OWNER_USER_ID.eq(viewer).or(LIST.OWNER_GROUP_ID.`in`(groupRefs.keys)))
                .orderBy(LIST.OWNER_GROUP_ID.nullsFirst(), LIST.NAME)
                .fetch()
        val on =
            db
                .select(LIST_ITEM.LIST_ID)
                .from(LIST_ITEM)
                .where(LIST_ITEM.TITLE_ID.eq(titleId), LIST_ITEM.LIST_ID.`in`(records.map { it.id }))
                .fetchSet(LIST_ITEM.LIST_ID)
        return records.map { TitleListEntry(it.id, it.name, it.ownerGroupId?.let(groupRefs::get), it.id in on) }
    }

    fun detail(
        viewer: CurrentUser,
        id: Long,
    ): ListDetail {
        val record = readable(viewer.id, id)
        val rows =
            db
                .selectFrom(LIST_ITEM)
                .where(LIST_ITEM.LIST_ID.eq(id))
                .orderBy(LIST_ITEM.POSITION, LIST_ITEM.ADDED_AT)
                .fetch()
        val meta = catalog.listMeta(rows.map { it.titleId }, lang(viewer.id)).titles
        val adders = users.refs(rows.mapNotNull { it.addedBy }.toSet()).associateBy { it.id }
        val items =
            rows.mapNotNull { row ->
                meta[row.titleId]?.let {
                    ListItem(
                        it.id,
                        it.title,
                        it.subtitle,
                        it.year,
                        it.poster,
                        it.imdb?.toDouble(),
                        row.note,
                        row.addedBy?.let(adders::get),
                        row.addedAt,
                        it.kind.db,
                    )
                }
            }
        return ListDetail(summaries(listOf(record), viewer.id).single(), canEdit(viewer.id, record), items)
    }

    @Transactional
    fun create(
        viewer: Long,
        name: String,
        description: String?,
        groupSlug: String?,
    ): Long {
        val groupId = groupSlug?.let { member(viewer, it) }
        val record =
            db.newRecord(LIST).apply {
                ownerUserId = if (groupId == null) viewer else null
                ownerGroupId = groupId
                this.name = name.trim()
                this.description = description?.trim()?.takeIf { it.isNotEmpty() }
                slug = freeSlug(name, viewer.takeIf { groupId == null }, groupId)
                ordered = true
                store()
            }
        return record.id
    }

    fun update(
        viewer: Long,
        id: Long,
        name: String?,
        description: String?,
    ) {
        val record = editable(viewer, id)
        name?.let { record.name = it.trim() }
        description?.let { record.description = it.trim().takeIf { d -> d.isNotEmpty() } }
        record.store()
    }

    @Transactional
    fun delete(
        viewer: CurrentUser,
        id: Long,
    ) {
        val record = editable(viewer.id, id)
        if (record.ownerGroupId != null && !viewer.has(Permission.ADMIN)) throw ApiException(ErrorCode.FORBIDDEN)
        db.deleteFrom(LIST_ITEM).where(LIST_ITEM.LIST_ID.eq(id)).execute()
        record.delete()
    }

    @Transactional
    fun addItem(
        viewer: Long,
        id: Long,
        titleId: Long,
        note: String?,
    ) {
        val record = editable(viewer, id)
        if (titleId !in catalog.listMeta(listOf(titleId), Lang.EN).titles) throw ApiException(ErrorCode.NOT_FOUND)
        val next =
            (
                db
                    .select(
                        DSL.max(LIST_ITEM.POSITION),
                    ).from(LIST_ITEM)
                    .where(LIST_ITEM.LIST_ID.eq(id))
                    .fetchOne(0, Int::class.java)
                    ?: -1
            ) +
                1
        val added =
            db
                .insertInto(LIST_ITEM)
                .set(LIST_ITEM.LIST_ID, id)
                .set(LIST_ITEM.TITLE_ID, titleId)
                .set(LIST_ITEM.POSITION, next)
                .set(LIST_ITEM.ADDED_BY, viewer)
                .set(LIST_ITEM.NOTE, note?.trim()?.takeIf { it.isNotEmpty() })
                .onConflictDoNothing()
                .execute() > 0
        touch(record)
        if (added) events.publishEvent(ListItemAdded(id, record.name, titleId, viewer, record.ownerGroupId))
    }

    fun note(
        viewer: Long,
        id: Long,
        titleId: Long,
        note: String?,
    ) {
        val record = editable(viewer, id)
        db
            .update(LIST_ITEM)
            .set(LIST_ITEM.NOTE, note?.trim()?.takeIf { it.isNotEmpty() })
            .where(LIST_ITEM.LIST_ID.eq(id), LIST_ITEM.TITLE_ID.eq(titleId))
            .execute()
        touch(record)
    }

    fun removeItem(
        viewer: Long,
        id: Long,
        titleId: Long,
    ) {
        val record = editable(viewer, id)
        db.deleteFrom(LIST_ITEM).where(LIST_ITEM.LIST_ID.eq(id), LIST_ITEM.TITLE_ID.eq(titleId)).execute()
        touch(record)
    }

    /** New order; titles missing from [titleIds] keep their relative order after the given ones. */
    @Transactional
    fun reorder(
        viewer: Long,
        id: Long,
        titleIds: List<Long>,
    ) {
        val record = editable(viewer, id)
        val current =
            db
                .select(
                    LIST_ITEM.TITLE_ID,
                ).from(LIST_ITEM)
                .where(LIST_ITEM.LIST_ID.eq(id))
                .orderBy(LIST_ITEM.POSITION)
                .fetch(LIST_ITEM.TITLE_ID)
        val order = titleIds.distinct().filter { it in current } + current.filter { it !in titleIds }
        order.forEachIndexed { position, titleId ->
            db
                .update(
                    LIST_ITEM,
                ).set(
                    LIST_ITEM.POSITION,
                    position,
                ).where(LIST_ITEM.LIST_ID.eq(id), LIST_ITEM.TITLE_ID.eq(titleId))
                .execute()
        }
        touch(record)
    }

    private fun touch(record: ListRecord) {
        db
            .update(LIST)
            .set(LIST.UPDATED_AT, DSL.currentOffsetDateTime())
            .where(LIST.ID.eq(record.id))
            .execute()
    }

    private fun summaries(
        records: List<ListRecord>,
        viewer: Long,
    ): List<ListSummary> {
        if (records.isEmpty()) return emptyList()
        val ids = records.map { it.id }
        val items =
            db
                .selectFrom(
                    LIST_ITEM,
                ).where(LIST_ITEM.LIST_ID.`in`(ids))
                .orderBy(LIST_ITEM.POSITION)
                .fetchGroups(LIST_ITEM.LIST_ID)
        val covers = items.values.flatMap { list -> list.take(COVER).map { it.titleId } }
        val posters = catalog.listMeta(covers, lang(viewer)).titles.mapValues { it.value.poster }
        val people =
            users
                .refs(
                    (
                        records.mapNotNull { it.ownerUserId } +
                            items.values.flatten().mapNotNull { it.addedBy }
                    ).toSet(),
                ).associateBy { it.id }
        val groupRefs = groups.groupsOf(viewer).associateBy { it.id }
        return records.map { record ->
            val rows = items[record.id].orEmpty()
            ListSummary(
                id = record.id,
                name = record.name,
                slug = record.slug,
                description = record.description,
                owner = ListOwner(record.ownerUserId?.let(people::get), record.ownerGroupId?.let(groupRefs::get)),
                count = rows.size,
                posters = rows.take(COVER).mapNotNull { posters[it.titleId] },
                contributors =
                    rows
                        .mapNotNull { it.addedBy }
                        .distinct()
                        .take(CONTRIBUTORS)
                        .mapNotNull(people::get),
                updatedAt = record.updatedAt,
            )
        }
    }

    private fun lang(viewer: Long): Lang = if (users.uiLang(viewer) == "en") Lang.EN else Lang.NL

    private fun find(id: Long): ListRecord =
        db.selectFrom(LIST).where(LIST.ID.eq(id)).fetchOne() ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun readable(
        viewer: Long,
        id: Long,
    ): ListRecord {
        val record = find(id)
        val owner = record.ownerUserId
        val ok =
            if (owner !=
                null
            ) {
                owner == viewer || owner in groups.coMemberIds(viewer)
            } else {
                isMember(viewer, record.ownerGroupId)
            }
        return record.takeIf { ok } ?: throw ApiException(ErrorCode.NOT_FOUND)
    }

    private fun editable(
        viewer: Long,
        id: Long,
    ): ListRecord {
        val record = readable(viewer, id)
        if (!canEdit(viewer, record)) throw ApiException(ErrorCode.FORBIDDEN)
        return record
    }

    private fun canEdit(
        viewer: Long,
        record: ListRecord,
    ): Boolean = record.ownerUserId == viewer || isMember(viewer, record.ownerGroupId)

    private fun isMember(
        viewer: Long,
        groupId: Long?,
    ): Boolean = groupId != null && groups.groupsOf(viewer).any { it.id == groupId }

    private fun member(
        viewer: Long,
        slug: String,
    ): Long =
        visibility
            .visibleGroup(viewer, slug)
            ?.takeIf { it.member }
            ?.ref
            ?.id ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun freeSlug(
        name: String,
        userId: Long?,
        groupId: Long?,
    ): String {
        val base = slugOf(name).ifEmpty { "lijst" }
        val owner = if (userId != null) LIST.OWNER_USER_ID.eq(userId) else LIST.OWNER_GROUP_ID.eq(groupId)
        val taken =
            db
                .select(LIST.SLUG)
                .from(LIST)
                .where(owner, LIST.SLUG.like("$base%"))
                .fetchSet(LIST.SLUG)
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
    }

    private companion object {
        const val COVER = 3
        const val CONTRIBUTORS = 5
        const val SLUG_MAX = 60

        fun slugOf(name: String): String =
            Normalizer
                .normalize(name.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(SLUG_MAX)
    }
}
