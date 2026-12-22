package org.coepoe.app.cepu.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.coepoe.app.cepu.engine.TemplateRenderer

const val CONFIG_SCHEMA_VERSION = 1

@Serializable
data class ConfigFile(val schemaVersion: Int, val rules: List<RuleConfig>)

@Serializable
data class RuleConfig(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val match: MatchConfig = MatchConfig(),
    val action: ActionConfig,
)

@Serializable
data class MatchConfig(
    val packages: List<String> = emptyList(),
    val titleRegex: String? = null,
    val textRegex: String? = null,
)

@Serializable
data class ActionConfig(
    val method: String = "POST",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyTemplate: String? = null,
    val maxRetries: Int = 5,
    val timeoutSec: Int = 15,
    val throttleMs: Long = 0,
)

private val configJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

fun encodeConfig(rules: List<RuleConfig>): String =
    configJson.encodeToString(ConfigFile(CONFIG_SCHEMA_VERSION, rules))

/** Throws [SerializationException] on malformed JSON, unknown keys or an unsupported schema version. */
fun decodeConfig(text: String): List<RuleConfig> {
    val root = configJson.parseToJsonElement(text)
    // Checked before decoding, so a newer file reports its version rather than an unknown key.
    val version = ((root as? JsonObject)?.get("schemaVersion") as? JsonPrimitive)?.intOrNull
    if (version != CONFIG_SCHEMA_VERSION) throw SerializationException("Unsupported schemaVersion: $version")
    return configJson.decodeFromJsonElement(ConfigFile.serializer(), root).rules
}

fun RuleConfig.toEntity(updatedAt: Long) =
    RuleEntity(
        id = id,
        name = name,
        enabled = enabled,
        packagesJson = Json.encodeToString(match.packages),
        titleRegex = match.titleRegex,
        textRegex = match.textRegex,
        method = action.method,
        url = action.url,
        headersJson = Json.encodeToString(action.headers),
        bodyTemplate = action.bodyTemplate,
        maxRetries = action.maxRetries,
        timeoutSec = action.timeoutSec,
        throttleMs = action.throttleMs,
        updatedAt = updatedAt,
    )

fun RuleEntity.toConfig() =
    RuleConfig(
        id = id,
        name = name,
        enabled = enabled,
        match = MatchConfig(Json.decodeFromString(packagesJson), titleRegex, textRegex),
        action = ActionConfig(
            method = method,
            url = url,
            headers = Json.decodeFromString(headersJson),
            bodyTemplate = bodyTemplate,
            maxRetries = maxRetries,
            timeoutSec = timeoutSec,
            throttleMs = throttleMs,
        ),
    )

private val RuleConfig.templates: List<String>
    get() = listOfNotNull(action.url, action.bodyTemplate) + action.headers.values

fun RuleConfig.secretNames(): Set<String> = templates.flatMap(TemplateRenderer::secretNames).toSet()

/** Every problem that would make this rule fail at delivery time; empty when it is valid. */
fun RuleConfig.validate(): List<String> =
    buildList {
        if (id.isBlank()) add("id is blank")
        if (name.isBlank()) add("name is blank")
        regexError("titleRegex", match.titleRegex)?.let(::add)
        regexError("textRegex", match.textRegex)?.let(::add)
        if (action.method !in METHODS) add("method must be one of $METHODS")
        if (action.method == "GET" && action.bodyTemplate != null) add("GET cannot have a bodyTemplate")
        if (action.maxRetries < 0) add("maxRetries must not be negative")
        if (action.timeoutSec !in TIMEOUT_SEC) add("timeoutSec must be in $TIMEOUT_SEC")
        if (action.throttleMs !in THROTTLE_MS) add("throttleMs must be in $THROTTLE_MS")
        templates.flatMap(TemplateRenderer::unknownPlaceholders).forEach { add("unknown placeholder {{$it}}") }
        if (!isUrlValid(action.url)) add("url must be a valid https URL")
        action.headers.forEach { (name, value) ->
            try {
                headersOf(name, TemplateRenderer.render(value) { "x" })
            } catch (_: IllegalArgumentException) {
                add("header '$name' has an invalid name or value")
            }
        }
        if (isJsonBody() && action.bodyTemplate?.let(::rendersToJson) == false) {
            add("bodyTemplate does not render to valid JSON")
        }
    }

private val METHODS = setOf("POST", "PUT", "PATCH", "GET")

// WorkManager stops a worker after 10 minutes; both waits happen inside one run.
private val TIMEOUT_SEC = 1..300
private val THROTTLE_MS = 0L..60_000L

private val JSON_NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")

private fun regexError(field: String, pattern: String?): String? =
    try {
        pattern?.let(::Regex)
        null
    } catch (e: IllegalArgumentException) {
        "$field is not a valid regex: ${e.message}"
    }

private fun isUrlValid(url: String): Boolean {
    // The whole URL may be a secret (webhook URLs often are), and its value is not known here.
    if (url.startsWith("{{secret.")) return true
    return TemplateRenderer.render(url) { "x" }.toHttpUrlOrNull()?.isHttps == true
}

private fun RuleConfig.isJsonBody(): Boolean =
    action.headers.any { (name, value) ->
        name.equals("Content-Type", ignoreCase = true) && value.contains("application/json", ignoreCase = true)
    }

private fun rendersToJson(template: String): Boolean {
    val rendered = TemplateRenderer.render(template) { placeholder ->
        // Numeric values may stand unquoted; any other field must sit inside a JSON string.
        val numeric = placeholder == "timestamp" || TemplateRenderer.isSecret(placeholder)
        if (numeric) "1" else TemplateRenderer.escapeJson("a \"b\"\n")
    }
    return try {
        isStrictJson(Json.parseToJsonElement(rendered))
    } catch (_: SerializationException) {
        false
    }
}

// parseToJsonElement accepts any bare word as a literal, so unquoted values need their own check.
private fun isStrictJson(element: JsonElement): Boolean =
    when (element) {
        is JsonObject -> element.values.all(::isStrictJson)
        is JsonArray -> element.all(::isStrictJson)
        is JsonNull -> true
        is JsonPrimitive ->
            element.isString || element.booleanOrNull != null || JSON_NUMBER.matches(element.content)
    }
