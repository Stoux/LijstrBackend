package nl.lijstr.social

import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.jooq.Tables.PUSH_SUBSCRIPTION
import nl.lijstr.social.push.NewPushSubscription
import nl.lijstr.social.push.Push
import nl.lijstr.social.push.PushKeys
import nl.lijstr.social.push.PushProperties
import nl.lijstr.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import kotlin.test.assertEquals

class PushIntegrationTest : IntegrationTest() {
    @Autowired
    private lateinit var lijstr: LijstrProperties

    @Autowired
    private lateinit var json: JsonMapper

    @Autowired
    @Qualifier("applicationTaskExecutor")
    private lateinit var executor: TaskExecutor

    @Autowired
    private lateinit var clock: Clock

    @Test
    fun `a browser's endpoint belongs to whoever subscribed with it last`() {
        val push = Push(db, PushProperties("publiek", "geheim"), lijstr, json, executor, clock)
        val anna = fixtures.user()
        val bram = fixtures.user()
        val endpoint = "https://fcm.googleapis.com/fcm/send/gedeeld-${anna.id}"

        push.subscribe(anna.id, NewPushSubscription(endpoint, PushKeys("a1", "b1")))
        push.subscribe(bram.id, NewPushSubscription(endpoint, PushKeys("a2", "b2")))

        val rows = db.selectFrom(PUSH_SUBSCRIPTION).where(PUSH_SUBSCRIPTION.ENDPOINT.eq(endpoint)).fetch()
        assertEquals(listOf(bram.id), rows.map { it.userId })
        assertEquals("a2", rows[0].p256dh)
    }
}
