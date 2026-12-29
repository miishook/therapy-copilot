package ru.therapycopilot.app.hearing

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import ru.therapycopilot.app.FlavorCloud
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment

object TranscriptCorrector {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<LiveUtterance>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var inFlight: Job? = null
    private var cloud: FlavorCloud? = null
    private var store: CorrectionStore? = null
    @Volatile
    private var generation = 0

    fun attach(application: Application) {
        if (cloud != null) return
        cloud = FlavorCloud(application)
        store = CorrectionStore(application)
        worker = scope.launch {
            for (utterance in queue) {
                if (!enabled()) continue
                val token = generation
                val job = scope.launch { correctOne(utterance, token) }
                inFlight = job
                job.join()
                inFlight = null
            }
        }
    }

    fun enabled(): Boolean = store?.enabled() == true && cloud?.status()?.available == true

    fun setEnabled(enabled: Boolean) {
        store?.setEnabled(enabled)
        if (!enabled) cancelForHint()
    }

    fun onUtterance(utterance: LiveUtterance) {
        if (!enabled()) return
        queue.trySend(utterance)
    }

    fun cancelForHint() {
        generation += 1
        while (queue.tryReceive().isSuccess) {
            // drop queued corrections so the personal key can serve the hint
        }
        inFlight?.cancel()
    }

    suspend fun correctSegments(segments: List<HeardSegment>): List<HeardSegment> {
        val facade = cloud ?: return segments
        if (!enabled() || !facade.status().consentGranted || !facade.status().hasKey) return segments
        val previous = ArrayList<String>()
        return segments.map { segment ->
            val result = facade.correctUtterance(segment.rawText.ifBlank { segment.text }, segment.rawRole.wire(), previous)
            previous += segment.rawText.ifBlank { segment.text }
            if (!result.accepted) {
                segment.copy(correctionMs = result.latencyMs)
            } else {
                segment.copy(
                    text = result.text,
                    role = roleOf(result.role, segment.rawRole),
                    correctionMs = result.latencyMs,
                )
            }
        }
    }

    private suspend fun correctOne(utterance: LiveUtterance, token: Int) {
        val facade = cloud ?: return
        if (token != generation || !enabled()) return
        if (!facade.status().consentGranted || !facade.status().hasKey) return
        val previous = HearingRuntime.snapshot().utterances
            .filter { it.id < utterance.id }
            .takeLast(2)
            .map { it.rawText }
        val result = try {
            facade.correctUtterance(utterance.rawText, utterance.rawRole.wire(), previous)
        } catch (_: Exception) {
            return
        }
        if (token != generation || !result.accepted) return
        HearingRuntime.update { live ->
            live.copy(
                utterances = live.utterances.map { line ->
                    if (line.id == utterance.id && line.rawText == utterance.rawText) {
                        line.copy(
                            text = result.text,
                            role = roleOf(result.role, line.rawRole),
                            correctionMs = result.latencyMs,
                        )
                    } else {
                        line
                    }
                },
                segments = live.segments.map { segment ->
                    if (segment.utteranceId == utterance.id && segment.rawText == utterance.rawText) {
                        segment.copy(
                            text = result.text,
                            role = roleOf(result.role, segment.rawRole),
                            correctionMs = result.latencyMs,
                        )
                    } else {
                        segment
                    }
                },
            )
        }
        ru.therapycopilot.app.meeting.MeetingTally.replace(utterance.id, roleOf(result.role, utterance.rawRole), result.text)
    }

    private fun roleOf(wire: String, fallback: HeardRole): HeardRole = when (wire) {
        "specialist" -> HeardRole.SPECIALIST
        "interlocutor" -> HeardRole.INTERLOCUTOR
        "unclear" -> HeardRole.UNCLEAR
        else -> fallback
    }

    private fun HeardRole.wire(): String = when (this) {
        HeardRole.SPECIALIST -> "specialist"
        HeardRole.INTERLOCUTOR -> "interlocutor"
        HeardRole.UNCLEAR -> "unclear"
    }
}
