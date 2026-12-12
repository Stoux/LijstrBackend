package nl.lijstr.catalog.sync

import nl.lijstr.catalog.external.tmdb.TmdbCastMember
import nl.lijstr.catalog.external.tmdb.TmdbCountryProviders
import nl.lijstr.catalog.external.tmdb.TmdbCredits
import nl.lijstr.catalog.external.tmdb.TmdbImage
import nl.lijstr.catalog.external.tmdb.TmdbImages
import nl.lijstr.catalog.external.tmdb.TmdbVideos

/** The appended parts of a TMDB title: logo, credits, trailers and NL providers. */
object TmdbMedia {
    private val VIDEO_KINDS = setOf("Trailer", "Teaser")
    private val LOGO_LANGUAGES = listOf("en", null, "nl")

    /** English logo first, then a textless one, then Dutch; the best voted within a language. */
    fun logo(images: TmdbImages?): String? {
        fun rank(image: TmdbImage) = LOGO_LANGUAGES.indexOf(image.language).takeIf { it >= 0 } ?: LOGO_LANGUAGES.size
        return images
            ?.logos
            ?.sortedWith(compareBy(::rank).thenByDescending { it.voteAverage })
            ?.firstOrNull()
            ?.filePath
    }

    fun credits(
        credits: TmdbCredits?,
        createdBy: List<TmdbCastMember>,
    ): List<CreditSnapshot> {
        val cast =
            credits?.cast.orEmpty().map {
                CreditSnapshot(
                    it.id.toInt(),
                    it.name,
                    it.profilePath,
                    CreditRole.CAST,
                    it.character.blankToNull(),
                    it.order,
                )
            }
        val crew = credits?.crew.orEmpty()
        val directors = crew.filter { it.job == "Director" }.crewCredits(CreditRole.DIRECTOR)
        val writers = crew.filter { it.department == "Writing" }.crewCredits(CreditRole.WRITER)
        return cast + directors + writers + createdBy.crewCredits(CreditRole.CREATOR)
    }

    fun videos(videos: TmdbVideos?): List<VideoSnapshot> =
        videos
            ?.results
            .orEmpty()
            .filter { it.site == "YouTube" && it.type in VIDEO_KINDS }
            .distinctBy { it.key }
            .map { VideoSnapshot(it.key, it.language.blankToNull(), it.type.lowercase(), it.official) }

    /** Ads-supported offers count as free. */
    fun providers(nl: TmdbCountryProviders?): List<ProviderSnapshot> {
        if (nl == null) return emptyList()
        val offers = mapOf("flatrate" to nl.flatrate, "rent" to nl.rent, "buy" to nl.buy, "free" to nl.free + nl.ads)
        return offers
            .flatMap { (offer, list) ->
                list.map { ProviderSnapshot(it.providerId, it.providerName, it.logoPath, offer) }
            }.distinctBy { it.id to it.offer }
    }

    private fun List<TmdbCastMember>.crewCredits(role: CreditRole) =
        distinctBy { it.id }.map { CreditSnapshot(it.id.toInt(), it.name, it.profilePath, role, null, null) }
}

internal fun String?.blankToNull() = this?.takeIf { it.isNotBlank() }
