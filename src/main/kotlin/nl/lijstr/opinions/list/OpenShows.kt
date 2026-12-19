package nl.lijstr.opinions.list

import nl.lijstr.catalog.TitleBasics
import nl.lijstr.catalog.TitleKind
import nl.lijstr.groups.GroupLists
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.ViewedGroup
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.opinions.calculation.Answer
import nl.lijstr.opinions.write.ImportHints
import org.springframework.stereotype.Component

/**
 * Openstaand's series tab: shows on the group list you haven't answered that someone you see has seen.
 * An imported "seen" counts until they answer here, yours too (Leon, 17 Dec): nobody's series are filled
 * in yet after the import.
 */
@Component
class OpenShows(
    private val groupLists: GroupLists,
    private val visibility: VisibilityService,
    private val opinions: GroupOpinionReads,
    private val basics: TitleBasics,
    private val hints: ImportHints,
) {
    fun of(
        group: ViewedGroup,
        viewer: Long,
    ): List<OpenEntry> {
        if (!group.showsEnabled) return emptyList()
        val listed = groupLists.titles(group.ref.id).map { it.titleId }
        val shows = basics.kinds(listed).filterValues { it == TitleKind.SHOW }.keys
        val others = visibility.visibleOwners(viewer, ContentKind.SHOWS, group.ref.id) - viewer
        val ops = opinions.read(shows, others + viewer, membersOnly = group.member).ops
        val before = hints.seenBy(others + viewer, shows)
        return shows
            .mapNotNull { id ->
                val answers = ops[id].orEmpty().associate { it.u to it.a }
                val once = before[id].orEmpty()
                val saw = { u: Long ->
                    when (answers[u] ?: Answer.NONE) {
                        Answer.YES -> true
                        Answer.NONE -> u in once
                        else -> false
                    }
                }
                val open = (answers[viewer] ?: Answer.NONE) == Answer.NONE
                val seenBy = others.count(saw)
                OpenEntry(id, seenBy, null).takeIf { open && (seenBy > 0 || saw(viewer)) }
            }.sortedWith(compareByDescending<OpenEntry> { it.seenBy }.thenBy { it.id })
    }
}
