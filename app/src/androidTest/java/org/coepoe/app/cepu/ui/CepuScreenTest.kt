package org.coepoe.app.cepu.ui

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.coepoe.app.cepu.CepuApp
import org.coepoe.app.cepu.LocalHttpsServer
import org.coepoe.app.cepu.MainActivity
import org.coepoe.app.cepu.data.DeliveryLogEntity
import org.coepoe.app.cepu.data.DeliveryStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CepuScreenTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as CepuApp

    @get:Rule(order = 0)
    val local = LocalHttpsServer(app)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun click(text: String) = compose.onNodeWithText(text).performClick()

    private fun type(label: String, value: String) =
        compose.onNode(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(value)

    private fun await(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 15_000)

    @After
    fun clear() = listOf("rules", "delivery_logs").forEach {
        app.db.openHelper.writableDatabase.execSQL("DELETE FROM $it")
    }

    @Test
    fun ruleCanBeCreatedTestedToggledAndRetried() {
        click("Rules")
        click("New rule")
        type("Name", "My rule")
        compose.onNodeWithText("Save").performScrollTo().performClick()
        await("url must be a valid https URL")
        type("URL", local.server.url("/hook").toString())
        compose.activityRule.scenario.recreate()

        local.ok()
        compose.onNodeWithText("Test fire").performScrollTo().performClick()
        await("HTTP 200\nok")
        val body = checkNotNull(local.takeRequest()?.body).utf8()
        check("Test notification from Cepu" in body) { body }
        compose.onNodeWithText("Save").performScrollTo().performClick()
        await("My rule")

        val switch = compose.onNodeWithContentDescription("My rule enabled")
        switch.assertIsOn().performClick()
        compose.waitUntil(5_000) { !savedRule().enabled }
        switch.assertIsOff().performClick()
        compose.waitUntil(5_000) { savedRule().enabled }

        val id = insertFailure(savedRule().id)
        click("Logs")
        click("Failed")
        await("Bank: FAILED")
        click("Bank: FAILED")
        local.ok()
        click("Retry")
        checkNotNull(local.takeRequest())
        compose.waitUntil(15_000) { runBlocking { app.db.deliveryLogs().find(id) }?.status == DeliveryStatus.SUCCESS }
        click("All")
        await("Bank: SUCCESS")
    }

    @Test
    fun secretsCanBeSavedAndDeletedButNotRead() {
        click("Rules")
        click("Secrets")
        type("Name", "UI_TEST")
        type("Value", "s3cret")
        click("Save secret")
        compose.waitUntilAtLeastOneExists(hasContentDescription("Delete secret UI_TEST"), 5_000)
        assertEquals("s3cret", app.secrets.get("UI_TEST"))
        compose.onNodeWithText("s3cret").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete secret UI_TEST").performClick()
        compose.onNode(hasText("Cancel")).assertExists()
        compose.onNodeWithText("Delete secret UI_TEST? Rules that use it will fail.").assertExists()
        compose.onAllNodes(hasText("Delete"))[1].performClick()
        compose.waitUntil(5_000) { "UI_TEST" !in app.secrets.names() }
    }

    @Test
    fun aTypedSecretIsNotSavedInInstanceState() {
        click("Rules")
        click("Secrets")
        type("Value", "s3cret")
        compose.activityRule.scenario.recreate()
        if (compose.onAllNodes(hasText("Save secret")).fetchSemanticsNodes().isEmpty()) click("Secrets")
        val field = compose.onNode(hasText("Value") and hasSetTextAction()).fetchSemanticsNode()
        assertEquals("", field.config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun switchingRetentionOffErasesWhatWasKept() {
        app.keepContent = true
        val id = insertFailure("r")
        runBlocking { app.db.deliveryLogs().recordAttempt(id, DeliveryStatus.SUCCESS, 1, keepPayload = true) }
        click("Logs")
        click("Keep content of delivered notifications")
        await("erased.")
        assertEquals(false, app.keepContent)
        assertNull(runBlocking { app.db.deliveryLogs().find(id) }?.text)
    }

    @Test
    fun exportFilesAreTruncatedAndBounded() {
        val file = File(app.cacheDir, "export.json")
        val uri = Uri.fromFile(file)
        file.writeText("x".repeat(100))
        app.contentResolver.write(uri, "{}")
        assertEquals("{}", app.contentResolver.read(uri))
        file.writeText("x".repeat(1_000_001))
        assertThrows(IOException::class.java) { app.contentResolver.read(uri) }
        file.delete()
    }

    private fun savedRule() = runBlocking { app.db.rules().observeAll().first().single() }

    private fun insertFailure(ruleId: String) = runBlocking {
        app.db.deliveryLogs().insert(
            DeliveryLogEntity(
                eventId = "e", ruleId = ruleId, packageName = "p", appName = "Bank", title = "t", text = "x",
                postedAt = 0, status = DeliveryStatus.FAILED, attempt = 6, createdAt = System.currentTimeMillis(),
            ),
        )
    }
}
