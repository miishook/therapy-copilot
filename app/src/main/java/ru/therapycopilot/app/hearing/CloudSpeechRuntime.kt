package ru.therapycopilot.app.hearing

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import ru.therapycopilot.speech.CloudSpeechCancelled
import ru.therapycopilot.app.FlavorSpeech
import ru.therapycopilot.speech.RecognitionMode

interface CloudSpeech {
    val available: Boolean
    val gigaModels: List<String>
    fun hasKey(mode: RecognitionMode): Boolean
    fun saveDeepSeekKey(key: String, persistEncrypted: Boolean)
    fun forgetDeepSeekKey()
    fun safetyLocked(): Boolean
    fun warning(): String
    suspend fun transcribe(mode: RecognitionMode, wav: ByteArray, cancelled: () -> Boolean): String
}

data class CloudSpeechState(
    val mode: RecognitionMode = RecognitionMode.PHONE,
    val gigaModel: String = "",
    val note: String = "",
    val lagging: Boolean = false,
    val keysVersion: Int = 0,
)

/** Process-wide choice of recognizer. Always starts on the phone. */
object CloudSpeechRuntime {
    const val BANNER = "Звук и текст отправляются провайдеру. Только ролевые тренировки"

    private val _state = MutableStateFlow(CloudSpeechState())
    val state: StateFlow<CloudSpeechState> = _state

    @Volatile
    private var instance: CloudSpeech? = null

    fun get(context: Context): CloudSpeech = instance ?: synchronized(this) {
        instance ?: FlavorSpeech(context.applicationContext).also { created ->
            instance = created
            _state.update { it.copy(gigaModel = created.gigaModels.firstOrNull().orEmpty()) }
        }
    }

    fun select(mode: RecognitionMode) = _state.update { it.copy(mode = mode, note = "", lagging = false) }

    fun selectModel(model: String) = _state.update { it.copy(gigaModel = model, note = "") }

    fun report(note: String) = _state.update { if (it.mode == RecognitionMode.PHONE) it else it.copy(note = note) }

    fun setLagging(lagging: Boolean) = _state.update { it.copy(lagging = lagging && it.mode != RecognitionMode.PHONE) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Blocks the calling worker. On cancel it returns at once; the request cleans up on its own. */
    fun transcribeBlocking(cloud: CloudSpeech, mode: RecognitionMode, wav: ByteArray, cancelled: () -> Boolean): String {
        if (cancelled()) throw CloudSpeechCancelled()
        val copy = wav.copyOf()
        val call = scope.async {
            try {
                cloud.transcribe(mode, copy, cancelled)
            } finally {
                copy.fill(0)
            }
        }
        return runBlocking {
            while (!call.isCompleted) {
                if (cancelled()) throw CloudSpeechCancelled()
                withTimeoutOrNull(100) { call.join() }
            }
            call.await()
        }
    }

    fun keysChanged() {
        val cloud = instance ?: return
        _state.update {
            val mode = if (it.mode != RecognitionMode.PHONE && !cloud.hasKey(it.mode)) RecognitionMode.PHONE else it.mode
            it.copy(mode = mode, keysVersion = it.keysVersion + 1, note = if (mode == it.mode) it.note else "")
        }
    }
}
