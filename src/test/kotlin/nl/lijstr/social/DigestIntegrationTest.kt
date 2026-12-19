package nl.lijstr.social

import nl.lijstr.social.digest.Digests
import nl.lijstr.support.CapturingMailSender
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DigestIntegrationTest : IntegrationTest() {
    @Autowired
    private lateinit var digests: Digests

    @Autowired
    private lateinit var mails: CapturingMailSender

    @Autowired
    private lateinit var clock: Clock

    @Test
    fun `a due digest tells your things, what you're behind on and the group, once per period`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val quiet = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val films = (1..5).map { fixtures.movie("Digestfilm $it", 2020, 7.0, null, groupId) }
        val mine = fixtures.movie("Mijn \"film\"")
        db.execute("update title set poster_path = '/poster$mine.jpg' where id = $mine")
        // one film without a poster: it drops out of the strip
        films.drop(1).forEach { db.execute("update title set poster_path = '/poster$it.jpg' where id = $it") }
        db.execute("insert into meme_quote (quote) values ('Elke dag een film is ook een dieet.')")
        val today = LocalDate.now(clock.withZone(ZoneId.of("Europe/Amsterdam")))
        listOf(me, quiet).forEach {
            val day = today.dayOfWeek.value
            db.execute("update user_setting set digest_interval = 'weekly', digest_day = $day where user_id = ${it.id}")
        }
        loggedIn(me).post(
            "/api/v1/titles/$mine/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Mooi"),
            ),
        )
        val kimApi = loggedIn(kim)
        films.forEach { kimApi.post("/api/v1/titles/$it/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.5))) }
        kimApi.post("/api/v1/titles/$mine/comments", mapOf("bodyMd" to "Eens", "onUser" to me.id))

        digests.run(today)
        digests.run(today)

        val sent = mails.to(me.email)
        assertEquals(1, sent.size)
        val mail = sent.single()
        assertEquals("Je Lijstr van de afgelopen week", mail.subject)
        listOf(
            "Op jouw dingen",
            "reageerde bij Mijn \"film\"",
            "Je loopt achter",
            "5 films",
            "Bij je groep",
            "gaf Digestfilm",
            "dieet",
        ).forEach { assertTrue(it in mail.text, "$it in ${mail.text}") }
        val html = mail.html
        assertTrue("""<img src="https://image.tmdb.org/t/p/w92/poster$mine.jpg" alt="Mijn &quot;film&quot;"""" in html)
        films.drop(1).forEach { assertTrue("https://image.tmdb.org/t/p/w154/poster$it.jpg" in html, html) }
        assertEquals(4, Regex("/w154/").findAll(html).count())
        assertTrue("image.tmdb.org" !in mail.text)
        assertTrue(mails.to(quiet.email).isEmpty(), mails.to(quiet.email).joinToString { it.text })
        val preview = loggedIn(me).get("/api/v1/me/digest/preview")
        assertEquals("Je Lijstr van de afgelopen week", preview.body["subject"].asString())
        assertTrue(preview.body["html"].asString().contains("<b>Je loopt achter</b>"), preview.body["html"].asString())
    }
}
