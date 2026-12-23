package org.coepoe.app.cepu.engine

import kotlinx.serialization.json.Json

object TemplateRenderer {
    private const val SECRET_PREFIX = "secret."
    private val PLACEHOLDER = Regex("""\{\{([^{}]*)\}\}""")
    private val SECRET_NAME = Regex("[A-Za-z0-9_]+")
    private val FIELDS = setOf("package", "appName", "title", "text", "eventId", "timestamp", "isoTime")

    fun isSecretName(name: String): Boolean = SECRET_NAME.matches(name)

    fun secretNames(template: String): Set<String> =
        placeholders(template).mapNotNull(::secretName).toSet()

    fun unknownPlaceholders(template: String): Set<String> =
        placeholders(template).filterNot { it in FIELDS || secretName(it) != null }.toSet()

    /** True when a "{{" is left that does not open a complete placeholder. */
    fun hasUnclosedPlaceholder(template: String): Boolean = "{{" in PLACEHOLDER.replace(template, "")

    /**
     * Replaces each placeholder with [value] in a single pass. Substituted text is never scanned again, so a
     * notification containing "{{secret.X}}" cannot pull a secret into the request.
     */
    fun render(template: String, value: (placeholder: String) -> String): String =
        PLACEHOLDER.replace(template) { value(it.groupValues[1]) }

    /** Escapes [value] for use inside a quoted JSON string. */
    fun escapeJson(value: String): String = Json.encodeToString(value).removeSurrounding("\"")

    /** The secret that [placeholder] refers to, or null when it is a notification field. */
    fun secretName(placeholder: String): String? =
        placeholder.takeIf { it.startsWith(SECRET_PREFIX) }?.removePrefix(SECRET_PREFIX)?.takeIf(::isSecretName)

    private fun placeholders(template: String): List<String> =
        PLACEHOLDER.findAll(template).map { it.groupValues[1] }.toList()
}
