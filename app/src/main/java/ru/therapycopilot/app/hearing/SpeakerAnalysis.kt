package ru.therapycopilot.app.hearing

import ru.therapycopilot.speech.RoleClassifier
import ru.therapycopilot.speech.SpeakerText
import ru.therapycopilot.speech.SpeakerTracker
import ru.therapycopilot.speech.SpeakerTurnSplit
import ru.therapycopilot.speech.TranscriptLine
import ru.therapycopilot.speechkit.SpeechkitWord
import kotlin.math.sqrt

/** Meeting-scoped voice groups. Speech recognition does not wait for this. */
object MeetingSpeakers {
    val tracker = SpeakerTracker()
    val embeddingLock = Any()
    @Volatile var embedMs: Int = 0
    @Volatile var currentSpeaker: String = SpeakerTracker.UNKNOWN
    @Volatile var busy: Boolean = false
    @Volatile var refineStatus: String = "нет"
    @Volatile var lastDecision: String = ""
    @Volatile var embedCount: Int = 0

    fun reset() {
        synchronized(tracker) { tracker.reset() }
        currentSpeaker = SpeakerTracker.UNKNOWN
        embedMs = 0
        busy = false
        refineStatus = "нет"
        lastDecision = ""
        embedCount = 0
    }
}

data class SpeakerGuess(
    val speakerId: String,
    val mixed: Boolean,
    val changeMs: Long,
    val similarity: Float,
    val leftSpeaker: String = speakerId,
    val rightSpeaker: String = SpeakerTracker.UNKNOWN,
)

object SpeakerAnalysis {
    const val WINDOW = 32_000
    const val HOP = 12_000
    const val MIN_PROFILE = 24_000

    fun guess(
        samples: FloatArray,
        embed: (FloatArray) -> FloatArray?,
        specialist: FloatArray?,
        updateProfiles: Boolean,
    ): SpeakerGuess {
        val cut = speakerCut(samples, embed)
        if (cut != null) {
            val left = assign(samples.copyOfRange(0, cut), embed, updateProfiles)
            val right = assign(samples.copyOfRange(cut, samples.size), embed, updateProfiles)
            val mixed = left.first != SpeakerTracker.UNKNOWN && right.first != SpeakerTracker.UNKNOWN && left.first != right.first
            val specialistScore = specialistScore(samples, embed, specialist)
            val speaker = if (mixed) SpeakerTracker.UNKNOWN else left.first
            MeetingSpeakers.currentSpeaker = speaker
            MeetingSpeakers.lastDecision = "смена на ${cut / 16} мс, групп ${MeetingSpeakers.tracker.speakerCount()}"
            return SpeakerGuess(speaker, mixed, cut * 1000L / 16_000L, specialistScore, left.first, right.first)
        }
        val votes = windowVotes(samples, embed, updateProfiles = false)
        val mixed = votes.map { it.first }.filter { it != SpeakerTracker.UNKNOWN }.distinct().size > 1
        if (!mixed && updateProfiles) windowVotes(samples, embed, updateProfiles = true)
        val assigned = if (votes.isEmpty()) assign(samples, embed, updateProfiles && !mixed) else majorityVote(votes)
        val specialistScore = specialistScore(samples, embed, specialist)
        val speaker = if (mixed) SpeakerTracker.UNKNOWN else assigned.first
        MeetingSpeakers.currentSpeaker = speaker
        MeetingSpeakers.lastDecision = "сходство %.2f, групп %d".format(assigned.second, MeetingSpeakers.tracker.speakerCount())
        return SpeakerGuess(speaker, mixed, 0L, specialistScore)
    }

    private fun speakerCut(samples: FloatArray, embed: (FloatArray) -> FloatArray?): Int? {
        if (samples.size < SpeakerTurnSplit.MIN_PIECE_SAMPLES * 2) return null
        val starts = SpeakerTurnSplit.windowStarts(samples.size)
        val embeddings = starts.map { start ->
            val piece = samples.copyOfRange(start, start + SpeakerTurnSplit.WINDOW_SAMPLES)
            if (rms(piece) < 0.008f) null else embeddingOf(piece, embed).also { piece.fill(0f) }
        }
        val anchor = embeddings.firstOrNull { it != null } ?: return null
        val windows = starts.mapIndexedNotNull { index, start ->
            val embedding = embeddings[index] ?: return@mapIndexedNotNull null
            ru.therapycopilot.speech.SpeakerWindowScore(start, RoleClassifier.cosine(anchor, embedding))
        }
        return SpeakerTurnSplit.cutAfterAnchor(samples.size, windows)
    }

    private fun windowVotes(samples: FloatArray, embed: (FloatArray) -> FloatArray?, updateProfiles: Boolean): List<Pair<String, Float>> {
        if (samples.size < WINDOW) return emptyList()
        val votes = ArrayList<Pair<String, Float>>()
        var start = 0
        while (start + WINDOW <= samples.size) {
            votes += assign(samples.copyOfRange(start, start + WINDOW), embed, updateProfiles)
            start += HOP
        }
        return votes
    }

    private fun majorityVote(votes: List<Pair<String, Float>>): Pair<String, Float> {
        val known = votes.filter { it.first != SpeakerTracker.UNKNOWN }
        if (known.isEmpty()) return SpeakerTracker.UNKNOWN to 0f
        val winner = known.groupingBy { it.first }.eachCount().maxBy { it.value }.key
        val score = known.filter { it.first == winner }.map { it.second }.average().toFloat()
        return winner to score
    }

    private fun assign(samples: FloatArray, embed: (FloatArray) -> FloatArray?, updateProfiles: Boolean): Pair<String, Float> {
        if (samples.size < 16_000 || rms(samples) < 0.008f) return SpeakerTracker.UNKNOWN to 0f
        val embedding = embeddingOf(samples, embed) ?: return SpeakerTracker.UNKNOWN to 0f
        val stable = samples.size >= MIN_PROFILE
        val decision = synchronized(MeetingSpeakers.tracker) {
            MeetingSpeakers.tracker.observe(embedding, updateProfiles && stable)
        }
        embedding.fill(0f)
        return decision.speakerId to decision.similarity
    }

    private fun embeddingOf(samples: FloatArray, embed: (FloatArray) -> FloatArray?): FloatArray? {
        val started = System.nanoTime()
        val embedding = synchronized(MeetingSpeakers.embeddingLock) { embed(samples) }
        MeetingSpeakers.embedMs = ((System.nanoTime() - started) / 1_000_000L).toInt()
        if (embedding != null) MeetingSpeakers.embedCount += 1
        return embedding
    }

    private fun specialistScore(samples: FloatArray, embed: (FloatArray) -> FloatArray?, specialist: FloatArray?): Float {
        if (specialist == null || samples.size < 16_000) return 0f
        val embedding = embeddingOf(samples, embed) ?: return 0f
        val score = RoleClassifier.cosine(embedding, specialist)
        embedding.fill(0f)
        return score
    }

    fun splitLine(line: TranscriptLine, words: List<SpeechkitWord>, guess: SpeakerGuess, originMs: Long): List<TranscriptLine>? {
        if (!guess.mixed || words.isEmpty()) return null
        val parts = SpeakerText.split(words.map { SpeakerText.Word(it.text, it.startMs, it.endMs) }, originMs + guess.changeMs) ?: return null
        val joined = (parts.first + " " + parts.second).replace(" ", "")
        if (joined != line.text.replace(" ", "") && !line.text.replace(" ", "").contains(parts.first.replace(" ", ""))) return null
        val cut = line.atSamples + guess.changeMs * 16
        return listOf(
            line.copy(text = parts.first, endSamples = cut, speakerId = guess.leftSpeaker, mixed = false),
            line.copy(id = line.id + "-b", atSamples = cut, text = parts.second, speakerId = guess.rightSpeaker, mixed = false),
        )
    }

    fun voiceMark(similarity: Float, calibrated: Boolean): String =
        if (calibrated && similarity >= HearingRuntime.thresholds.specialistMin) "possible_therapist" else "unknown"

    private fun windows(samples: FloatArray): List<Pair<Int, Int>> {
        if (samples.size < 16_000) return emptyList()
        if (samples.size <= WINDOW) return listOf(0 to samples.size)
        val out = ArrayList<Pair<Int, Int>>()
        var start = 0
        while (start + WINDOW <= samples.size) {
            out += start to start + WINDOW
            start += HOP
        }
        val last = samples.size - WINDOW
        if (out.last().first != last) out += last to samples.size
        return out
    }

    private fun pieceLength(window: Pair<Int, Int>) = window.second - window.first

    private fun majority(labels: List<String>): String =
        labels.groupingBy { it }.eachCount().maxBy { it.value }.key

    private fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (value in samples) sum += value * value
        return sqrt(sum / samples.size).toFloat()
    }

    @Suppress("unused")
    private val turnSplit = SpeakerTurnSplit
}
