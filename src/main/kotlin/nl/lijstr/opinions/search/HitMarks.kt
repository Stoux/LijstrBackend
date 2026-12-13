package nl.lijstr.opinions.search

import nl.lijstr.groups.GroupLists
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.list.GroupOpinionReads
import nl.lijstr.opinions.taste.Taste
import org.springframework.stereotype.Component

/** What's yours about a hit: which of your groups list it, your answer, Verwacht. */
@Component
class HitMarks(
    private val groups: UserGroupsLookup,
    private val groupLists: GroupLists,
    private val opinions: GroupOpinionReads,
    private val taste: Taste,
) {
    fun mark(
        viewer: Long,
        hits: List<TitleHit>,
        withExpected: Boolean = true,
    ): List<TitleHit> {
        val ids = hits.mapNotNull { it.id }
        if (ids.isEmpty()) return hits
        val listed = groupLists.listing(ids, groups.groupsOf(viewer).map { it.id })
        val mine = opinions.read(ids, listOf(viewer), membersOnly = true).ops
        val expected = if (withExpected) taste.expected(viewer, ids) else emptyMap()
        return hits.map { hit ->
            val id = hit.id ?: return@map hit
            hit.copy(onGroupLists = listed[id].orEmpty(), mine = mine[id]?.firstOrNull(), expected = expected[id])
        }
    }
}
