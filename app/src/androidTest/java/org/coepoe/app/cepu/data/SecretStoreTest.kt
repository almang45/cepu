package org.coepoe.app.cepu.data

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = SecretStore(context)
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    @After
    fun clear() = listOf("TEST_A", "TEST_B").forEach(store::delete)

    @Test
    fun storesOnlyCiphertextAndReadsItBack() {
        store.put("TEST_A", "tökén:123")

        assertEquals("tökén:123", SecretStore(context).get("TEST_A"))
        assertFalse(prefs.getString("TEST_A", "").orEmpty().contains("123"))
        assertEquals(setOf("TEST_A"), store.names())
        store.delete("TEST_A")
        assertNull(store.get("TEST_A"))
    }

    @Test
    fun ciphertextMovedToAnotherNameIsRejected() {
        store.put("TEST_A", "value")
        prefs.edit().putString("TEST_B", prefs.getString("TEST_A", null)).commit()

        assertThrows(GeneralSecurityException::class.java) { store.get("TEST_B") }
    }

    @Test
    fun corruptValueRaisesTheDocumentedException() {
        listOf("not base64!", "AAAA").forEach {
            prefs.edit().putString("TEST_B", it).commit()
            assertThrows(it, GeneralSecurityException::class.java) { store.get("TEST_B") }
        }
    }

    @Test
    fun readingAfterKeyLossFailsWithoutCreatingANewKey() {
        store.put("TEST_A", "value")
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry("cepu-secrets")

        assertThrows(GeneralSecurityException::class.java) { store.get("TEST_A") }
        assertFalse(keyStore.containsAlias("cepu-secrets"))
    }

    @Test
    fun rejectsNamesThatTemplatesCannotReference() {
        assertThrows(IllegalArgumentException::class.java) { store.put("a b", "value") }
    }
}
