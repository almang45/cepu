package org.coepoe.app.cepu.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.RuleConfig
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.UUID

/** Sends [rule] once with sample content and describes the outcome. Nothing is logged or retried. */
suspend fun CepuApp.testFire(rule: RuleConfig): String = withContext(Dispatchers.IO) {
    val now = System.currentTimeMillis()
    val sample = DeliveryLogEntity(
        eventId = UUID.randomUUID().toString(),
        ruleId = rule.id,
        packageName = rule.match.packages.firstOrNull() ?: packageName,
        appName = "Cepu",
        title = "Test title",
        text = "Test notification from Cepu",
        postedAt = now,
        createdAt = now,
    )
    try {
        val reply = http.send(rule, buildRequest(rule, sample, secrets::get))
        listOfNotNull(reply.error, reply.httpCode?.let { "HTTP $it" }, reply.snippet?.take(512)).joinToString("\n")
    } catch (e: UndeliverableException) {
        e.message.orEmpty()
    } catch (_: GeneralSecurityException) {
        SECRET_LOST
    } catch (_: ProviderException) {
        "The Android Keystore did not respond; try again"
    }
}
