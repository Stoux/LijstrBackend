package nl.lijstr.integrations.webhook

import nl.lijstr.integrations.server.ExternalIds
import nl.lijstr.integrations.server.ServerHttp
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebhookPayloadsTest {
    private val now = Instant.parse("2026-12-11T08:00:00Z")

    @Test
    fun `jellyfin episode stop at 95 percent is a finished play of the show's episode`() {
        val event = assertIs<WebhookEvent.Played>(JellyfinWebhook.parse(load("jellyfin-playback-stop-episode"), now))
        val play = event.play
        assertTrue(play.finished)
        assertTrue(play.episode)
        assertEquals("bbbb0000000000000000000000000001", play.serverUserId)
        assertEquals("aaaa000000000000000000000000e101", play.serverItemId)
        assertEquals("aaaa000000000000000000000000s001", play.showServerId)
        assertNull(play.showIds)
        assertEquals(1 to 1, play.season to play.number)
        assertEquals(Instant.parse("2026-12-10T21:47:11.1234567Z"), play.playedAt)
    }

    @Test
    fun `jellyfin stop below 90 percent is not finished`() {
        val json = load("jellyfin-playback-stop-episode") as ObjectNode
        json.put("PlaybackPositionTicks", 20_000_000_000L)
        val event = assertIs<WebhookEvent.Played>(JellyfinWebhook.parse(json, now))
        assertFalse(event.play.finished)
    }

    @Test
    fun `jellyfin movie played to completion carries its ids`() {
        val event = assertIs<WebhookEvent.Played>(JellyfinWebhook.parse(load("jellyfin-playback-stop-movie"), now))
        assertTrue(event.play.finished)
        assertFalse(event.play.episode)
        assertEquals(ExternalIds(406, "tt0113247", null), event.play.ids)
    }

    @Test
    fun `jellyfin mark played counts, strings and all`() {
        val json =
            ServerHttp.MAPPER.readTree(
                """{"NotificationType":"UserDataSaved","ItemType":"Movie",
                    "ItemId":"m1","UserId":"u1","Played":"True"}""",
            )
        val event = assertIs<WebhookEvent.Played>(JellyfinWebhook.parse(json, now))
        assertTrue(event.play.finished)
        assertEquals(now, event.play.playedAt)
        val unplayed =
            ServerHttp.MAPPER.readTree(
                """{"NotificationType":"UserDataSaved","ItemType":"Movie","Played":false}""",
            )
        assertIs<WebhookEvent.Ignored>(JellyfinWebhook.parse(unplayed, now))
    }

    @Test
    fun `a jellyfin favourite or rating on something seen before is not a play`() {
        fun saved(reason: String) =
            JellyfinWebhook.parse(
                ServerHttp.MAPPER.readTree(
                    """{"NotificationType":"UserDataSaved","ItemType":"Movie","ItemId":"m1","UserId":"u1",
                        "Played":true,"SaveReason":"$reason"}""",
                ),
                now,
            )
        assertIs<WebhookEvent.Ignored>(saved("UpdateUserRating"))
        assertIs<WebhookEvent.Played>(saved("TogglePlayed"))
        assertIs<WebhookEvent.Played>(saved("PlaybackFinished"))
    }

    @Test
    fun `jellyfin item added becomes a library entry, an episode only names its show`() {
        val movie = assertIs<WebhookEvent.Added>(JellyfinWebhook.parse(load("jellyfin-item-added"), now))
        assertEquals("aaaa000000000000000000000000m002", movie.entry!!.serverItemId)
        assertEquals(407L, movie.entry.ids.tmdb)
        assertFalse(movie.entry.show)
        val episode =
            ServerHttp.MAPPER.readTree(
                """{"NotificationType":"ItemAdded","ItemType":"Episode","SeriesId":"s9"}""",
            )
        val added = assertIs<WebhookEvent.Added>(JellyfinWebhook.parse(episode, now))
        assertNull(added.entry)
        assertEquals("s9", added.showServerId)
    }

    @Test
    fun `other jellyfin events are ignored`() {
        val start = ServerHttp.MAPPER.readTree("""{"NotificationType":"PlaybackStart","ItemType":"Movie"}""")
        assertEquals("PlaybackStart", JellyfinWebhook.parse(start, now).kind)
        assertIs<WebhookEvent.Ignored>(JellyfinWebhook.parse(ServerHttp.MAPPER.readTree("{}"), now))
    }

    @Test
    fun `plex scrobble is a finished play with the guids`() {
        val event = assertIs<WebhookEvent.Played>(PlexWebhook.parse(load("plex-scrobble-movie"), now))
        assertEquals("1", event.play.serverUserId)
        assertEquals("5001", event.play.serverItemId)
        assertEquals(ExternalIds(406, "tt0113247", 1), event.play.ids)
        assertEquals(now, event.play.playedAt)
        assertTrue(event.play.finished)
    }

    @Test
    fun `plex new episode names its show, other events are ignored`() {
        val added = assertIs<WebhookEvent.Added>(PlexWebhook.parse(load("plex-library-new-episode"), now))
        assertEquals("6100", added.showServerId)
        val show =
            ServerHttp.MAPPER.readTree(
                """{"event":"library.new",
                    "Metadata":{"type":"show","ratingKey":"6100","Guid":[{"id":"tmdb://1871"}]}}""",
            )
        assertTrue(assertIs<WebhookEvent.Added>(PlexWebhook.parse(show, now)).entry!!.show)
        val pause = ServerHttp.MAPPER.readTree("""{"event":"media.pause","Metadata":{"type":"movie"}}""")
        assertIs<WebhookEvent.Ignored>(PlexWebhook.parse(pause, now))
    }

    private fun load(name: String): JsonNode =
        ServerHttp.MAPPER.readTree(
            javaClass.getResourceAsStream("/integrations/$name.json")!!.readAllBytes().decodeToString(),
        )
}
