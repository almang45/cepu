package org.coepoe.app.cepu.ui

import org.coepoe.app.cepu.data.ActionConfig
import org.coepoe.app.cepu.data.MatchConfig
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.mayLoopThroughTelegram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleDraftTest {
    private val rule = RuleConfig(
        id = "r",
        name = "Rule",
        enabled = false,
        match = MatchConfig(listOf("com.bank"), textRegex = " Rp"),
        action = ActionConfig(
            url = "https://example.com/a:b",
            headers = mapOf("Content-Type" to "application/json", "X-Url" to "https://x: y"),
            bodyTemplate = "{\"t\":\"{{title}}\"}",
            throttleMs = 1000,
        ),
    )

    @Test
    fun `an unchanged draft gives back the same rule`() {
        assertEquals(rule to emptyList<String>(), RuleDraft(rule).check())
    }

    @Test
    fun `the default draft only needs a name and a host`() {
        assertEquals(emptyList<String>(), RuleDraft(name = "n", url = "https://example.com").check().second)
    }

    @Test
    fun `GET drops the hidden body`() {
        val (result, errors) = RuleDraft(rule).copy(method = "GET").check()
        assertEquals(emptyList<String>(), errors)
        assertNull(result?.action?.bodyTemplate)
    }

    @Test
    fun `reports bad headers and numbers`() {
        val draft = RuleDraft(rule).copy(headers = "Content-Type: application/json\nnope\ncontent-type: x", maxRetries = "a")
        val (result, errors) = draft.check()
        assertNull(result)
        assertEquals(
            listOf(
                "header 'nope' must look like Name: value",
                "header 'content-type' appears twice",
                "retries, timeout and throttle must be whole numbers",
            ),
            errors,
        )
    }

    @Test
    fun `warns only when Telegram can feed itself`() {
        fun loops(url: String, vararg packages: String) =
            rule.copy(match = MatchConfig(packages.toList()), action = rule.action.copy(url = url)).mayLoopThroughTelegram()
        assertTrue(loops("https://api.telegram.org/bot1/sendMessage"))
        assertTrue(loops("https://api.telegram.org/bot1/sendMessage", "org.telegram.messenger"))
        assertTrue(loops("https://api.telegram.org/bot1/sendMessage", "org.thunderdog.challegram"))
        assertFalse(loops("https://api.telegram.org/bot1/sendMessage", "com.bank"))
        assertFalse(loops("https://example.com", "org.telegram.messenger"))
    }
}
