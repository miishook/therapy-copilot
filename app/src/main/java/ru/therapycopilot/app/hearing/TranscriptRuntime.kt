package ru.therapycopilot.app.hearing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ru.therapycopilot.speech.TranscriptLine

data class TranscriptLiveState(
    val running: Boolean = false,
    val status: String = "",
    val lagSeconds: Int = 0,
    val lines: List<TranscriptLine> = emptyList(),
    val engine: String = "",
    val connection: String = "",
    val processedSeconds: Int = 0,
    val unsentSeconds: Int = 0,
    val reconnects: Int = 0,
    val errors: Int = 0,
    val sendLagMs: Int = 0,
    val firstPartialMs: Int = 0,
    val finalLagMs: Int = 0,
    val queueWaitMs: Int = 0,
    val streamNumber: Int = 0,
    val plannedRotations: Int = 0,
    val gaps: Int = 0,
    val receivedSeconds: Int = 0,
    val report: String = "",
    val voiceSimilarity: String = "",
)

object TranscriptRuntime {
    private val _state = MutableStateFlow(TranscriptLiveState())
    val state: StateFlow<TranscriptLiveState> = _state

    fun update(block: (TranscriptLiveState) -> TranscriptLiveState) = _state.update(block)
}
