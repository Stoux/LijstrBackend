package nl.lijstr.opinions.catalog

import com.fasterxml.jackson.annotation.JsonInclude
import nl.lijstr.platform.jooq.Tables.CREDIT
import nl.lijstr.platform.jooq.Tables.GENRE
import nl.lijstr.platform.jooq.Tables.PERSON
import nl.lijstr.platform.jooq.Tables.PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_GENRE
import nl.lijstr.platform.jooq.Tables.TITLE_PROVIDER
import nl.lijstr.platform.jooq.Tables.TITLE_TEXT
import nl.lijstr.platform.jooq.Tables.VIDEO
import org.jooq.DSLContext
import org.springframework.stereotype.Component
import java.time.LocalDate

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CastMember(
    val personId: Long,
    val tmdbId: Int,
    val name: String,
    val character: String?,
    val profile: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CrewMember(
    val personId: Long,
    val tmdbId: Int,
    val name: String,
    val job: String,
)

data class Offer(
    val id: Int,
    val name: String,
    val logo: String?,
    val offer: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class Video(
    val key: String,
    val lang: String?,
    val kind: String?,
    val official: Boolean,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TitleMeta(
    val id: Long,
    val kind: String,
    val tmdbId: Int,
    val imdbId: String?,
    val title: String,
    val subtitle: String?,
    val originalTitle: String,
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
    val providers: List<Offer>,
    val cast: List<CastMember>,
    val crew: List<CrewMember>,
    val videos: List<Video>,
)

/** Catalog reads for the title page; same stand-in story as [CatalogReads]. */
@Component
class CatalogDetailReads(
    private val db: DSLContext,
) {
    fun title(
        id: Long,
        lang: String,
    ): TitleMeta? {
        val title = db.selectFrom(TITLE).where(TITLE.ID.eq(id)).fetchOne() ?: return null
        val texts =
            db
                .selectFrom(TITLE_TEXT)
                .where(TITLE_TEXT.TITLE_ID.eq(id))
                .fetch()
                .associateBy { it.lang }
        val shown = Display.of(title.originalTitle, texts.mapValues { it.value.title }, lang)
        val own = texts[lang]
        val credits = credits(id)
        return TitleMeta(
            id = id,
            kind = title.kind,
            tmdbId = title.tmdbId,
            imdbId = title.imdbId,
            title = shown.first,
            subtitle = shown.second,
            originalTitle = title.originalTitle,
            year = title.year?.toInt(),
            releaseDate = title.releaseDate,
            runtime = title.runtimeMin,
            overview = own?.overview ?: texts["en"]?.overview,
            tagline = own?.tagline,
            certification = title.nlCertification,
            poster = title.posterPath,
            backdrop = title.backdropPath,
            logo = title.logoPath,
            genres = genres(id, lang),
            imdb = title.imdbRating?.toDouble(),
            imdbVotes = title.imdbVotes,
            mc = title.metacritic?.toInt(),
            rt = title.rt?.toInt(),
            letterboxd = title.letterboxd?.toDouble(),
            providers = offers(id),
            cast = credits.first,
            crew = credits.second,
            videos = videos(id),
        )
    }

    private fun genres(
        id: Long,
        lang: String,
    ): List<String> =
        db
            .select(GENRE.NAME_NL, GENRE.NAME_EN)
            .from(TITLE_GENRE)
            .join(GENRE)
            .on(GENRE.ID.eq(TITLE_GENRE.GENRE_ID))
            .where(TITLE_GENRE.TITLE_ID.eq(id))
            .fetch { if (lang == "nl") it.value1() else it.value2() }

    private fun offers(id: Long): List<Offer> =
        db
            .select(PROVIDER.ID, PROVIDER.NAME, PROVIDER.LOGO_PATH, TITLE_PROVIDER.OFFER)
            .from(TITLE_PROVIDER)
            .join(PROVIDER)
            .on(PROVIDER.ID.eq(TITLE_PROVIDER.PROVIDER_ID))
            .where(TITLE_PROVIDER.TITLE_ID.eq(id))
            .orderBy(TITLE_PROVIDER.OFFER, PROVIDER.NAME)
            .fetch { Offer(it.value1(), it.value2(), it.value3(), it.value4()) }

    private fun credits(id: Long): Pair<List<CastMember>, List<CrewMember>> {
        val rows =
            db
                .select(
                    CREDIT.ROLE,
                    CREDIT.CHARACTER,
                    CREDIT.ORD,
                    PERSON.ID,
                    PERSON.TMDB_ID,
                    PERSON.NAME,
                    PERSON.PROFILE_PATH,
                ).from(CREDIT)
                .join(PERSON)
                .on(PERSON.ID.eq(CREDIT.PERSON_ID))
                .where(CREDIT.TITLE_ID.eq(id))
                .orderBy(CREDIT.ORD.nullsLast(), CREDIT.ID)
                .fetch()
        val cast =
            rows
                .filter { it.value1() == "cast" }
                .take(TOP_CAST)
                .map { CastMember(it.value4(), it.value5(), it.value6(), it.value2(), it.value7()) }
        val crew =
            rows
                .filter { it.value1() != "cast" }
                .map { CrewMember(it.value4(), it.value5(), it.value6(), it.value1()) }
        return cast to crew
    }

    private fun videos(id: Long): List<Video> =
        db
            .selectFrom(VIDEO)
            .where(VIDEO.TITLE_ID.eq(id))
            .orderBy(VIDEO.OFFICIAL.desc(), VIDEO.ID)
            .fetch { Video(it.youtubeKey, it.lang, it.kind, it.official) }

    private companion object {
        const val TOP_CAST = 20
    }
}
