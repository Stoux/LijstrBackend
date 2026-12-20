package nl.lijstr.social

import nl.lijstr.identity.Permission
import nl.lijstr.support.ApiClient
import nl.lijstr.support.Fixtures
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.ObjectNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SocialIntegrationTest : IntegrationTest() {
    @Test
    fun `the feed shows the group's activity, bundled, filtered and paged, to members only`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        val stranger = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim, bas))
        val film = fixtures.movie("Feedfilm", 2021, 7.0, null)
        val other = fixtures.movie("Wensfilm")
        val kimApi = loggedIn(kim)
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 8.0)))
        loggedIn(bas).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 6.0)))
        kimApi.put("/api/v1/titles/$other/state", mapOf("w" to true))
        kimApi.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Wat een einde"))
        kimApi.post("/api/v1/groups/$slug/titles/$other", null)
        val api = loggedIn(me)

        val feed = api.get("/api/v1/feed?group=$slug")
        val comments = api.get("/api/v1/feed?group=$slug&types=comments")
        val first = api.get("/api/v1/feed?group=$slug&limit=1")
        val second = api.get("/api/v1/feed?group=$slug&limit=1&before=${first.body["next"].asString()}")
        val summary = api.get("/api/v1/feed/summary?group=$slug")

        assertEquals(200, feed.status, "$feed")
        val kinds = feed.body["items"].values().map { it["kind"].asString() }
        assertEquals(listOf("group_title_added", "comment", "wish", "rating"), kinds)
        val bundle = feed.body["items"][3]["bundle"]
        assertEquals(2, bundle["count"].asInt())
        assertEquals(setOf(kim.id, bas.id), bundle["actors"].values().map { it["id"].asLong() }.toSet())
        assertEquals("Feedfilm", feed.body["items"][1]["title"]["title"].asString())
        assertEquals("Wat een einde", feed.body["items"][1]["comment"]["bodyMd"].asString())
        assertEquals(listOf("comment"), comments.body["items"].values().map { it["kind"].asString() })
        assertEquals("group_title_added", first.body["items"][0]["kind"].asString())
        assertEquals("comment", second.body["items"][0]["kind"].asString())
        assertEquals(2, summary.body["week"]["ratings"].asInt())
        assertEquals(1, summary.body["counts"]["added"].asInt())
        assertEquals(404, loggedIn(stranger).get("/api/v1/feed?group=$slug").status)
    }

    @Test
    fun `outsiders of a public group get ratings, public reviews and added titles of public profiles only`() {
        val kim = fixtures.user(profilePublic = true)
        val closed = fixtures.user()
        val (_, slug) = fixtures.group(public = true, members = arrayOf(kim, closed))
        val open = fixtures.movie("Open film")
        val inside = fixtures.movie("Besloten film")
        val wish = fixtures.movie("Wensfilm")
        val kimApi = loggedIn(kim)

        fun log(
            api: ApiClient,
            film: Long,
            rating: Map<String, Any>,
        ) = api.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to rating))
        log(kimApi, open, mapOf("s" to 8.0, "review" to "Voor iedereen", "visibility" to "public"))
        log(kimApi, inside, mapOf("s" to 6.0, "review" to "Alleen voor leden", "visibility" to "members"))
        log(kimApi, wish, mapOf("review" to "Zonder cijfer, voor leden", "visibility" to "members"))
        log(loggedIn(closed), open, mapOf("s" to 3.0))
        kimApi.post("/api/v1/titles/$open/comments", mapOf("bodyMd" to "Eens", "onUser" to kim.id))
        kimApi.put("/api/v1/titles/${fixtures.movie("Nog te zien")}/state", mapOf("w" to true))
        kimApi.post("/api/v1/groups/$slug/titles/$wish", null)

        val visitor = client().init().get("/api/v1/feed?group=$slug")
        val outsider = loggedIn(fixtures.user()).get("/api/v1/feed?group=$slug")
        val comments = client().init().get("/api/v1/feed?group=$slug&types=comments")
        val summary = client().init().get("/api/v1/feed/summary?group=$slug")

        listOf(visitor, outsider).forEach { feed ->
            assertEquals(200, feed.status, "$feed")
            val items = feed.body["items"].values().toList()
            assertEquals(listOf("group_title_added", "rating", "review"), items.map { it["kind"].asString() })
            assertTrue(items.all { it["actor"]["id"].asLong() == kim.id })
            assertFalse(items[1]["rating"].has("review"))
            assertEquals("Voor iedereen", items[2]["rating"]["review"].asString())
            assertTrue(items.all { it["replies"].asInt() == 0 })
            assertFalse("voor leden" in "$feed")
        }
        assertEquals(0, comments.body["items"].size())
        val counts = summary.body["counts"]
        assertEquals(listOf(1, 1, 1), listOf("ratings", "reviews", "added").map { counts[it].asInt() })
        assertEquals(3, counts.size())
        assertEquals(0, summary.body["week"]["comments"].asInt())
        assertEquals(401, client().init().get("/api/v1/feed").status)
        assertEquals(401, client().init().get("/api/v1/feed?group=$slug&reviewers=pins").status)
        assertEquals(3, loggedIn(closed).get("/api/v1/feed?group=$slug&types=reviews").body["items"].size())
    }

    @Test
    fun `one feed over all your groups shows each thing once, a group filter narrows it`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        val (_, home) = fixtures.group(members = arrayOf(me, kim))
        val (_, club) = fixtures.group(members = arrayOf(me, kim, bas))
        val film = fixtures.movie("Overal")
        val other = fixtures.movie("Alleen club")
        loggedIn(kim).post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0, "review" to "Ja"),
            ),
        )
        loggedIn(bas).post(
            "/api/v1/titles/$other/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 6.0, "review" to "Mwah"),
            ),
        )
        loggedIn(kim).post("/api/v1/groups/$home/titles/$other", null)
        val api = loggedIn(me)

        val all =
            api
                .get("/api/v1/feed")
                .body["items"]
                .values()
                .toList()
        val onlyHome =
            api
                .get("/api/v1/feed?group=$home")
                .body["items"]
                .values()
                .toList()

        assertEquals(listOf("group_title_added", "review", "review"), all.map { it["kind"].asString() })
        assertEquals(home, all[0]["group"]["slug"].asString())
        assertEquals(listOf(bas.id, kim.id), all.drop(1).map { it["actor"]["id"].asLong() })
        assertEquals(listOf(kim.id, kim.id), onlyHome.map { it["actor"]["id"].asLong() })
        api.put("/api/v1/me/reviewer-pins", mapOf("userIds" to listOf(bas.id)))
        val pinned =
            api
                .get("/api/v1/feed?reviewers=pins")
                .body["items"]
                .values()
                .map { it["actor"]["id"].asLong() }
        assertEquals(listOf(bas.id), pinned)
        assertEquals(2, api.get("/api/v1/feed/summary").body["week"]["ratings"].asInt())
        assertEquals(2, api.get("/api/v1/feed/summary?group=$club").body["counts"]["reviews"].asInt())
    }

    @Test
    fun `an edit keeps the feed line, adding a review turns it into one, and deleting the rating drops it`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Bewerkfilm")
        val kimApi = loggedIn(kim)
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 7.0)))
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf(
                "mode" to "edit",
                "rating" to mapOf("s" to 7.5, "review" to "Toch mooi"),
            ),
        )
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 9.0)))
        val api = loggedIn(me)

        val items =
            api
                .get("/api/v1/feed?group=$slug")
                .body["items"]
                .values()
                .toList()

        assertEquals(listOf("rating", "review"), items.map { it["kind"].asString() })
        assertEquals(7.5, items[0]["rating"]["prev"].asDouble())
        assertEquals("Toch mooi", items[1]["rating"]["review"].asString())
    }

    @Test
    fun `a rewatch and an add to a personal list show in the feed`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Nogmaalsfilm")
        val kimApi = loggedIn(kim)
        val watch = mapOf("at" to "2026-12-01T20:00:00+01:00", "precision" to "day")
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "unchanged", "watch" to watch))
        kimApi.post("/api/v1/titles/$film/log", mapOf("mode" to "unchanged", "watch" to watch))
        val list = kimApi.post("/api/v1/lists", mapOf("name" to "Kerst")).body["list"]["id"].asLong()
        kimApi.post("/api/v1/lists/$list/items", mapOf("titleId" to film))

        val items =
            loggedIn(me)
                .get("/api/v1/feed?group=$slug")
                .body["items"]
                .values()
                .toList()

        assertEquals(listOf("list_item_added", "rewatch"), items.map { it["kind"].asString() })
        assertEquals("Kerst", items[0]["list"]["name"].asString())
    }

    @Test
    fun `replies, mentions, reactions and watched-with land in the inbox, bundled, routed by the matrix`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        fixtures.group(members = arrayOf(me, kim, bas))
        val film = fixtures.movie("Inboxfilm")
        val kimApi = loggedIn(kim)
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf("mode" to "new", "rating" to mapOf("s" to 8.0, "review" to "Top")),
        )
        val api = loggedIn(me)
        val basApi = loggedIn(bas)
        api.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Eens @${kim.username}", "onUser" to kim.id))
        basApi.post("/api/v1/titles/$film/comments", mapOf("bodyMd" to "Zie je dit @${kim.username}?"))
        val kimRating = db.fetchValue("select id from rating where user_id = ${kim.id} and latest", Long::class.java)
        api.put("/api/v1/ratings/$kimRating/reactions/🔥")
        basApi.put("/api/v1/ratings/$kimRating/reactions/😂")
        val together = fixtures.movie("Samenfilm")
        api.post(
            "/api/v1/titles/$together/log",
            mapOf(
                "mode" to "unchanged",
                "watch" to mapOf("precision" to "none", "with" to listOf(kim.id)),
            ),
        )

        val inbox = kimApi.get("/api/v1/me/inbox")
        val with = kimApi.get("/api/v1/me/inbox?section=with")

        assertEquals(200, inbox.status, "$inbox")
        val kinds = inbox.body["items"].values().map { it["kind"].asString() }
        assertEquals(listOf("watched_with", "reaction", "mention", "reply"), kinds)
        val reaction = inbox.body["items"][1]
        assertEquals(listOf(bas.id, me.id), reaction["actors"].values().map { it["id"].asLong() })
        assertEquals("😂", reaction["ref"]["emoji"].asString())
        assertEquals("Zie je dit @${kim.username}?", inbox.body["items"][2]["ref"]["bodyMd"].asString())
        assertEquals("Top", inbox.body["items"][3]["ref"]["answeredMd"].asString())
        assertEquals("none", with.body["items"][0]["ref"]["precision"].asString())
        assertEquals(3, inbox.body["counts"]["yours"].asInt())
        assertEquals(1, with.body["items"].size())
        assertTrue(with.body["items"][0]["ref"]["suggestionId"].isNumber)
    }

    @Test
    fun `a mention in a review notifies once, also after an edit, a rewatch or undo`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        val stranger = fixtures.user()
        fixtures.group(members = arrayOf(me, kim, bas))
        val film = fixtures.movie("Noemfilm")
        val api = loggedIn(me)

        fun review(
            mode: String,
            text: String,
        ) = api
            .post(
                "/api/v1/titles/$film/log",
                mapOf("mode" to mode, "rating" to mapOf("s" to 8.0, "review" to text, "spoiler" to true)),
            ).body["undo"]
            .asString()

        fun mentions(user: Fixtures.User) =
            loggedIn(user)
                .get("/api/v1/me/inbox")
                .body["items"]
                .values()
                .filter { it["kind"].asString() == "mention" }

        val undo = review("new", "Voor @${kim.username} en @${stranger.username}")
        assertEquals(200, api.post("/api/v1/undo/$undo", null).status)
        assertTrue(mentions(kim).single()["ref"]["bodyMd"].isNull)
        review("new", "Voor @${kim.username}")
        val item = mentions(kim).single()
        assertEquals("Voor @${kim.username}", item["ref"]["bodyMd"].asString())
        assertTrue(item["ref"]["spoiler"].asBoolean())
        assertEquals(listOf(me.id), item["actors"].values().map { it["id"].asLong() })
        loggedIn(kim).post("/api/v1/me/inbox/read", null)

        review("edit", "Toch voor @${kim.username} en @${bas.username}")
        review("new", "Weer gezien, @${kim.username} en @${bas.username}")

        assertEquals(1, mentions(kim).size)
        assertTrue(mentions(kim).single()["read"].asBoolean())
        assertEquals(1, mentions(bas).size)
        assertEquals(0, mentions(stranger).size)
    }

    @Test
    fun `a mention in a season review is a spoiler until you've seen the season`() {
        val both = setOf(Permission.MOVIES, Permission.SHOWS)
        val me = fixtures.user(permissions = both)
        val kim = fixtures.user(permissions = both)
        fixtures.group(members = arrayOf(me, kim))
        val show = fixtures.show("Noemserie")
        val kimApi = loggedIn(kim)
        loggedIn(me).post(
            "/api/v1/shows/${show.id}/log",
            mapOf("mode" to "new", "season" to 1, "rating" to mapOf("s" to 7.0, "review" to "Kijk, @${kim.username}")),
        )

        fun ref() = kimApi.get("/api/v1/me/inbox").body["items"][0]["ref"]

        assertEquals(1, ref()["season"].asInt())
        assertTrue(ref()["spoiler"].asBoolean())
        kimApi.put(
            "/api/v1/shows/${show.id}/seasons",
            mapOf("states" to listOf(mapOf("n" to 1, "state" to "all"))),
        )
        assertFalse(ref()["spoiler"].asBoolean())
    }

    @Test
    fun `read closes a bundle, done drops an item, and a matrix row off keeps the inbox quiet`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val bas = fixtures.user()
        fixtures.group(members = arrayOf(me, kim, bas))
        val film = fixtures.movie("Leesfilm")
        val kimApi = loggedIn(kim)
        kimApi.post(
            "/api/v1/titles/$film/log",
            mapOf("mode" to "new", "rating" to mapOf("s" to 8.0, "review" to "Top")),
        )
        val kimRating = db.fetchValue("select id from rating where user_id = ${kim.id} and latest", Long::class.java)
        loggedIn(me).put("/api/v1/ratings/$kimRating/reactions/🔥")
        val first = kimApi.get("/api/v1/me/inbox").body["items"][0]["id"].asLong()

        kimApi.post("/api/v1/me/inbox/read", mapOf("ids" to listOf(first)))
        loggedIn(bas).put("/api/v1/ratings/$kimRating/reactions/😂")
        val afterRead = kimApi.get("/api/v1/me/inbox")
        val done = kimApi.post("/api/v1/me/inbox/$first/done", null)
        val notMine = loggedIn(me).post("/api/v1/me/inbox/$first/done", null)
        val off = mapOf("inbox" to false, "digest" to false, "push" to false)
        kimApi.put(
            "/api/v1/me/notifications",
            mapOf(
                "matrix" to mapOf("reaction" to off),
                "digest" to mapOf("interval" to "weekly", "day" to 5),
            ),
        )
        loggedIn(me).put("/api/v1/ratings/$kimRating/reactions/🤯")

        assertEquals(2, afterRead.body["items"].size())
        assertEquals(1, afterRead.body["counts"]["yours"].asInt())
        assertEquals(204, done.status)
        assertEquals(404, notMine.status)
        assertEquals(1, kimApi.get("/api/v1/me/inbox?section=yours").body["items"].size())
    }

    @Test
    fun `notification and spoiler settings round trip and refuse nonsense`() {
        val me = fixtures.user()
        val api = loggedIn(me)

        val defaults = api.get("/api/v1/me/notifications").body
        val saved =
            api.put(
                "/api/v1/me/notifications",
                mapOf(
                    "matrix" to mapOf("reply" to mapOf("inbox" to true, "digest" to false, "push" to false)),
                    "digest" to mapOf("interval" to "monthly", "day" to 28),
                ),
            )
        val badDay =
            api.put(
                "/api/v1/me/notifications",
                mapOf(
                    "matrix" to emptyMap<String, Any>(),
                    "digest" to mapOf("interval" to "weekly", "day" to 9),
                ),
            )
        val badTrigger =
            api.put(
                "/api/v1/me/notifications",
                mapOf(
                    "matrix" to mapOf("nope" to mapOf("inbox" to true, "digest" to true, "push" to true)),
                    "digest" to mapOf("interval" to "off"),
                ),
            )
        val strict = api.put("/api/v1/me/spoilers", mapOf("preset" to "strict"))
        val custom = strict.body["matrix"].deepCopy() as ObjectNode
        (custom["ratings"] as ObjectNode).put("episode", false)
        val mine = api.put("/api/v1/me/spoilers", mapOf("matrix" to custom))

        assertEquals(11, defaults["matrix"].size())
        assertEquals("fortnightly", defaults["digest"]["interval"].asString())
        assertFalse(saved.body["matrix"]["reply"]["digest"].asBoolean())
        assertEquals(28, saved.body["digest"]["day"].asInt())
        assertEquals("invalid_day", badDay.body["reason"].asString())
        assertEquals("invalid_trigger", badTrigger.body["reason"].asString())
        assertEquals("strict", strict.body["preset"].asString())
        assertEquals("custom", mine.body["preset"].asString())
        assertFalse(api.get("/api/v1/me/spoilers").body["matrix"]["ratings"]["episode"].asBoolean())
    }

    @Test
    fun `the user stream starts with the badge and pings feed news to the other members`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        val (_, slug) = fixtures.group(members = arrayOf(me, kim))
        val film = fixtures.movie("Streamfilm")
        val api = loggedIn(me)

        val stream = api.stream("/api/v1/me/stream")
        loggedIn(kim).post("/api/v1/titles/$film/log", mapOf("mode" to "new", "rating" to mapOf("s" to 8.0)))

        val text = stream.contentAsString
        assertTrue(text.contains("event:badge"), text)
        assertTrue(text.contains("event:feed") && text.contains(slug), text)
        assertEquals(null, api.get("/api/v1/push/key").body.get("publicKey"))
        val subscription =
            mapOf(
                "endpoint" to "https://fcm.googleapis.com/fcm/send/x",
                "keys" to mapOf("p256dh" to "a", "auth" to "b"),
            )
        assertEquals("push_off", api.put("/api/v1/me/push-subscriptions", subscription).body["reason"].asString())
    }

    @Test
    fun `the user stream ends with the login`() {
        val me = fixtures.user()
        val kim = fixtures.user()
        fixtures.group(members = arrayOf(me, kim))
        val api = loggedIn(me)
        val stream = api.stream("/api/v1/me/stream")
        loggedIn(kim).post(
            "/api/v1/titles/${fixtures.movie("Voor")}/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0),
            ),
        )

        api.post("/api/v1/auth/logout")
        loggedIn(kim).post(
            "/api/v1/titles/${fixtures.movie("Na")}/log",
            mapOf(
                "mode" to "new",
                "rating" to mapOf("s" to 8.0),
            ),
        )

        val text = stream.contentAsString
        assertEquals(1, Regex("event:feed").findAll(text).count(), text)
    }
}
