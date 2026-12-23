package org.coepoe.app.cepu.engine

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.contentType
import org.coepoe.app.cepu.data.isJsonBody
import java.net.URLEncoder
import java.time.Instant

/** A delivery that no retry can fix. The message is stored in the log, so it must not contain secret values. */
class UndeliverableException(message: String) : Exception(message)

fun buildRequest(rule: RuleConfig, log: DeliveryLogEntity, secret: (name: String) -> String?): Request {
    fun secretValue(name: String) = secret(name) ?: throw UndeliverableException("Secret $name is not set")

    fun render(template: String, escape: (String) -> String) =
        TemplateRenderer.render(template) { placeholder ->
            escape(TemplateRenderer.secretName(placeholder)?.let(::secretValue) ?: log.field(placeholder))
        }

    // Secrets go in raw: they may hold a whole URL, or characters such as the ":" in a bot token.
    fun renderUrl(field: (String) -> String) =
        TemplateRenderer.render(rule.action.url) { placeholder ->
            TemplateRenderer.secretName(placeholder)?.let(::secretValue) ?: field(placeholder)
        }.toHttpUrlOrNull()

    val action = rule.action
    val url = renderUrl { percentEncode(log.field(it)) }
    if (url == null || !url.isHttps) throw UndeliverableException("The rendered URL is not a valid https URL")
    // Only now are the secrets known: one without a "/" after its host lets a field extend that host, and a
    // field of ".." removes path segments.
    val withoutFields = renderUrl { "" }
    if (url.host != withoutFields?.host || url.port != withoutFields.port || url.pathSize != withoutFields.pathSize) {
        throw UndeliverableException("The notification text would change the URL's host or path")
    }

    val bodyEscape: (String) -> String = when {
        rule.isJsonBody() -> TemplateRenderer::escapeJson
        rule.contentType()?.contains("x-www-form-urlencoded", ignoreCase = true) == true -> ::percentEncode
        else -> { value -> value }
    }
    // No media type here: OkHttp would let it override the rule's own Content-Type header.
    val body = if (action.method == "GET") {
        null
    } else {
        action.bodyTemplate?.let { render(it, bodyEscape) }.orEmpty().toByteArray().toRequestBody(null)
    }
    return Request.Builder()
        .url(url)
        .apply { action.headers.forEach { (name, value) -> header(name, render(value, ::headerSafe)) } }
        .method(action.method, body)
        .build()
}

private fun DeliveryLogEntity.field(name: String): String =
    when (name) {
        "package" -> packageName
        "appName" -> appName
        "title" -> title.orEmpty()
        "text" -> text.orEmpty()
        "eventId" -> eventId
        "timestamp" -> postedAt.toString()
        "isoTime" -> Instant.ofEpochMilli(postedAt).toString()
        else -> throw UndeliverableException("Unknown placeholder {{$name}}")
    }

private fun percentEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

// OkHttp rejects anything else, and a line break would let a notification add headers.
private fun headerSafe(value: String): String = value.filter { it in ' '..'~' }
