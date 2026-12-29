package ru.therapycopilot.app

import android.content.Context
import ru.therapycopilot.hint.engine.HintEngine
import ru.therapycopilot.hint.model.DialogueContext

class FlavorCloud(@Suppress("UNUSED_PARAMETER") context: Context) : CloudFacade {
    override val models: List<String> = emptyList()

    override fun status(): CloudStatus = CloudStatus(
        available = false,
        hasKey = false,
        consentGranted = false,
        model = "",
        plainJsonMode = false,
        bannerVisible = false,
    )

    override fun saveKey(key: String, persistEncrypted: Boolean) = Unit
    override fun forgetKey() = Unit
    override fun grantConsent() = Unit
    override fun revokeConsent() = Unit
    override fun selectModel(model: String) = Unit
    override fun setPlainJsonMode(enabled: Boolean) = Unit
    override fun resetSafetyLock() = Unit
    override suspend fun checkConnection(): String = "В этой сборке сети нет."
    override fun engineOrNull(): HintEngine? = null
    override fun describeRequest(context: DialogueContext): String = "Облако в сборке offline недоступно."
    override suspend fun correctUtterance(raw: String, role: String, previous: List<String>): CorrectionResult =
        CorrectionResult(raw, role, accepted = false, latencyMs = 0)
}
