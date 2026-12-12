package nl.lijstr.opinions.list

import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.cache.ContentVersions
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/** Someone's opinion shows in every group they're in, so all those lists change. */
@Component
class ListVersionBumps(
    private val groups: UserGroupsLookup,
    private val versions: ContentVersions,
) {
    @EventListener
    fun on(event: OpinionChanged) = versions.bump(groups.groupsOf(event.userId).map { it.id })
}
