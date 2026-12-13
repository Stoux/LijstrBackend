package nl.lijstr.social

import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuotesIntegrationTest : IntegrationTest() {
    @Test
    fun `today's quote is the same for everyone, logged in or not`() {
        db.insertInto(MEME_QUOTE).set(MEME_QUOTE.QUOTE, "Dit is een testquote").execute()

        val anonymous = client().get("/api/v1/quotes/today")
        val member = loggedIn(fixtures.user()).get("/api/v1/quotes/today")

        assertEquals(200, anonymous.status, "$anonymous")
        assertTrue(anonymous.body["quote"]["quote"].isString)
        assertEquals(anonymous.body["quote"], member.body["quote"])
        assertTrue(anonymous.body["date"].isString)
    }
}
