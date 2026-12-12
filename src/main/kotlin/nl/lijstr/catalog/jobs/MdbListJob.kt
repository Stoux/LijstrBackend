package nl.lijstr.catalog.jobs

import nl.lijstr.catalog.TitleKind
import nl.lijstr.catalog.TitlesRefreshed
import nl.lijstr.catalog.external.mdblist.MdbListClient
import nl.lijstr.catalog.external.mdblist.MdbListKind
import nl.lijstr.catalog.external.mdblist.MdbListQuotaException
import nl.lijstr.catalog.external.mdblist.MdbListScores
import nl.lijstr.platform.jooq.Tables.SCORE_HISTORY
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * Nightly critic scores from MDBList inside the daily budget: titles without MDBList data first,
 * then a lane for new and recent titles (daily), then the oldest lookups (weekly). Changed values
 * go to `score_history`. Off without `MDBLIST_API_KEY`.
 */
@Component
class MdbListJob(
    private val dsl: DSLContext,
    private val mdblist: MdbListClient,
    private val events: ApplicationEventPublisher,
) {
    internal var clock: Clock = Clock.systemUTC()

    fun run(): Map<String, Any> {
        if (!mdblist.enabled) return mapOf("skipped" to "no MDBList key")
        val now = OffsetDateTime.now(clock)
        val capacity = mdblist.remainingToday() * MdbListClient.BATCH_SIZE
        val recent =
            TITLE.CREATED_AT
                .gt(
                    now.minusDays(RECENT_DAYS),
                ).or(TITLE.RELEASE_DATE.gt(LocalDate.now(clock).minusDays(RECENT_DAYS)))
        val due =
            TITLE.MDBLIST_AT.isNull
                .or(recent.and(TITLE.MDBLIST_AT.lt(now.minusHours(DAY_HOURS))))
                .or(TITLE.MDBLIST_AT.lt(now.minusDays(WEEK_DAYS)))
        val titles =
            dsl
                .select(TITLE.ID, TITLE.KIND, TITLE.TMDB_ID, TITLE.METACRITIC, TITLE.RT, TITLE.LETTERBOXD)
                .from(TITLE)
                .where(due)
                .orderBy(TITLE.MDBLIST_AT.asc().nullsFirst(), DSL.`when`(recent, 0).otherwise(1), TITLE.ID)
                .limit(capacity)
                .fetch()
                .map {
                    Current(
                        it.value1()!!,
                        TitleKind.of(it.value2()!!),
                        it.value3()!!.toLong(),
                        it.value4(),
                        it.value5(),
                        it.value6(),
                    )
                }
        var looked = 0
        var changed = 0
        try {
            titles.groupBy { it.kind }.forEach { (kind, group) ->
                group.chunked(MdbListClient.BATCH_SIZE).forEach { chunk ->
                    val scores =
                        mdblist.scores(
                            if (kind ==
                                TitleKind.MOVIE
                            ) {
                                MdbListKind.MOVIE
                            } else {
                                MdbListKind.SHOW
                            },
                            chunk.map { it.tmdbId },
                        )
                    changed += store(chunk, scores.associateBy { it.tmdbId }, now)
                    looked += chunk.size
                    events.publishEvent(TitlesRefreshed(chunk.map { it.id }.toSet()))
                }
            }
        } catch (_: MdbListQuotaException) {
            // Out of budget for today; tomorrow continues where this stopped.
        }
        return mapOf("looked" to looked, "changed" to changed, "due" to titles.size)
    }

    /** Stamps every asked title (found or not), so a title MDBList doesn't know can't block the queue. */
    private fun store(
        chunk: List<Current>,
        scores: Map<Long?, MdbListScores>,
        now: OffsetDateTime,
    ): Int {
        var changed = 0
        dsl.transaction { tx ->
            val db = tx.dsl()
            chunk.forEach { t ->
                val s = scores[t.tmdbId]
                val metacritic = s?.metacritic?.toShort() ?: t.metacritic
                val rt = s?.rottenTomatoes?.toShort() ?: t.rt
                val letterboxd = s?.letterboxd ?: t.letterboxd
                db
                    .update(TITLE)
                    .set(TITLE.METACRITIC, metacritic)
                    .set(TITLE.RT, rt)
                    .set(TITLE.LETTERBOXD, letterboxd)
                    .set(TITLE.MDBLIST_AT, now)
                    .where(TITLE.ID.eq(t.id))
                    .execute()
                listOf(
                    Triple("metacritic", t.metacritic?.toBigDecimal(), metacritic?.toBigDecimal()),
                    Triple("rt", t.rt?.toBigDecimal(), rt?.toBigDecimal()),
                    Triple("letterboxd", t.letterboxd, letterboxd),
                ).filter { (_, old, new) -> new != null && (old == null || old.compareTo(new) != 0) }
                    .forEach { (source, _, new) ->
                        db
                            .insertInto(SCORE_HISTORY)
                            .set(SCORE_HISTORY.TITLE_ID, t.id)
                            .set(SCORE_HISTORY.SOURCE, source)
                            .set(SCORE_HISTORY.VALUE, new)
                            .execute()
                        changed++
                    }
            }
        }
        return changed
    }

    private fun Short.toBigDecimal() = BigDecimal.valueOf(toLong())

    private data class Current(
        val id: Long,
        val kind: TitleKind,
        val tmdbId: Long,
        val metacritic: Short?,
        val rt: Short?,
        val letterboxd: BigDecimal?,
    )

    private companion object {
        const val RECENT_DAYS = 90L
        const val DAY_HOURS = 23L
        const val WEEK_DAYS = 7L
    }
}
