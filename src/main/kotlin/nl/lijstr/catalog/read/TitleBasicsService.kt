package nl.lijstr.catalog.read

import nl.lijstr.catalog.TitleBasics
import nl.lijstr.catalog.TitleKind
import nl.lijstr.platform.jooq.Tables.TITLE
import org.jooq.DSLContext
import org.springframework.stereotype.Service

@Service
class TitleBasicsService(
    private val dsl: DSLContext,
) : TitleBasics {
    override fun kinds(ids: Collection<Long>): Map<Long, TitleKind> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .select(TITLE.ID, TITLE.KIND)
                .from(TITLE)
                .where(TITLE.ID.`in`(ids.toSet()))
                .fetch()
                .associate { it.value1() to TitleKind.of(it.value2()) }
        }

    override fun imdb(ids: Collection<Long>): Map<Long, Double> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .select(TITLE.ID, TITLE.IMDB_RATING)
                .from(TITLE)
                .where(TITLE.ID.`in`(ids.toSet()).and(TITLE.IMDB_RATING.isNotNull))
                .fetch()
                .associate { it.value1() to it.value2().toDouble() }
        }
}
