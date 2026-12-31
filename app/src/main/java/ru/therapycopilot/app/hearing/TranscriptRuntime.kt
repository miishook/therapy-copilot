package ru.therapycopilot.app.hearing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ru.therapycopilot.speech.TranscriptLine

data class TranscriptLiveState(
    val running: Boolean = false,
    val status: String = "",
    val lagSeconds: Int = -1,
    val lines: List<TranscriptLine> = emptyList(),
    val engine: String = "",
    val connection: String = "",
    val processedSeconds: Int = 0,
    val unsentSeconds: Int = 0,
    val reconnects: Int = 0,
    val errors: Int = 0,
    val sendLagMs: Int = -1,
    val firstPartialMs: Int = -1,
    val finalLagMs: Int = -1,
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
    val savedLines: Int = 0,
    val savedChars: Int = 0,
    val restoredLines: Int = 0,
    val loadedChars: Int = 0,
    val displayLagMs: Int = -1,
    val audioSeconds: Int = 0,
    val lastLineMs: Int = -1,
    val refinementApplied: Int = 0,
    val refinementMissed: Int = 0,
    val normalizedSaved: Int = 0,
    val normalizedRestored: Int = 0,
    val liveSession: Boolean = false,
    val decodedEvents: Int = 0,
    val processedLines: Int = 0,
    val eventTrace: String = "",
    val modelLoadMs: Int = 0,
    val partialMs: Int = 0,
    val finalMs: Int = 0,
    val words: Int = 0,
    val memoryMb: Int = 0,
    val thermal: String = "",
    val skippedSamples: Int = 0,
)

object TranscriptRuntime {
    private val _state = MutableStateFlow(TranscriptLiveState())
    val state: StateFlow<TranscriptLiveState> = _state

    fun update(block: (TranscriptLiveState) -> TranscriptLiveState) = _state.update(block)
}
