package nl.lijstr.admin.titles

import nl.lijstr.catalog.CatalogSync
import nl.lijstr.catalog.CatalogTitles
import nl.lijstr.catalog.Lang
import nl.lijstr.catalog.TitleMerges
import nl.lijstr.catalog.TitleSummary
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.opinions.OpinionChanged
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.audit.AuditUndo
import nl.lijstr.platform.audit.Audited
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.DUPLICATE_DISMISSAL
import nl.lijstr.platform.jooq.Tables.RATING
import nl.lijstr.platform.jooq.Tables.TITLE
import nl.lijstr.platform.jooq.Tables.TITLE_MERGE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

data class DuplicateTitle(
    val title: TitleSummary,
    /** Latest scores on it. */
    val ratings: Int,
)

data class Duplicate(
    val a: DuplicateTitle,
    val b: DuplicateTitle,
    /** `imdb` (same IMDb id) or `title_year` (same original title and year). */
    val why: String,
)

data class MergeResult(
    val keep: TitleSummary,
    /** Rows moved per table. */
    val moved: Map<String, Int>,
)

const val MERGE = "title.merge"
const val REMATCH = "title.rematch"

/** Admin "Titels": duplicates, merging, wrong matches and a refresh from TMDB. */
@Service
class TitleAdmin(
    private val db: DSLContext,
    private val merger: TitleMerger,
    private val merges: TitleMerges,
    private val sync: CatalogSync,
    private val titles: CatalogTitles,
    private val audit: AuditLog,
    private val events: ApplicationEventPublisher,
) {
    /** Films that look like the same one, minus pairs marked "Geen dubbele" and merged-away ones. */
    fun duplicates(): List<Duplicate> {
        val a = TITLE.`as`("a")
        val b = TITLE.`as`("b")
        val live = { t: org.jooq.Field<Long?> ->
            DSL.notExists(DSL.selectOne().from(TITLE_MERGE).where(TITLE_MERGE.DROPPED_ID.eq(t)))
        }
        val notDismissed =
            DSL.notExists(
                DSL
                    .selectOne()
                    .from(
                        DUPLICATE_DISMISSAL,
                    ).where(DUPLICATE_DISMISSAL.TITLE_A.eq(a.ID), DUPLICATE_DISMISSAL.TITLE_B.eq(b.ID)),
            )
        // Two plain equi-joins (hash joins) instead of one join on "imdb OR title + year", which
        // compares every pair of films (~0.5 s at 2,000 films).
        val pairsOn = { match: org.jooq.Condition ->
            db
                .select(a.ID, b.ID)
                .from(a)
                .join(b)
                .on(a.ID.lt(b.ID), match)
                .where(a.KIND.eq(MOVIE), b.KIND.eq(MOVIE), live(a.ID), live(b.ID), notDismissed)
                .fetch { it.value1()!! to it.value2()!! }
        }
        val byImdb = pairsOn(a.IMDB_ID.eq(b.IMDB_ID)).toSet()
        val byTitle =
            pairsOn(DSL.lower(a.ORIGINAL_TITLE).eq(DSL.lower(b.ORIGINAL_TITLE)).and(a.YEAR.eq(b.YEAR)))
        val pairs =
            (
                byImdb.map { Triple(it.first, it.second, "imdb") } +
                    byTitle.filter { it !in byImdb }.map { Triple(it.first, it.second, "title_year") }
            ).sortedWith(compareBy({ it.first }, { it.second }))
        val ids = pairs.flatMap { listOf(it.first, it.second) }.toSet()
        val summaries = titles.summaries(ids, Lang.NL)
        val counts =
            db
                .select(RATING.TITLE_ID, DSL.count())
                .from(RATING)
                .where(RATING.TITLE_ID.`in`(ids), RATING.LATEST.isTrue, RATING.SEASON_ID.isNull)
                .groupBy(RATING.TITLE_ID)
                .fetchMap({ it.value1()!! }, { it.value2()!! })
        return pairs.mapNotNull { (x, y, why) ->
            val sx = summaries[x] ?: return@mapNotNull null
            val sy = summaries[y] ?: return@mapNotNull null
            Duplicate(DuplicateTitle(sx, counts[x] ?: 0), DuplicateTitle(sy, counts[y] ?: 0), why)
        }
    }

    /** "Geen dubbele". */
    fun dismiss(
        a: Long,
        b: Long,
        adminId: Long,
    ) {
        db
            .insertInto(DUPLICATE_DISMISSAL)
            .set(DUPLICATE_DISMISSAL.TITLE_A, minOf(a, b))
            .set(DUPLICATE_DISMISSAL.TITLE_B, maxOf(a, b))
            .set(DUPLICATE_DISMISSAL.DISMISSED_BY, adminId)
            .onConflictDoNothing()
            .execute()
    }

    @Transactional
    fun merge(
        keep: Long,
        drop: Long,
        adminId: Long,
    ): MergeResult {
        requireMergeable(keep, drop)
        val record = merger.merge(keep, drop)
        merges.record(drop, keep, merger.write(record), adminId)
        changed(record)
        audit.record(
            adminId,
            MERGE,
            AuditTarget("title", keep),
            before = mapOf("dropped" to drop),
            after = mapOf("kept" to keep, "moved" to record.tables.associate { it.table to it.moved.size }),
        )
        return MergeResult(
            titles.summaries(listOf(keep), Lang.NL).getValue(keep),
            record.tables.associate {
                it.table to
                    it.moved.size
            },
        )
    }

    /** Undo of a merge, from its record; a clash with data added since rolls it back whole. */
    @Transactional
    fun unmerge(drop: Long) {
        val record = merges.moved(drop)?.let(merger::read) ?: throw ApiException(ErrorCode.CONFLICT)
        merges.remove(drop)
        merger.unmerge(record)
        changed(record)
    }

    @Transactional
    fun rematch(
        titleId: Long,
        tmdbId: Long,
        adminId: Long,
    ): TitleSummary {
        val old = sync.rematch(titleId, tmdbId)
        if (old != tmdbId) {
            audit.record(
                adminId,
                REMATCH,
                AuditTarget("title", titleId),
                before = mapOf("tmdbId" to old),
                after =
                    mapOf("tmdbId" to tmdbId),
            )
        }
        return summary(titleId)
    }

    fun refresh(titleId: Long): TitleSummary {
        if (!sync.refresh(titleId)) throw ApiException(ErrorCode.NOT_FOUND)
        return summary(titleId)
    }

    private fun summary(titleId: Long) =
        titles.summaries(listOf(titleId), Lang.NL)[titleId] ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun requireMergeable(
        keep: Long,
        drop: Long,
    ) {
        val kinds =
            db
                .select(
                    TITLE.ID,
                    TITLE.KIND,
                ).from(TITLE)
                .where(TITLE.ID.`in`(keep, drop))
                .fetchMap(TITLE.ID, TITLE.KIND)
        if (keep == drop || kinds.size != 2 ||
            kinds.values.any { it != MOVIE }
        ) {
            throw ApiException(ErrorCode.BAD_REQUEST)
        }
        if (merges.isMerged(keep) || merges.isMerged(drop)) throw ApiException(ErrorCode.CONFLICT)
    }

    /** Caches keyed on titles and opinions (lists, stats, Verwacht) let go of both. */
    private fun changed(record: MergeRecord) {
        events.publishEvent(TitlesRefreshed(setOf(record.keep, record.drop)))
        record.users.forEach { user ->
            listOf(record.keep, record.drop).forEach { events.publishEvent(OpinionChanged(user, it)) }
        }
    }

    private companion object {
        const val MOVIE = "movie"
    }
}

@Component
class MergeUndo(
    private val admin: TitleAdmin,
) : AuditUndo {
    override val action = MERGE

    override fun undo(
        entry: Audited,
        actorId: Long,
    ) = admin.unmerge((entry.before!!["dropped"] as Number).toLong())
}

@Component
class RematchUndo(
    private val sync: CatalogSync,
) : AuditUndo {
    override val action = REMATCH

    override fun undo(
        entry: Audited,
        actorId: Long,
    ) {
        sync.rematch(entry.target.id!!, (entry.before!!["tmdbId"] as Number).toLong())
    }
}
