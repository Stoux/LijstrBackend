package nl.lijstr.opinions

import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class MergedTitleIntegrationTest : IntegrationTest() {
    @Test
    fun `a merged-away title or show answers with the one that lives on`() {
        val me = fixtures.user()
        val dropped = fixtures.movie("Dubbel")
        val kept = fixtures.movie("Origineel")
        val oldShow = fixtures.show("Dubbele serie")
        val show = fixtures.show("Echte serie")
        listOf(dropped to kept, oldShow.id to show.id).forEach { (from, to) ->
            db.execute(
                "insert into title_merge (dropped_id, kept_id, moved, merged_at) values ($from, $to, '{}', now())",
            )
        }
        val api = loggedIn(me)

        val film = api.get("/api/v1/titles/$dropped")
        val series = api.get("/api/v1/shows/${oldShow.id}")

        assertEquals(410, film.status)
        assertEquals("title_merged", film.errorCode())
        assertEquals(kept, film.body["redirect"].asLong())
        assertEquals(show.id, series.body["redirect"].asLong())
        assertEquals(200, api.get("/api/v1/titles/$kept").status)
    }
}
