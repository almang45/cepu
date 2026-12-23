package org.coepoe.app.cepu.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.coepoe.app.cepu.data.ActionConfig
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.RuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class WebhookRequestTest {
    private val secrets = mapOf("TOKEN" to "12:ab-C", "KEY" to "k3y\n", "HOOK" to "https://hooks.example.com/x?y=1")
    private val log = DeliveryLogEntity(
        eventId = "e-1", ruleId = "r", packageName = "com.app", appName = "App",
        title = "a/b?c&d \"é\"", text = "line1\nline2 {{secret.TOKEN}}", postedAt = 1_700_000_000_000, createdAt = 0,
    )

    private fun build(action: ActionConfig, log: DeliveryLogEntity = this.log) =
        buildRequest(RuleConfig("r", "Rule", action = action), log, secrets::get)

    private fun Request.bodyText() = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()

    @Test
    fun `fills a JSON body and keeps the rule's content type`() {
        val request = build(
            ActionConfig(
                url = "https://example.com/bot{{secret.TOKEN}}/send",
                headers = mapOf("Content-Type" to "application/json"),
                bodyTemplate = """{"t":"{{title}}","x":"{{text}}","ts":{{timestamp}},"iso":"{{isoTime}}","id":"{{eventId}}"}""",
            ),
        )
        val body = Json.parseToJsonElement(request.bodyText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals("https://example.com/bot12:ab-C/send", request.url.toString())
        assertEquals("application/json", request.header("Content-Type"))
        assertNull(request.body?.contentType())
        assertEquals(
            mapOf("t" to log.title, "x" to log.text, "ts" to "1700000000000", "iso" to "2023-11-14T22:13:20Z", "id" to "e-1"),
            body,
        )
    }

    @Test
    fun `notification text cannot change the URL structure`() {
        val request = build(ActionConfig(method = "GET", url = "https://example.com/n/{{title}}?q={{title}}&z=1"))
        assertEquals(listOf("n", log.title), request.url.pathSegments)
        assertEquals(log.title, request.url.queryParameter("q"))
        assertEquals(setOf("q", "z"), request.url.queryParameterNames)
        assertNull(request.body)
    }

    @Test
    fun `notification text that would change the host or path fails`() {
        fun send(url: String, title: String, base: String = "https://example.com") =
            buildRequest(RuleConfig("r", "Rule", action = ActionConfig(url = url)), log.copy(title = title)) { base }

        fun assertFails(url: String, title: String, base: String = "https://example.com") {
            assertThrows("$url $title", UndeliverableException::class.java) { send(url, title, base) }
        }
        assertFails("{{secret.BASE}}{{title}}", ".evil.com")
        assertFails("{{secret.BASE}}{{title}}", "evil.com", base = "https://")
        assertFails("{{secret.BASE}}{{title}}", "99", base = "https://example.com:4")
        assertFails("https://example.com/users/{{title}}/notify", "..")
        assertFails("https://example.com/users/{{title}}/notify", ".")
        assertFails("https://example.com/users/{{title}}", "..")
        assertEquals("/a..b/c", send("{{secret.BASE}}/{{title}}/c", "a..b").url.encodedPath)
    }

    @Test
    fun `header values lose line breaks and non-ASCII characters`() {
        val request = build(
            ActionConfig(
                url = "{{secret.HOOK}}",
                headers = mapOf("X-Title" to "{{title}}", "X-Text" to "{{text}}", "X-Key" to "{{secret.KEY}}"),
            ),
            log.copy(text = "a\r\nX-Evil: 1"),
        )
        assertEquals("https://hooks.example.com/x?y=1", request.url.toString())
        assertEquals("a/b?c&d \"\"", request.header("X-Title"))
        assertEquals("aX-Evil: 1", request.header("X-Text"))
        assertEquals("k3y", request.header("X-Key"))
        assertNull(request.header("X-Evil"))
        assertEquals("", request.bodyText())
    }

    @Test
    fun `form bodies are encoded and plain bodies are not`() {
        fun body(type: String) = build(
            ActionConfig(url = "https://example.com", headers = mapOf("content-type" to type), bodyTemplate = "t={{title}}"),
        ).bodyText()
        assertEquals("t=a%2Fb%3Fc%26d%20%22%C3%A9%22", body("application/x-www-form-urlencoded"))
        assertEquals("t=${log.title}", body("text/plain"))
    }

    @Test
    fun `missing secrets and bad URLs fail without exposing values`() {
        fun failure(url: String, vararg headers: Pair<String, String>) =
            assertThrows(UndeliverableException::class.java) { build(ActionConfig(url = url, headers = mapOf(*headers))) }
        assertEquals("Secret GONE is not set", failure("https://example.com", "X" to "{{secret.GONE}}").message)
        assertFalse(failure("{{secret.TOKEN}}").message.orEmpty().contains("12:ab-C"))
        failure("http://example.com")
    }
}
