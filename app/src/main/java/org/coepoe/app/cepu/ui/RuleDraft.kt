package org.coepoe.app.cepu.ui

import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.coepoe.app.cepu.data.ActionConfig
import org.coepoe.app.cepu.data.MatchConfig
import org.coepoe.app.cepu.data.RuleConfig
import org.coepoe.app.cepu.data.validate
import java.util.UUID

/** The editor's fields as typed; [check] turns them into a rule. */
@Serializable
data class RuleDraft(
    val id: String = UUID.randomUUID().toString(),
    val isNew: Boolean = true,
    val enabled: Boolean = true,
    val name: String = "",
    val packages: List<String> = emptyList(),
    val titleRegex: String = "",
    val textRegex: String = "",
    val method: String = "POST",
    val url: String = "https://",
    val headers: String = "Content-Type: application/json",
    val body: String = """{"app":"{{appName}}","title":"{{title}}","text":"{{text}}","id":"{{eventId}}"}""",
    val maxRetries: String = "5",
    val timeoutSec: String = "15",
    val throttleMs: String = "0",
) {
    constructor(rule: RuleConfig) : this(
        id = rule.id,
        isNew = false,
        enabled = rule.enabled,
        name = rule.name,
        packages = rule.match.packages,
        titleRegex = rule.match.titleRegex.orEmpty(),
        textRegex = rule.match.textRegex.orEmpty(),
        method = rule.action.method,
        url = rule.action.url,
        headers = rule.action.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" },
        body = rule.action.bodyTemplate.orEmpty(),
        maxRetries = rule.action.maxRetries.toString(),
        timeoutSec = rule.action.timeoutSec.toString(),
        throttleMs = rule.action.throttleMs.toString(),
    )

    /** The rule and no errors, or null and what to fix. */
    fun check(): Pair<RuleConfig?, List<String>> {
        val errors = mutableListOf<String>()
        val headerMap = LinkedHashMap<String, String>()
        headers.lines().filter { it.isNotBlank() }.forEach { line ->
            val name = line.substringBefore(':').trim()
            when {
                ':' !in line -> errors += "header '$line' must look like Name: value"
                headerMap.keys.any { it.equals(name, ignoreCase = true) } -> errors += "header '$name' appears twice"
                else -> headerMap[name] = line.substringAfter(':').trim()
            }
        }
        val retries = maxRetries.trim().toIntOrNull()
        val timeout = timeoutSec.trim().toIntOrNull()
        val throttle = throttleMs.trim().toLongOrNull()
        if (retries == null || timeout == null || throttle == null) {
            errors += "retries, timeout and throttle must be whole numbers"
        }
        val rule = RuleConfig(
            id = id,
            name = name.trim(),
            enabled = enabled,
            match = MatchConfig(packages, titleRegex.ifEmpty { null }, textRegex.ifEmpty { null }),
            action = ActionConfig(
                method = method,
                url = url.trim(),
                headers = headerMap,
                // The editor hides the body for GET but keeps what was typed.
                bodyTemplate = body.takeIf { method != "GET" && it.isNotBlank() },
                maxRetries = retries ?: 0,
                timeoutSec = timeout ?: 1,
                throttleMs = throttle ?: 0,
            ),
        )
        errors += rule.validate()
        return if (errors.isEmpty()) rule to errors else null to errors
    }

    companion object {
        val Saver = Saver<RuleDraft?, String>(
            save = { draft -> Json.encodeToString(draft) },
            restore = { Json.decodeFromString<RuleDraft?>(it) },
        )
    }
}
