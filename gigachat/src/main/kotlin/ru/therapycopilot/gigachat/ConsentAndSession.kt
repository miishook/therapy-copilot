package ru.therapycopilot.gigachat

class CloudSession {
    @Volatile
    var consentGranted: Boolean = false
        private set

    @Volatile
    var plainJsonMode: Boolean = false

    @Volatile
    var selectedModel: String = GigaChatModels.DEFAULT

    @Volatile
    var safetyLocked: Boolean = false

    fun grantConsent() {
        consentGranted = true
    }

    fun revokeConsent() {
        consentGranted = false
    }

    fun lockSafety() {
        safetyLocked = true
    }

    fun resetSafety() {
        safetyLocked = false
    }
}

interface SecretStore {
    fun readKey(): String?
    fun writeKey(key: String, persistEncrypted: Boolean)
    fun forget()
    fun hasKey(): Boolean = !readKey().isNullOrBlank()
}

class MemorySecretStore : SecretStore {
    private var key: String? = null

    override fun readKey(): String? = key

    override fun writeKey(key: String, persistEncrypted: Boolean) {
        this.key = key
    }

    override fun forget() {
        key = null
    }
}
