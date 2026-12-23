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
        assertFalse(deduper.seen("a", now = 0))
        assertTrue(deduper.seen("a", now = 59))
        assertTrue(deduper.seen("a", now = 118))
        assertFalse(deduper.seen("a", now = 178))
    }

    @Test
    fun `identical content under another notification key passes`() {
        val deduper = NotificationDeduper()
        assertFalse(deduper.seen(listOf("key1", 1L, "Transfer", "Rp 10.000"), now = 0))
        assertFalse(deduper.seen(listOf("key2", 1L, "Transfer", "Rp 10.000"), now = 1))
        assertFalse(deduper.seen(listOf("key1", 2L, "Transfer", "Rp 10.000"), now = 2))
    }

    @Test
    fun `dedupe evicts the least recently seen entry`() {
        val deduper = NotificationDeduper(maxEntries = 2)
        listOf("a", "b", "a", "c").forEach { deduper.seen(it, now = 0) }
        assertTrue(deduper.seen("a", now = 1))
        assertFalse(deduper.seen("b", now = 1))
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
    fun `throttle spaces sends per rule and takes no slot beyond the maximum wait`() {
        val throttle = Throttle()
        fun reserve(rule: String, now: Long) = throttle.reserve(rule, throttleMs = 40, now, maxWaitMs = 60)
        assertEquals(listOf(0L, 40L, 80L, 80L), List(4) { reserve("a", now = 0) })
        assertEquals(0L, reserve("b", now = 0))
        assertEquals(60L, reserve("a", now = 20))
        assertEquals(0L, reserve("a", now = 500))
        assertEquals(listOf(0L, 0L), List(2) { throttle.reserve("c", throttleMs = 0, now = 0, maxWaitMs = 60) })
    }

    @Test
    fun `classifies responses`() {
        listOf(200, 204, 299).forEach { assertEquals("$it", Outcome.DELIVERED, classify(it)) }
        listOf(null, 408, 429, 500, 503, 599).forEach { assertEquals("$it", Outcome.RETRY, classify(it)) }
        listOf(301, 302, 400, 401, 404, 422).forEach { assertEquals("$it", Outcome.REJECTED, classify(it)) }
    }
}
