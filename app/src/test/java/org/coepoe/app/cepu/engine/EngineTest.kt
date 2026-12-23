package org.coepoe.app.cepu.engine

import org.coepoe.app.cepu.data.ActionConfig
import org.coepoe.app.cepu.data.MatchConfig
import org.coepoe.app.cepu.data.RuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private fun matcher(match: MatchConfig) =
        RuleMatcher(RuleConfig("r", "Rule", match = match, action = ActionConfig(url = "https://example.com")))

    @Test
    fun `dedupe drops repeats until the TTL has passed since the last sighting`() {
        val deduper = NotificationDeduper(ttlMs = 60)
        assertFalse(deduper.seen("a", 1, "", "", now = 0))
        assertTrue(deduper.seen("a", 1, "", "", now = 59))
        assertTrue(deduper.seen("a", 1, "", "", now = 118))
        assertFalse(deduper.seen("a", 1, "", "", now = 178))
    }

    @Test
    fun `a difference in key, time, title or text is another notification`() {
        val deduper = NotificationDeduper()
        assertFalse(deduper.seen("key1", 1, "Transfer", "Rp 10.000", now = 0))
        assertFalse(deduper.seen("key2", 1, "Transfer", "Rp 10.000", now = 0))
        assertFalse(deduper.seen("key1", 2, "Transfer", "Rp 10.000", now = 0))
        assertFalse(deduper.seen("key1", 1, "Transfer 2", "Rp 10.000", now = 0))
        assertFalse(deduper.seen("key1", 1, "Transfer", "Rp 20.000", now = 0))
        assertTrue(deduper.seen("key1", 1, "Transfer", "Rp 10.000", now = 0))
    }

    @Test
    fun `dedupe evicts the least recently seen entry`() {
        val deduper = NotificationDeduper(maxEntries = 2)
        listOf("a", "b", "a", "c").forEach { deduper.seen(it, 1, "", "", now = 0) }
        assertTrue(deduper.seen("a", 1, "", "", now = 1))
        assertFalse(deduper.seen("b", 1, "", "", now = 1))
    }

    @Test
    fun `matches on package, title and text together`() {
        assertTrue(matcher(MatchConfig()).matches("any.app", "", ""))
        val bank = matcher(MatchConfig(listOf("com.bank"), titleRegex = "^Transfer", textRegex = "(?i)rp"))
        assertTrue(bank.matches("com.bank", "Transfer masuk", "sebesar\nRP 10.000"))
        assertFalse(bank.matches("com.bank.other", "Transfer masuk", "Rp 1"))
        assertFalse(bank.matches("com.bank", "Promo Transfer", "Rp 1"))
        assertFalse(bank.matches("com.bank", "Transfer masuk", "gagal"))
    }

    @Test
    fun `throttle gives every delivery of a rule its own slot`() {
        val throttle = Throttle()
        fun reserve(rule: String, now: Long) = throttle.reserve(rule, throttleMs = 40, now)
        assertEquals(listOf(0L, 40L, 80L, 120L), List(4) { reserve("a", now = 0) })
        assertEquals(0L, reserve("b", now = 0))
        assertEquals(140L, reserve("a", now = 20))
        assertEquals(0L, reserve("a", now = 500))
        assertEquals(listOf(0L, 0L), List(2) { throttle.reserve("c", throttleMs = 0, now = 0) })
    }

    @Test
    fun `classifies responses`() {
        listOf(200, 204, 299).forEach { assertEquals("$it", Outcome.DELIVERED, classify(it)) }
        listOf(null, 408, 429, 500, 503, 599).forEach { assertEquals("$it", Outcome.RETRY, classify(it)) }
        listOf(301, 302, 400, 401, 404, 422).forEach { assertEquals("$it", Outcome.REJECTED, classify(it)) }
    }
}
