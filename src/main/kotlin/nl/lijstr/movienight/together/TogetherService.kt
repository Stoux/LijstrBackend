package nl.lijstr.movienight.together

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.groups.permission.ContentKind
import nl.lijstr.groups.permission.VisibilityService
import nl.lijstr.identity.UserDirectory
import nl.lijstr.identity.UserGroupsLookup
import nl.lijstr.identity.UserRef
import nl.lijstr.movienight.calculation.RoomExpected
import nl.lijstr.movienight.calculation.Together
import nl.lijstr.movienight.calculation.TogetherTitle
import nl.lijstr.movienight.read.RoomReads
import nl.lijstr.movienight.session.FilmCard
import nl.lijstr.movienight.session.NightViews
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import org.springframework.stereotype.Service

data class TogetherResponse(
    /** You first, then the others in the order asked; bit i of a mask is `users[i]`. */
    val users: List<UserRef>,
    val titles: List<TogetherTitle>,
    /** Titles per exact combination (mask), for the Venn. */
    val counts: Map<Int, Int>,
    val cards: Map<Long, FilmCard>,
)

/** Samen kijken: the films you and the people you pick want and none of you saw. */
@Service
class TogetherService(
    private val reads: RoomReads,
    private val groups: UserGroupsLookup,
    private val visibility: VisibilityService,
    private val users: UserDirectory,
    private val catalog: Catalog,
    private val views: NightViews,
) {
    fun of(
        viewer: Long,
        others: List<Long>,
    ): TogetherResponse {
        val sharers =
            groups.groupsOf(viewer).flatMap { visibility.sharedOwners(ContentKind.MOVIES, it.id, true) }.toSet() +
                viewer
        val picked = (listOf(viewer) + others).distinct()
        val allowed = picked.size <= Together.MAX_PEOPLE && picked.all { it in sharers }
        if (!allowed) throw ApiException(ErrorCode.NOT_FOUND)
        val wants = reads.wants(picked)
        val seen = reads.seen(picked, wants.keys)
        val meta = catalog.listMeta(wants.keys, Lang.NL).titles
        val imdb = meta.mapValues { it.value.imdb?.toDouble() }
        val expected = RoomExpected.of(picked, sharers, reads.filmScores(sharers), imdb)
        val titles = Together.of(picked, wants.filterKeys { it in meta }, seen, expected)
        val refs = users.refs(picked).associateBy { it.id }
        return TogetherResponse(
            users = picked.mapNotNull { refs[it] },
            titles = titles,
            counts = Together.counts(titles),
            cards = views.cards(titles.mapTo(mutableSetOf()) { it.titleId }),
        )
    }
}
