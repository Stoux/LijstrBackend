package nl.lijstr.catalog.sync

import nl.lijstr.platform.jooq.Tables.GENRE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component

/** TMDB genres with their Dutch and English names. */
@Component
class GenreStore(
    private val dsl: DSLContext,
) {
    fun known(): Set<Int> =
        dsl
            .select(GENRE.ID)
            .from(GENRE)
            .fetch(GENRE.ID)
            .filterNotNull()
            .toSet()

    /** Genre id to (nl, en) name. */
    fun upsert(names: Map<Int, Pair<String, String>>) {
        if (names.isEmpty()) return
        names.entries
            .fold(dsl.insertInto(GENRE, GENRE.ID, GENRE.NAME_NL, GENRE.NAME_EN)) { q, (id, n) ->
                q.values(id, n.first, n.second)
            }.onConflict(GENRE.ID)
            .doUpdate()
            .set(GENRE.NAME_NL, DSL.excluded(GENRE.NAME_NL))
            .set(GENRE.NAME_EN, DSL.excluded(GENRE.NAME_EN))
            .execute()
    }
}
