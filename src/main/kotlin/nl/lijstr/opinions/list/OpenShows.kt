package nl.lijstr.opinions.list

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.opinions.calculation.Answer
import org.springframework.stereotype.Component

/** Openstaand's series tab: shows on the group list you haven't answered that someone you see has seen. */
@Component
class OpenShows(
    private val groupLists: GroupLists,
    private val visibility: VisibilityService,
    private val opinions: GroupOpinionReads,
    private val catalog: Catalog,
) {
    fun of(
        group: ViewedGroup,
        viewer: Long,
    ): List<OpenEntry> {
        if (!group.showsEnabled) return emptyList()
        val listed = groupLists.titles(group.ref.id).map { it.titleId }
        val shows =
            catalog
                .listMeta(listed, Lang.EN)
                .titles
                .filterValues { it.kind == TitleKind.SHOW }
                .keys
        val others = visibility.visibleOwners(viewer, ContentKind.SHOWS, group.ref.id) - viewer
        val ops = opinions.read(shows, others + viewer, membersOnly = group.member).ops
        return shows
            .mapNotNull { id ->
                val all = ops[id].orEmpty()
                val mine = all.firstOrNull { it.u == viewer }?.a ?: Answer.NONE
                val seenBy = all.count { it.u != viewer && it.a == Answer.YES }
                OpenEntry(id, seenBy, null).takeIf { mine == Answer.NONE && seenBy > 0 }
            }.sortedWith(compareByDescending<OpenEntry> { it.seenBy }.thenBy { it.id })
    }
}
