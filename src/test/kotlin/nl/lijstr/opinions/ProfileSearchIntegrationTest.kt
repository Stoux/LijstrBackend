package nl.lijstr.opinions

import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileSearchIntegrationTest : IntegrationTest() {
    @Test
    fun `a profile shows off-list scores to its owner only`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val listed = fixtures.movie("Op de lijst", 2020, 7.0, null, groupId)
        val unlisted = fixtures.movie("Alleen op mijn profiel")
        val api = loggedIn(me)
        api.post(
            "/api/v1/titles/$listed/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Goed"),
                "watch" to mapOf("at" to "2026-11-01T20:00:00Z", "precision" to "day"),
            ),
        )
        api.post("/api/v1/titles/$unlisted/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))

        val own = api.get("/api/v1/users/${me.username}/films")
        val kims = loggedIn(kim).get("/api/v1/users/${me.username}/films")
        val anonymous = client().init().get("/api/v1/users/${me.username}/films")

        assertEquals(200, own.status, "$own")
        assertEquals(
            setOf(listed, unlisted),
            own.body["titles"]
                .values()
                .map { it["id"].asLong() }
                .toSet(),
        )
        assertEquals(
            mapOf(listed to false, unlisted to true),
            own.body["titles"].values().associate { it["id"].asLong() to it["ownOnly"].asBoolean() },
        )
        assertEquals(7.0, own.body["stats"]["avg"].asDouble())
        assertEquals(100, own.body["stats"]["filled"]["pct"].asInt())
        assertEquals(listOf(listed), own.body["diary"].values().map { it["id"].asLong() })
        assertEquals(listOf(listed), kims.body["titles"].values().map { it["id"].asLong() })
        assertEquals(1, kims.body["stats"]["reviews"].asInt())
        assertEquals("Goed", kims.body["titles"][0]["review"].asString())
        assertEquals(me.id, kims.body["user"]["user"]["id"].asLong())
        assertEquals(100, kims.body["user"]["filled"].asInt())
        assertEquals(404, anonymous.status)
        assertEquals(404, api.get("/api/v1/users/bestaat-niet/films").status)
    }

    @Test
    fun `public profile in a public group, without the filled percentage`() {
        val open = fixtures.user(profilePublic = true)
        val (groupId, _) = fixtures.group(public = true, members = arrayOf(open))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(open).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 9.0)))

        val anonymous = client().init().get("/api/v1/users/${open.username}/films")

        assertEquals(200, anonymous.status, "$anonymous")
        assertEquals(1, anonymous.body["stats"]["scored"].asInt())
        assertNull(anonymous.body["stats"].get("filled"))
        assertNull(anonymous.body["user"].get("filled"))
        assertEquals(true, anonymous.body["user"]["profilePublic"].asBoolean())
    }

    @Test
    fun `local search finds stored titles in any language, with list and answer`() {
        val me = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me))
        // Other tests share the database, so these titles are made up and unlikely to collide.
        val haine = fixtures.movie("Zwolsche Kaasbende", 1995, 8.1, "De Kaasbende", groupId)
        val other = fixtures.movie("Quorbelia", 2020, 7.7, "Een rondje Quorbelia")
        val api = loggedIn(me)
        api.put("/api/v1/titles/$haine/state", mapOf("w" to true))

        val byOriginal = api.get("/api/v1/search?q=kaasbende")
        val byDutch = api.get("/api/v1/search?q=rondje%20quorbelia")
        val typo = api.get("/api/v1/search?q=Zwolse%20Kaasbende")

        assertEquals(200, byOriginal.status, "$byOriginal")
        val hit = byOriginal.body["local"][0]
        assertEquals(haine, hit["id"].asLong())
        assertEquals(listOf(groupId), hit["onGroupLists"].values().map { it.asLong() })
        assertEquals(true, hit["mine"]["w"].asBoolean())
        assertEquals(other, byDutch.body["local"][0]["id"].asLong())
        assertEquals(haine, typo.body["local"][0]["id"].asLong())
        assertEquals("bad_query", api.get("/api/v1/search?q=a").body["reason"].asString())
    }

    @Test
    fun `search over all kinds puts films and series together, best match first`() {
        val api = loggedIn(fixtures.user())
        val film = fixtures.movie("Vlinderkade Nachtwacht", 2021)
        val show = fixtures.show("Vlinderkade").id

        val all = api.get("/api/v1/search?q=vlinderkade&kind=all").body["local"].values()
        val films = api.get("/api/v1/search?q=vlinderkade").body["local"].values()

        assertEquals(listOf(show, film), all.map { it["id"].asLong() }.take(2))
        assertEquals(listOf("show", "movie"), all.map { it["kind"].asString() }.take(2))
        assertEquals(listOf(film), films.map { it["id"].asLong() })
        assertEquals("bad_kind", api.get("/api/v1/search?q=vlinderkade&kind=boek").body["reason"].asString())
    }

    @Test
    fun `people search finds users you can see, without case and accents`() {
        val me = fixtures.user("Zoekmans Zelf")
        val member = fixtures.user("Zoë Zoekmans")
        val open = fixtures.user("Open Zoekmans", profilePublic = true)
        val closed = fixtures.user("Dichte Zoekmans")
        val stranger = fixtures.user("Vreemde Zoekmans", profilePublic = true)
        val gone = fixtures.user("Weg Zoekmans", deactivated = true)
        fixtures.group(members = arrayOf(me, member, gone))
        fixtures.group(public = true, members = arrayOf(open, closed))
        fixtures.group(members = arrayOf(stranger))
        val api = loggedIn(me)

        val found = api.get("/api/v1/search/people?q=zoekMANS")
        val accent = api.get("/api/v1/search/people?q=zoe zoek")

        assertEquals(200, found.status, "$found")
        assertEquals(listOf(open.id, me.id, member.id), found.body["users"].values().map { it["id"].asLong() })
        assertEquals(listOf(member.id), accent.body["users"].values().map { it["id"].asLong() })
        assertEquals(0, found.body["people"].size())
        assertEquals("bad_query", api.get("/api/v1/search/people?q=z").body["reason"].asString())
        assertEquals(401, client().init().get("/api/v1/search/people?q=zoekmans").status)
    }

    @Test
    fun `verwacht voor jou is the group's films you haven't seen, best first`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me, kim))
        val seen = fixtures.movie("Al gezien", 2020, 7.0, null, groupId)
        val good = fixtures.movie("Goed", 2020, 8.0, null, groupId)
        val meh = fixtures.movie("Matig", 2020, 5.0, null, groupId)
        listOf(me to seen, kim to seen).forEach { (user, film) -> score(user, film, 7.0) }
        score(kim, good, 9.0)
        score(kim, meh, 4.0)

        val shelf =
            loggedIn(me)
                .get("/api/v1/discover/films?shelf=expected")
                .body
                .values()
                .map { it["id"].asLong() }
        val shows = loggedIn(me).get("/api/v1/discover/shows?shelf=expected")

        assertEquals(listOf(good, meh), shelf)
        assertEquals(0, shows.body.size())
    }

    @Test
    fun `nieuw op NL-diensten is the group's unseen films newly streamable, newest first`() {
        val me = fixtures.user()
        val (groupId, _) = fixtures.group(members = arrayOf(me))
        val seen = fixtures.movie("Al gezien, net op Netflix", 2020, 7.0, null, groupId)
        val older = fixtures.movie("Vorige week", 2020, 7.0, null, groupId)
        val newest = fixtures.movie("Gisteren", 2020, 7.0, null, groupId)
        val rental = fixtures.movie("Alleen te huur", 2020, 7.0, null, groupId)
        val stale = fixtures.movie("Al lang", 2020, 7.0, null, groupId)
        db.execute("insert into provider (id, name) values (8, 'Netflix'), (2, 'Apple TV') on conflict do nothing")
        listOf(
            Triple(seen, "flatrate", "1 day"),
            Triple(older, "flatrate", "7 days"),
            Triple(newest, "flatrate", "1 day"),
            Triple(rental, "rent", "1 day"),
            Triple(stale, "flatrate", "60 days"),
        ).forEach { (film, offer, ago) ->
            val provider = if (offer == "rent") 2 else 8
            db.execute(
                "insert into title_provider (title_id, provider_id, offer, first_seen_at) " +
                    "values ($film, $provider, '$offer', now() - interval '$ago')",
            )
        }
        loggedIn(me).put("/api/v1/titles/$seen/state", mapOf("a" to "yes"))

        val shelf = loggedIn(me).get("/api/v1/discover/films?shelf=providers").body.values()

        assertEquals(listOf(newest, older), shelf.map { it["id"].asLong() })
        assertEquals("Netflix", shelf.first()["newOn"]["name"].asString())
    }

    @Test
    fun `without a TMDB key the TMDB parts come back empty, search keeps working`() {
        val api = loggedIn(fixtures.user())
        fixtures.movie("Plorkvanger")

        val search = api.get("/api/v1/search?q=plorkvanger")
        val shelf = api.get("/api/v1/discover/films?shelf=popular")
        val person = api.get("/api/v1/people/287")
        val ensure = api.post("/api/v1/titles/ensure", mapOf("kind" to "movie", "tmdbId" to 550))

        assertEquals(200, search.status, "$search")
        assertEquals(0, search.body["tmdb"].size())
        assertEquals(0, shelf.body.size())
        assertEquals(404, person.status)
        assertEquals(503, ensure.status, "$ensure")
        assertEquals("tmdb_off", ensure.body["reason"].asString())
        assertEquals("bad_shelf", api.get("/api/v1/discover/films?shelf=nope").body["reason"].asString())
        assertEquals("bad_kind", api.get("/api/v1/search?q=plork&kind=book").body["reason"].asString())
    }

    @Test
    fun `dashboard counts per group`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (groupId, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Testfilm", 2020, 7.0, null, groupId)
        loggedIn(kim).put("/api/v1/titles/$film/state", mapOf("a" to "yes"))

        val dashboard = loggedIn(me).get("/api/v1/me/dashboard/films")

        assertEquals(slug, dashboard.body[0]["group"]["slug"].asString())
        assertEquals(1, dashboard.body[0]["open"]["todo"].asInt())
        assertEquals(0, dashboard.body[0]["filled"]["pct"].asInt())
    }

    private fun score(
        user: Fixtures.User,
        film: Long,
        s: Double,
    ) {
        loggedIn(user).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to s)))
    }
}
