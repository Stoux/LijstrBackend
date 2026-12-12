package nl.lijstr.platform.cache

import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Version counters behind the list ETags: any change to what a group's lists show bumps that
 * group, changes to people or groups bump everything. In memory with a boot nonce, so a restart
 * just means one refetch per client.
 */
@Component
class ContentVersions {
    private val boot = System.currentTimeMillis().toString(RADIX)
    private val global = AtomicLong()
    private val groups = ConcurrentHashMap<Long, AtomicLong>()

    fun bump(groupIds: Collection<Long>) =
        groupIds.forEach {
            groups.computeIfAbsent(it) { AtomicLong() }.incrementAndGet()
        }

    fun bumpAll() {
        global.incrementAndGet()
    }

    fun of(groupId: Long): String = "$boot.${global.get()}.${groups[groupId]?.get() ?: 0}"

    private companion object {
        const val RADIX = 36
    }
}
