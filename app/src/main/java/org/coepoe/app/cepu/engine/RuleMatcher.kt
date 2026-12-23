package org.coepoe.app.cepu.engine

import org.coepoe.app.cepu.data.RuleConfig

/** A rule with its regexes compiled once. */
class RuleMatcher(val rule: RuleConfig) {
    private val packages = rule.match.packages.toSet()
    private val titleRegex = rule.match.titleRegex?.let(::Regex)
    private val textRegex = rule.match.textRegex?.let(::Regex)

    fun matches(packageName: String, title: String, text: String): Boolean =
        (packages.isEmpty() || packageName in packages) &&
            titleRegex?.containsMatchIn(title) != false &&
            textRegex?.containsMatchIn(text) != false
}
