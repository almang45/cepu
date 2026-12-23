package org.coepoe.app.cepu.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
    /** Null sends an empty body for POST, PUT and PATCH. */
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

private const val TELEGRAM_X = "org.thunderdog.challegram"

/** True when the bot's own message could show up as a Telegram notification and trigger this rule again. */
fun RuleConfig.mayLoopThroughTelegram(): Boolean =
    "api.telegram.org" in action.url &&
        (match.packages.isEmpty() || match.packages.any { it.startsWith("org.telegram.") || it == TELEGRAM_X })

/** Every problem that would make this rule fail at delivery time; empty when it is valid. */
fun RuleConfig.validate(): List<String> =
    buildList {
        if (id.isBlank()) add("id is blank")
        if (name.isBlank()) add("name is blank")
        match.packages.filterNot(PACKAGE_NAME::matches).forEach { add("package '$it' is not a package name") }
        if (match.packages.toSet().size != match.packages.size) add("a package is listed twice")
        regexError("titleRegex", match.titleRegex)?.let(::add)
        regexError("textRegex", match.textRegex)?.let(::add)
        if (action.method !in METHODS) add("method must be one of $METHODS")
        if (action.method == "GET" && action.bodyTemplate != null) add("GET cannot have a bodyTemplate")
        if (action.bodyTemplate.orEmpty().length > MAX_BODY_CHARS) add("bodyTemplate is longer than $MAX_BODY_CHARS characters")
        if (action.maxRetries !in MAX_RETRIES) add("maxRetries must be in $MAX_RETRIES")
        if (action.timeoutSec !in TIMEOUT_SEC) add("timeoutSec must be in $TIMEOUT_SEC")
        if (action.throttleMs !in THROTTLE_MS) add("throttleMs must be in $THROTTLE_MS")
        templates.flatMap(TemplateRenderer::unknownPlaceholders).forEach { add("unknown placeholder {{$it}}") }
        if (templates.any(TemplateRenderer::hasUnclosedPlaceholder)) add("unclosed placeholder")
        if (hasFieldInHost(action.url)) add("url host may only use secret placeholders")
        if (!isUrlValid(action.url)) add("url must be a valid https URL")
        action.headers.forEach { (name, value) ->
            try {
                headersOf(name, TemplateRenderer.render(value) { "x" })
            } catch (_: IllegalArgumentException) {
                add("header '$name' has an invalid name or value")
            }
        }
        if (action.bodyTemplate != null && contentType() == null) add("bodyTemplate needs a Content-Type header")
        if (isJsonBody() && action.bodyTemplate?.let(::rendersToJson) == false) {
            add("bodyTemplate does not render to valid JSON")
        }
    }

private val METHODS = setOf("POST", "PUT", "PATCH", "GET")

private val PACKAGE_NAME = Regex("""[A-Za-z]\w*(\.\w+)*""")

// The editor keeps its text in saved instance state, which Android limits to about 1 MB.
private const val MAX_BODY_CHARS = 50_000

// Bounded so a dead endpoint cannot keep notification content queued for days.
private val MAX_RETRIES = 0..10

// WorkManager stops a worker after 10 minutes, so a single wait has to stay well below that.
private val TIMEOUT_SEC = 1..300
private val THROTTLE_MS = 0L..60_000L

private val HOST = Regex("""^\s*https?:[/\\]*([^/\\?#]*)""", RegexOption.IGNORE_CASE)
private val JSON_STRING = Regex(""""[^"\\]*(?:\\.[^"\\]*)*"""")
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

// A notification must not choose which server receives the rule's secrets.
private fun hasFieldInHost(url: String): Boolean {
    val host = HOST.find(url)?.groupValues?.get(1) ?: return false
    return "{{" in host.replace(Regex("""\{\{secret\.\w+\}\}"""), "")
}

fun RuleConfig.contentType(): String? =
    action.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value

/** Decides both the validation here and the escaping at delivery, so the two cannot disagree. */
fun RuleConfig.isJsonBody(): Boolean =
    contentType()?.let { type -> listOf("/json", "+json").any { type.contains(it, ignoreCase = true) } } == true

private fun rendersToJson(template: String): Boolean {
    val rendered = TemplateRenderer.render(template) { placeholder ->
        // Numeric values may stand unquoted; any other field must sit inside a JSON string.
        val numeric = placeholder == "timestamp" || TemplateRenderer.secretName(placeholder) != null
        if (numeric) "1" else TemplateRenderer.escapeJson("a \"b\"\n")
    }
    // The parser accepts raw control characters inside strings; strict servers do not.
    if (JSON_STRING.findAll(rendered).any { match -> match.value.any { it < ' ' } }) return false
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
            element.isString || element.content == "true" || element.content == "false" || JSON_NUMBER.matches(element.content)
    }
