package org.coepoe.app.cepu.engine

/** Spaces out sends per rule. State is in memory: every worker runs in the app process. */
class Throttle {
    private val nextFree = HashMap<String, Long>()

    /** Takes the next free slot and returns the milliseconds until it starts. */
    @Synchronized
    fun reserve(ruleId: String, throttleMs: Long, now: Long): Long {
        if (throttleMs == 0L) return 0
        val wait = maxOf(0, (nextFree[ruleId] ?: now) - now)
        nextFree[ruleId] = now + wait + throttleMs
        return wait
    }
}
