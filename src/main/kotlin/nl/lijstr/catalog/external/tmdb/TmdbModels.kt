package nl.lijstr.catalog.external.tmdb

import com.fasterxml.jackson.annotation.JsonProperty

// Only the fields we use; the mapper ignores the rest. Names follow TMDB (snake_case on the wire).

data class TmdbFindResult(
    val movieResults: List<TmdbListItem> = emptyList(),
    val tvResults: List<TmdbListItem> = emptyList(),
)

/** A search, find or credits row: movie rows carry `title`, show rows carry `name`. */
data class TmdbListItem(
    val id: Long,
    val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    val originalTitle: String? = null,
    val originalName: String? = null,
    val originalLanguage: String? = null,
    val releaseDate: String? = null,
    val firstAirDate: String? = null,
    val posterPath: String? = null,
    val profilePath: String? = null,
    val popularity: Double? = null,
    val character: String? = null,
    val job: String? = null,
)

data class TmdbPersonHit(
    val id: Long,
    val name: String,
    val profilePath: String? = null,
    /** "Acting", "Directing", "Writing"... */
    val knownForDepartment: String? = null,
    val knownFor: List<TmdbListItem> = emptyList(),
    val adult: Boolean? = null,
)

data class TmdbPage<T>(
    val page: Int = 1,
    val totalPages: Int = 1,
    val results: List<T> = emptyList(),
)

data class TmdbChange(
    val id: Long,
    val adult: Boolean? = null,
)

data class TmdbGenre(
    val id: Int,
    val name: String,
)

data class TmdbGenreList(
    val genres: List<TmdbGenre> = emptyList(),
)

data class TmdbMovie(
    val id: Long,
    val imdbId: String? = null,
    val title: String,
    val originalTitle: String,
    val originalLanguage: String,
    val overview: String? = null,
    val tagline: String? = null,
    val releaseDate: String? = null,
    val runtime: Int? = null,
    val status: String? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val genres: List<TmdbGenre> = emptyList(),
    val credits: TmdbCredits? = null,
    val videos: TmdbVideos? = null,
    val images: TmdbImages? = null,
    @param:JsonProperty("watch/providers") val watchProviders: TmdbWatchProviders? = null,
    val externalIds: TmdbExternalIds? = null,
    val releaseDates: TmdbReleaseDates? = null,
    val translations: TmdbTranslations? = null,
)

data class TmdbShow(
    val id: Long,
    val name: String,
    val originalName: String,
    val originalLanguage: String,
    val overview: String? = null,
    val tagline: String? = null,
    val firstAirDate: String? = null,
    val lastAirDate: String? = null,
    val status: String? = null,
    val type: String? = null,
    val episodeRunTime: List<Int> = emptyList(),
    val numberOfSeasons: Int? = null,
    val numberOfEpisodes: Int? = null,
    val inProduction: Boolean? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val genres: List<TmdbGenre> = emptyList(),
    val createdBy: List<TmdbCastMember> = emptyList(),
    val seasons: List<TmdbSeasonSummary> = emptyList(),
    val networks: List<TmdbNetwork> = emptyList(),
    val nextEpisodeToAir: TmdbEpisode? = null,
    val lastEpisodeToAir: TmdbEpisode? = null,
    val credits: TmdbCredits? = null,
    val videos: TmdbVideos? = null,
    val images: TmdbImages? = null,
    @param:JsonProperty("watch/providers") val watchProviders: TmdbWatchProviders? = null,
    val externalIds: TmdbExternalIds? = null,
    val contentRatings: TmdbContentRatings? = null,
    val translations: TmdbTranslations? = null,
)

data class TmdbNetwork(
    val id: Int,
    val name: String,
    val logoPath: String? = null,
)

data class TmdbSeasonSummary(
    val id: Long,
    val seasonNumber: Int,
    val name: String? = null,
    val airDate: String? = null,
    val episodeCount: Int? = null,
    val posterPath: String? = null,
    val voteAverage: Double? = null,
)

data class TmdbSeason(
    val id: Long,
    val seasonNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    val airDate: String? = null,
    val posterPath: String? = null,
    val episodes: List<TmdbEpisode> = emptyList(),
)

data class TmdbEpisode(
    val id: Long,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    val airDate: String? = null,
    val runtime: Int? = null,
    val stillPath: String? = null,
    val voteAverage: Double? = null,
    val voteCount: Int? = null,
)

data class TmdbCredits(
    val cast: List<TmdbCastMember> = emptyList(),
    val crew: List<TmdbCastMember> = emptyList(),
)

/** Cast and crew rows share one shape; crew rows carry `department` + `job`, cast rows `character` + `order`. */
data class TmdbCastMember(
    val id: Long,
    val name: String,
    val profilePath: String? = null,
    val character: String? = null,
    val order: Int? = null,
    val department: String? = null,
    val job: String? = null,
)

data class TmdbVideos(
    val results: List<TmdbVideo> = emptyList(),
)

data class TmdbVideo(
    val key: String,
    val site: String,
    val type: String,
    @param:JsonProperty("iso_639_1") val language: String? = null,
    val official: Boolean = false,
    val publishedAt: String? = null,
)

data class TmdbImages(
    val logos: List<TmdbImage> = emptyList(),
)

data class TmdbImage(
    val filePath: String,
    @param:JsonProperty("iso_639_1") val language: String? = null,
    val voteAverage: Double = 0.0,
)

data class TmdbWatchProviders(
    val results: Map<String, TmdbCountryProviders> = emptyMap(),
)

data class TmdbCountryProviders(
    val flatrate: List<TmdbProvider> = emptyList(),
    val rent: List<TmdbProvider> = emptyList(),
    val buy: List<TmdbProvider> = emptyList(),
    val free: List<TmdbProvider> = emptyList(),
    val ads: List<TmdbProvider> = emptyList(),
)

data class TmdbProvider(
    val providerId: Int,
    val providerName: String,
    val logoPath: String? = null,
    val displayPriority: Int? = null,
)

data class TmdbExternalIds(
    val imdbId: String? = null,
    val tvdbId: Long? = null,
)

data class TmdbReleaseDates(
    val results: List<TmdbCountryReleases> = emptyList(),
)

data class TmdbCountryReleases(
    @param:JsonProperty("iso_3166_1") val country: String,
    val releaseDates: List<TmdbRelease> = emptyList(),
)

data class TmdbRelease(
    val certification: String? = null,
    val releaseDate: String? = null,
    val type: Int? = null,
)

data class TmdbContentRatings(
    val results: List<TmdbContentRating> = emptyList(),
)

data class TmdbContentRating(
    @param:JsonProperty("iso_3166_1") val country: String,
    val rating: String? = null,
)

data class TmdbTranslations(
    val translations: List<TmdbTranslation> = emptyList(),
)

data class TmdbTranslation(
    @param:JsonProperty("iso_3166_1") val country: String,
    @param:JsonProperty("iso_639_1") val language: String,
    val data: TmdbTranslationData = TmdbTranslationData(),
)

data class TmdbTranslationData(
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    val tagline: String? = null,
)

data class TmdbEpisodeGroupList(
    val results: List<TmdbEpisodeGroupSummary> = emptyList(),
)

/** `type`: 1 original air date, 2 absolute, 3 DVD, 4 digital, 5 story arc, 6 production, 7 TV. */
data class TmdbEpisodeGroupSummary(
    val id: String,
    val name: String,
    val type: Int,
    val groupCount: Int = 0,
    val episodeCount: Int = 0,
    val description: String? = null,
)

data class TmdbEpisodeGroup(
    val id: String,
    val name: String,
    val type: Int,
    val groups: List<TmdbEpisodeGroupPart> = emptyList(),
)

/** A "season" of the group, [order] its position. */
data class TmdbEpisodeGroupPart(
    val id: String,
    val name: String,
    val order: Int,
    val episodes: List<TmdbEpisodeGroupEpisode> = emptyList(),
)

/** An episode by its aired season and number; [order] is its place in the part, from 0. */
data class TmdbEpisodeGroupEpisode(
    val id: Long,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val order: Int,
)
