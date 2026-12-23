package org.coepoe.app.cepu.engine

/** Absorbs re-posts of the same notification. */
class NotificationDeduper(private val ttlMs: Long = 60_000, private val maxEntries: Int = 100) {
    private val lastSeen = LinkedHashMap<List<Any>, Long>()

    /**
     * True when the same notification was last seen less than the TTL ago. Each sighting restarts the TTL.
     * [key] and [whenMs] count because two identical transfers are two notifications, and both must pass.
     */
    @Synchronized
    fun seen(key: String, whenMs: Long, title: String, text: String, now: Long): Boolean {
        val identity = listOf(key, whenMs, title, text)
        val previous = lastSeen.remove(identity)
        lastSeen[identity] = now
        if (lastSeen.size > maxEntries) lastSeen.remove(lastSeen.keys.first())
        return previous != null && now - previous < ttlMs
    }
}
