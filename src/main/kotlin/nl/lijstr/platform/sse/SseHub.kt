package nl.lijstr.platform.sse

import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Server-sent events by topic: one emitter per browser tab, any number per topic. Senders publish
 * to a topic without knowing who listens. A comment heartbeat keeps proxies from closing idle
 * streams and finds dead ones. Clients reconnect on their own (EventSource).
 */
@Component
class SseHub {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Per topic, each stream with what to run once it ends. */
    private val topics = ConcurrentHashMap<String, ConcurrentHashMap<SseEmitter, () -> Unit>>()

    /**
     * A new stream on [topic]; [first] (if any) goes out right away as a `[name]` event. [onClose]
     * runs once when the stream ends, however it ends.
     */
    fun subscribe(
        topic: String,
        name: String? = null,
        first: Any? = null,
        onClose: () -> Unit = {},
    ): SseEmitter {
        val emitter = SseEmitter(TIMEOUT.toMillis())
        topics.computeIfAbsent(topic) { ConcurrentHashMap() }[emitter] = onClose
        emitter.onCompletion { drop(topic, emitter) }
        emitter.onTimeout { drop(topic, emitter) }
        emitter.onError { drop(topic, emitter) }
        if (name != null && first != null) send(topic, emitter, event(name, first))
        return emitter
    }

    fun publish(
        topic: String,
        name: String,
        data: Any,
    ) {
        topics[topic]?.keys?.forEach { send(topic, it, event(name, data)) }
    }

    fun subscribers(topic: String): Int = topics[topic]?.size ?: 0

    /** Ends every stream on [topic] (the thing it was about is gone). */
    fun close(topic: String) {
        topics[topic]?.keys?.toList()?.forEach {
            drop(topic, it)
            it.complete()
        }
    }

    /** Ends one stream (its login ended). */
    fun close(
        topic: String,
        emitter: SseEmitter,
    ) {
        drop(topic, emitter)
        emitter.complete()
    }

    @Scheduled(fixedDelayString = "\${lijstr.sse.heartbeat:PT20S}")
    fun heartbeat() {
        topics.forEach { (topic, streams) ->
            streams.keys.forEach { send(topic, it, SseEmitter.event().comment("ping")) }
        }
    }

    private fun event(
        name: String,
        data: Any,
    ) = SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON)

    private fun send(
        topic: String,
        emitter: SseEmitter,
        event: SseEmitter.SseEventBuilder,
    ) {
        try {
            emitter.send(event)
        } catch (e: IOException) {
            log.debug("SSE stream on {} gone: {}", topic, e.message)
            drop(topic, emitter)
        } catch (e: IllegalStateException) {
            // Completed or timed out between the lookup and the send.
            log.debug("SSE stream on {} closed: {}", topic, e.message)
            drop(topic, emitter)
        }
    }

    /** Forgets the stream and runs its close hook, once. */
    private fun drop(
        topic: String,
        emitter: SseEmitter,
    ) {
        var hook: (() -> Unit)? = null
        topics.computeIfPresent(topic) { _, streams ->
            hook = streams.remove(emitter)
            streams.takeIf { it.isNotEmpty() }
        }
        hook?.invoke()
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(30)
    }
}
