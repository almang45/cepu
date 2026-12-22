package org.coepoe.app.cepu.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateRendererTest {
    @Test
    fun `placeholder text inside a value stays literal`() {
        val rendered = TemplateRenderer.render("{{title}}/{{secret.TOKEN}}") {
            if (it == "title") "{{secret.TOKEN}}" else "s3cret"
        }
        assertEquals("{{secret.TOKEN}}/s3cret", rendered)
    }

    @Test
    fun `escaped value survives a JSON round trip`() {
        val value = "\"quoted\" \\ back\nline\t\u0001 é 😀 \$1"
        val rendered = TemplateRenderer.render("{\"t\":\"{{text}}\"}") { TemplateRenderer.escapeJson(value) }
        assertEquals(value, Json.parseToJsonElement(rendered).jsonObject.getValue("t").jsonPrimitive.content)
    }

    @Test
    fun `reports secret names and unknown placeholders`() {
        val template = "{{title}} {{secret.A}} {{secret.}} {{ text }} {{foo}}"
        assertEquals(setOf("A"), TemplateRenderer.secretNames(template))
        assertEquals(setOf("secret.", " text ", "foo"), TemplateRenderer.unknownPlaceholders(template))
    }
}
