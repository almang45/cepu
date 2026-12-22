package org.coepoe.app.cepu.data

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleConfigTest {
    private val json = mapOf("Content-Type" to "application/json")
    private val valid = RuleConfig(
        id = "r1",
        name = "Rule",
        match = MatchConfig(listOf("com.example"), textRegex = "(?i)(Rp|IDR)"),
        action = ActionConfig(
            url = "https://api.example.com/bot{{secret.TOKEN}}/send",
            headers = json + ("X-Key" to "{{secret.KEY}}"),
            bodyTemplate = """{"a":{"t":"[{{appName}}] {{title}}","ts":{{timestamp}},"id":{{secret.CHAT}}}}""",
        ),
    )

    private fun action(change: ActionConfig.() -> ActionConfig) = valid.copy(action = valid.action.change())

    @Test
    fun `accepts a valid rule and lists its secrets`() {
        assertEquals(emptyList<String>(), valid.validate())
        assertEquals(setOf("TOKEN", "KEY", "CHAT"), valid.secretNames())
        assertEquals(emptyList<String>(), action { copy(url = "{{secret.HOOK_URL}}") }.validate())
    }

    @Test
    fun `rejects each kind of broken rule`() {
        val broken = mapOf(
            "id" to valid.copy(id = " "),
            "name" to valid.copy(name = ""),
            "titleRegex" to valid.copy(match = MatchConfig(titleRegex = "(")),
            "textRegex" to valid.copy(match = MatchConfig(textRegex = "[")),
            "method" to action { copy(method = "DELETE") },
            "GET" to action { copy(method = "GET") },
            "maxRetries" to action { copy(maxRetries = -1) },
            "timeoutSec" to action { copy(timeoutSec = 0) },
            "throttleMs" to action { copy(throttleMs = -1) },
            "unknown placeholder {{titel}}" to action { copy(bodyTemplate = "{\"a\":\"{{titel}}\"}") },
            "url" to action { copy(url = "http://example.com") },
            "header" to action { copy(headers = json + ("X-Key" to "a\r\nb")) },
            "bodyTemplate" to action { copy(bodyTemplate = "{\"a\":\"{{title}}\"") },
        )
        broken.forEach { (expected, rule) ->
            val errors = rule.validate()
            assertEquals("$expected -> $errors", 1, errors.size)
            assertTrue("$expected -> $errors", errors.single().startsWith(expected))
        }
    }

    @Test
    fun `rejects an unquoted text placeholder in a JSON body`() {
        assertEquals(1, action { copy(bodyTemplate = "{\"a\":{{title}}}") }.validate().size)
    }

    @Test
    fun `does not require JSON for other content types`() {
        val text = action { copy(headers = mapOf("Content-Type" to "text/plain"), bodyTemplate = "{{title}}") }
        assertEquals(emptyList<String>(), text.validate())
    }

    @Test
    fun `config survives encoding and entity conversion`() {
        assertEquals(listOf(valid), decodeConfig(encodeConfig(listOf(valid))))
        assertEquals(valid, valid.toEntity(updatedAt = 1).toConfig())
    }

    @Test
    fun `rejects unsupported versions, unknown keys and malformed files`() {
        val newer = """{"schemaVersion":2,"rules":[],"extra":1}"""
        val error = assertThrows(SerializationException::class.java) { decodeConfig(newer) }
        assertEquals("Unsupported schemaVersion: 2", error.message)
        listOf("", "[]", "{\"rules\":[]}", "{\"schemaVersion\":1,\"rules\":[],\"x\":1}").forEach {
            assertThrows(it, SerializationException::class.java) { decodeConfig(it) }
        }
    }
}
