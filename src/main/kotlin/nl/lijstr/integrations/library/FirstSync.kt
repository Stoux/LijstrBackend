package nl.lijstr.integrations.library

import nl.lijstr.integrations.connection.ConnectionStore
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener

/** A media server was connected, or now points at another address or key. */
data class ConnectionPointed(
    val connectionId: Long,
)

/** Scans the library right away instead of waiting for the night; in the background, a big one takes a while. */
@Component
class FirstSync(
    private val connections: ConnectionStore,
    private val sync: LibrarySync,
    @param:Qualifier("applicationTaskExecutor") private val executor: TaskExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: ConnectionPointed) {
        executor.execute {
            runCatching { connections.find(event.connectionId)?.takeIf { it.kind.mediaServer }?.let(sync::sync) }
                .onFailure {
                    log.warn(
                        "First library sync of connection {} failed: {}",
                        event.connectionId,
                        it.message,
                    )
                }
        }
    }
}
