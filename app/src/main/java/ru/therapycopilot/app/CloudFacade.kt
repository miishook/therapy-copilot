package ru.therapycopilot.app

import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext

data class CloudStatus(
    val available: Boolean,
    val hasKey: Boolean,
    val consentGranted: Boolean,
    val model: String,
    val plainJsonMode: Boolean,
    val bannerVisible: Boolean,
)

interface CloudFacade {
    fun status(): CloudStatus
    fun saveKey(key: String, persistEncrypted: Boolean)
    fun forgetKey()
    fun grantConsent()
    fun revokeConsent()
    fun selectModel(model: String)
    fun setPlainJsonMode(enabled: Boolean)
    fun resetSafetyLock()
    suspend fun checkConnection(): String
    fun engineOrNull(): HintEngine?
    fun describeRequest(context: DialogueContext): String
    val models: List<String>

    /** Runs a hint that may give up its turn to speech recognition; null when it did. */
    suspend fun <T> backgroundHint(block: suspend () -> T): T?
}
