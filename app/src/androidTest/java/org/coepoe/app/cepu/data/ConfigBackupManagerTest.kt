package org.coepoe.app.cepu.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ConfigBackupManagerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val snapshot = File(context.cacheDir, "test-snapshot.json")
    private val manager = ConfigBackupManager(db, snapshot) { setOf("KNOWN") }

    private fun rule(id: String, name: String = id, url: String = "https://example.com/{{secret.KNOWN}}") =
        RuleConfig(id = id, name = name, action = ActionConfig(url = url, headers = mapOf("X" to "{{secret.NEW}}")))

    private suspend fun stored() = db.rules().getAll().map { it.toConfig() }

    @Before
    fun noSnapshot() {
        snapshot.delete()
    }

    @After
    fun close() {
        db.close()
        snapshot.delete()
    }

    @Test
    fun exportWipeImportRestoresTheRules() = runBlocking {
        val rules = listOf(rule("a"), rule("b").copy(enabled = false))
        db.rules().upsert(rules.map { it.toEntity(updatedAt = 1) })
        val exported = manager.export()
        db.rules().deleteAll()

        assertEquals(ImportResult.Imported(2, missingSecrets = setOf("NEW")), manager.import(exported))
        assertEquals(rules, stored())
    }

    @Test
    fun oneInvalidRuleChangesNothing() = runBlocking {
        db.rules().upsert(listOf(rule("a").toEntity(updatedAt = 1)))
        val before = db.rules().getAll()

        val badUrl = manager.import(encodeConfig(listOf(rule("a", name = "changed"), rule("b", url = "nope"))))
        val duplicate = manager.import(encodeConfig(listOf(rule("c"), rule("c"))))

        assertEquals(ImportResult.Rejected(listOf("b: url must be a valid https URL")), badUrl)
        assertEquals(ImportResult.Rejected(listOf("c: duplicate id")), duplicate)
        assertTrue(manager.import("{") is ImportResult.Rejected)
        assertEquals(before, db.rules().getAll())
        assertFalse(snapshot.exists())
    }

    @Test
    fun importUpsertsAndRevertRestoresTheExactPreviousSet() = runBlocking {
        val before = listOf(rule("a"), rule("b"))
        db.rules().upsert(before.map { it.toEntity(updatedAt = 1) })

        manager.import(encodeConfig(listOf(rule("b", name = "changed"), rule("c"))))
        assertEquals(setOf(rule("a"), rule("b", name = "changed"), rule("c")), stored().toSet())

        assertTrue(manager.revertLastImport())
        assertEquals(before, stored())
        assertFalse(manager.revertLastImport())
    }
}
