package nl.lijstr.opinions.title

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.catalog.CastMember
import nl.lijstr.catalog.CrewMember
import nl.lijstr.catalog.ProviderOffer
import nl.lijstr.catalog.TitleDetailMeta
import nl.lijstr.catalog.VideoRef
import java.time.LocalDate

/** The catalog block of the title page, in the API's own shape. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleMeta(
    val id: Long,
    /** movie or show. */
    val kind: String,
    val title: String,
    val subtitle: String?,
    val originalTitle: String,
    /** ISO 639-1, e.g. "en". */
    val originalLanguage: String?,
    val year: Int?,
    val releaseDate: LocalDate?,
    val runtime: Int?,
    val overview: String?,
    val tagline: String?,
    val certification: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val genres: List<String>,
    val imdb: Double?,
    val imdbVotes: Int?,
    val mc: Int?,
    val rt: Int?,
    val letterboxd: Double?,
    val providers: List<ProviderOffer>,
    val cast: List<CastMember>,
    val crew: List<CrewMember>,
    val videos: List<VideoRef>,
) {
    companion object {
        fun of(meta: TitleDetailMeta) =
            TitleMeta(
                id = meta.card.id,
                kind = meta.card.kind.db,
                title = meta.card.title,
                subtitle = meta.card.subtitle,
                originalTitle = meta.originalTitle,
                originalLanguage = meta.originalLanguage,
                year = meta.card.year,
                releaseDate = meta.releaseDate,
                runtime = meta.card.runtime,
                overview = meta.overview,
                tagline = meta.tagline,
                certification = meta.certification,
                poster = meta.card.poster,
                backdrop = meta.backdrop,
                logo = meta.logo,
                genres = meta.genres.map { it.name },
                imdb = meta.imdb?.rating?.toDouble(),
                imdbVotes = meta.imdb?.votes,
                mc = meta.mc,
                rt = meta.rt,
                letterboxd = meta.letterboxd?.toDouble(),
                providers = meta.providers,
                cast = meta.cast,
                crew = meta.crew,
                videos = meta.videos,
            )
    }
}
