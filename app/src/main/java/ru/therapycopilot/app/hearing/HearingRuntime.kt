package ru.therapycopilot.app.hearing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment
import ru.therapycopilot.speech.RoleThresholds

enum class CaptureMode { IDLE, ENROLL, CALIBRATE, LISTEN }

enum class MicSource(val titleRu: String) {
    VOICE_RECOGNITION("VOICE_RECOGNITION"),
    MIC("MIC"),
}

data class LiveUtterance(
    val id: Int,
    val role: HeardRole,
    val text: String,
    val durationSeconds: Float,
    val latencyMs: Long,
    val similarity: Float?,
    val onPhone: Boolean = false,
    val reason: String = "",
    val tokens: Int? = null,
)

data class HearingLiveState(
    val recording: Boolean = false,
    val mode: CaptureMode = CaptureMode.IDLE,
    val source: MicSource = MicSource.VOICE_RECOGNITION,
    val status: String = "Запись не идёт.",
    val utterances: List<LiveUtterance> = emptyList(),
    val segments: List<HeardSegment> = emptyList(),
    val enrollmentProgress: Float = 0f,
    val enrollmentEmbedding: FloatArray? = null,
    val error: String? = null,
    val speaking: Boolean = false,
    val pendingSpeech: Int = 0,
    val speechTokens: Int = 0,
)

object HearingRuntime {
    private val _state = MutableStateFlow(HearingLiveState())
    val state: StateFlow<HearingLiveState> = _state

    @Volatile
    var thresholds: RoleThresholds = RoleThresholds()

    @Volatile
    var voicePrint: FloatArray? = null

    @Volatile
    var playbackActive: Boolean = false

    @Volatile
    var bluetoothMicCapture: Boolean = false

    @Volatile
    var speechSafetyLocked: Boolean = false

    fun snapshot(): HearingLiveState = _state.value

    fun update(block: (HearingLiveState) -> HearingLiveState) {
        _state.update(block)
    }

    fun resetLive(mode: CaptureMode, source: MicSource) {
        _state.value = HearingLiveState(
            recording = true,
            mode = mode,
            source = source,
            status = "Идёт запись. Можно погасить экран.",
        )
    }

    fun resumeLive(mode: CaptureMode, source: MicSource) {
        _state.update {
            it.copy(
                recording = true,
                mode = mode,
                source = source,
                speaking = false,
                error = null,
                status = "Идёт запись. Можно погасить экран.",
            )
        }
        _state.update { it.copy(speechTokens = 0) }
    }

    fun clearMeeting() {
        _state.update {
            it.copy(
                recording = false,
                speaking = false,
                utterances = emptyList(),
                segments = emptyList(),
                status = "Запись не идёт.",
                error = null,
            )
        }
    }
}
