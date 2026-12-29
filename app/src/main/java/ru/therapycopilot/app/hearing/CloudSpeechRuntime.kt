package ru.therapycopilot.app.hearing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ru.therapycopilot.app.FlavorSpeech
import ru.therapycopilot.speech.CloudText

interface CloudSpeech {
    val available: Boolean
    val recognitionModels: List<String>
    fun hasKey(): Boolean

    /** Blocks the calling thread. Throws with a message that is safe to show. */
    fun transcribe(wav: ByteArray, abandoned: () -> Boolean): CloudText
    fun safetyLocked(): Boolean
    fun warning(): String
}

data class CloudUsage(
    val model: String = "",
    val speechTokens: Int = 0,
    val hintTokens: Int = 0,
    val hasKey: Boolean = false,
)

/** Process-wide Lab recognition settings. Offline gets an unavailable implementation. */
object CloudSpeechRuntime {
    const val BANNER = "Звук и текст отправляются провайдеру. Только ролевые тренировки"

    private val _state = MutableStateFlow(CloudUsage())
    val state: StateFlow<CloudUsage> = _state

    @Volatile
    private var instance: CloudSpeech? = null

    fun get(context: Context): CloudSpeech = instance ?: synchronized(this) {
        instance ?: FlavorSpeech(context.applicationContext).also { created ->
            instance = created
            _state.update { it.copy(model = created.recognitionModels.firstOrNull().orEmpty(), hasKey = created.hasKey()) }
        }
    }

    fun selectModel(model: String) {
        if (instance?.recognitionModels?.contains(model) == true) _state.update { it.copy(model = model) }
    }

    fun keyChanged() {
        val cloud = instance ?: return
        _state.update { it.copy(hasKey = cloud.hasKey()) }
    }

    fun addSpeechTokens(tokens: Int) = _state.update { it.copy(speechTokens = it.speechTokens + tokens) }

    fun addHintTokens(tokens: Int) = _state.update { it.copy(hintTokens = it.hintTokens + tokens) }
}
