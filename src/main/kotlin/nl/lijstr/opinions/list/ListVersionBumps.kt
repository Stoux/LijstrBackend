package nl.lijstr.opinions.list

import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.integrations.PlaybackLogged
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.cache.ContentVersions
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
class ListVersionBumps(
    private val groups: UserGroupsLookup,
    private val versions: ContentVersions,
) {
    /** Someone's opinion shows in every group they're in, so all those lists change. */
    @EventListener
    fun on(event: OpinionChanged) = versions.bump(groups.groupsOf(event.userId).map { it.id })

    /** A confirmed playback writes watches and title state behind the opinions API. */
    @EventListener
    fun on(event: PlaybackLogged) = versions.bump(groups.groupsOf(event.userId).map { it.id })

    /** Catalog jobs send one batched event per run; any list may hold those titles. */
    @EventListener(TitlesRefreshed::class)
    fun onCatalogRefresh() = versions.bumpAll()
}
