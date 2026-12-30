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
    val speakerGroups: Int = 0,
    val currentSpeaker: String = "",
    val voiceBusy: Boolean = false,
    val calibrated: Boolean = false,
    val embedMs: Int = 0,
    val speakerChanges: Int = 0,
    val refineStatus: String = "",
    val unknownLines: Int = 0,
    val voiceDecision: String = "",
    val partialCount: Int = 0,
    val finalCount: Int = 0,
    val refinementCount: Int = 0,
    val timedWords: Int = 0,
    val embedCount: Int = 0,
    val shownLines: Int = 0,
    val longestLineMs: Int = 0,
    val experiment: ExperimentState = ExperimentState(),
)

object TranscriptRuntime {
    private val _state = MutableStateFlow(TranscriptLiveState())
    val state: StateFlow<TranscriptLiveState> = _state

    fun update(block: (TranscriptLiveState) -> TranscriptLiveState) = _state.update(block)
}
