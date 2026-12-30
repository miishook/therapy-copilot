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
)

object TranscriptRuntime {
    private val _state = MutableStateFlow(TranscriptLiveState())
    val state: StateFlow<TranscriptLiveState> = _state

    fun update(block: (TranscriptLiveState) -> TranscriptLiveState) = _state.update(block)
}
