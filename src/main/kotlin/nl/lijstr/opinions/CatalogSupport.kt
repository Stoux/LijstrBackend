package nl.lijstr.opinions

import nl.lijstr.catalog.Catalog
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleMerges
import nl.lijstr.identity.UserDirectory
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode

/** The text language for a viewer: their UI language, else `?lang=`, else Dutch. */
fun UserDirectory.langFor(
    viewer: Long?,
    requested: String? = null,
): Lang = if ((viewer?.let(::uiLang) ?: requested) == "en") Lang.EN else Lang.NL

/** 410 `title_merged` with the id that lives on, for a merged-away duplicate (old links, bookmarks). */
fun TitleMerges.requireLive(titleId: Long) {
    redirect(titleId)?.let { throw ApiException(ErrorCode.TITLE_MERGED, "Merged into $it", redirect = it) }
}

/** 404 unless the catalog knows [titleId]. */
fun Catalog.requireTitle(titleId: Long) {
    if (titleId !in listMeta(listOf(titleId), Lang.EN).titles) throw ApiException(ErrorCode.NOT_FOUND)
}
