package org.coepoe.app.cepu.engine

/** Spaces out sends per rule. State is in memory: every worker runs in the app process. */
class Throttle {
    private val nextFree = HashMap<String, Long>()

    /** Milliseconds to wait before sending. The slot is taken only when that is at most [maxWaitMs]. */
    @Synchronized
    fun reserve(ruleId: String, throttleMs: Long, now: Long, maxWaitMs: Long): Long {
        if (throttleMs == 0L) return 0
        val wait = maxOf(0, (nextFree[ruleId] ?: now) - now)
        if (wait <= maxWaitMs) nextFree[ruleId] = now + wait + throttleMs
        return wait
    }
}
