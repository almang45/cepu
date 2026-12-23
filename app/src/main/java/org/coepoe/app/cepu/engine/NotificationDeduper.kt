package org.coepoe.app.cepu.engine

/** Absorbs re-posts of the same notification; [seen] keys must identify one notification, not just its content. */
class NotificationDeduper(private val ttlMs: Long = 60_000, private val maxEntries: Int = 100) {
    private val lastSeen = LinkedHashMap<Any, Long>()

    /** True when [key] was last seen less than the TTL ago. Each sighting restarts the TTL. */
    @Synchronized
    fun seen(key: Any, now: Long): Boolean {
        val previous = lastSeen.remove(key)
        lastSeen[key] = now
        if (lastSeen.size > maxEntries) lastSeen.remove(lastSeen.keys.first())
        return previous != null && now - previous < ttlMs
    }
}
