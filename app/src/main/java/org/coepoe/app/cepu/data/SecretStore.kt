package org.coepoe.app.cepu.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.coepoe.app.cepu.engine.TemplateRenderer
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The stored value is lost for good; the user has to enter it again. */
class SecretLostException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

/** Secret values encrypted with a Keystore-held AES-256-GCM key; names are stored in the clear. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    fun names(): Set<String> = prefs.all.keys.toSet()

    fun put(name: String, value: String) {
        require(TemplateRenderer.isSecretName(name)) { "Invalid secret name: $name" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(name.toByteArray())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        save(prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)))
    }

    /** Null when unset. Any exception other than [SecretLostException] is a Keystore fault that may pass. */
    fun get(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            decrypt(name, Base64.decode(stored, Base64.NO_WRAP))
        } catch (e: IllegalArgumentException) {
            throw SecretLostException("Secret $name is corrupt", e)
        } catch (e: AEADBadTagException) {
            throw SecretLostException("Secret $name does not match its key", e)
        }
    }

    private fun decrypt(name: String, sealed: ByteArray): String {
        val key = existingKey() ?: throw SecretLostException("The key for stored secrets is gone")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(name.toByteArray())
        return String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
    }

    fun delete(name: String) = save(prefs.edit().remove(name))

    // commit, not apply: the caller must learn that a secret was not written.
    private fun save(editor: SharedPreferences.Editor) {
        if (!editor.commit()) throw IOException("Could not write secrets")
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(KEY_ALIAS, null) as SecretKey?

    private fun getOrCreateKey(): SecretKey =
        synchronized(LOCK) {
            existingKey() ?: KeyGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
                .apply {
                    init(
                        KeyGenParameterSpec
                            .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(KEY_BITS)
                            .build(),
                    )
                }.generateKey()
        }

    private companion object {
        // Shared by all instances, so two of them cannot both generate the key and orphan a value.
        val LOCK = Any()
        const val PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "cepu-secrets"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
