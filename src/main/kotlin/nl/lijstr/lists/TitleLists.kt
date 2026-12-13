package nl.lijstr.lists

import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.platform.jooq.Tables.LIST
import nl.lijstr.platform.jooq.Tables.LIST_ITEM
import org.jooq.DSLContext
import org.springframework.stereotype.Service

/** "Op een lijst" on title and show pages. */
@Service
class TitleLists(
    private val db: DSLContext,
    private val groups: UserGroupsLookup,
) {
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
}
