package ru.therapycopilot.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import ru.therapycopilot.gigachat.SecretStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreSecretStore(
    context: Context,
    private val name: String = "gigachat",
) : SecretStore {
    private val prefs = context.getSharedPreferences("${name}_secret", Context.MODE_PRIVATE)
    private val alias = "therapy_${name}_aes"

    // Shared by every screen, so a key kept only in memory also works for recognition.
    private var memoryKey: String?
        get() = memory[name]
        set(value) {
            if (value == null) memory.remove(name) else memory[name] = value
        }

    override fun readKey(): String? {
        memoryKey?.let { return it }
        val packed = prefs.getString(BLOB, null) ?: return null
        return runCatching { decrypt(packed) }.getOrNull()?.also { memoryKey = it }
    }

    override fun writeKey(key: String, persistEncrypted: Boolean) {
        memoryKey = key
        if (persistEncrypted) {
            prefs.edit().putString(BLOB, encrypt(key)).apply()
        } else {
            prefs.edit().remove(BLOB).apply()
        }
    }

    override fun forget() {
        memoryKey = null
        prefs.edit().remove(BLOB).apply()
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(alias)) {
            keyStore.deleteEntry(alias)
        }
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(packed: String): String {
        val bytes = Base64.decode(packed, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, 12)
        val encrypted = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private val memory = java.util.concurrent.ConcurrentHashMap<String, String>()
        private const val BLOB = "blob"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
