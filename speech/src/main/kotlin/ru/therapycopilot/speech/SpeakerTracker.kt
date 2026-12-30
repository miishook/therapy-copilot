package ru.therapycopilot.speech

data class SpeakerDecision(
    val speakerId: String,
    val similarity: Float,
    val created: Boolean,
)

/**
 * Groups voice embeddings inside one meeting.
 * A pause does not create a new speaker. A third dissimilar voice stays unknown.
 */
class SpeakerTracker(
    private val matchMin: Float = 0.78f,
    private val newMax: Float = 0.62f,
    private val maxSpeakers: Int = 2,
    private val maxExemplars: Int = 4,
) {
    private data class Profile(val id: String, val exemplars: MutableList<FloatArray>)

    private val profiles = ArrayList<Profile>()
    var changes: Int = 0
        private set
    private var lastSpeaker: String = UNKNOWN

    fun reset() {
        profiles.clear()
        changes = 0
        lastSpeaker = UNKNOWN
    }

    fun speakerCount(): Int = profiles.size

    fun observe(embedding: FloatArray, updateProfile: Boolean): SpeakerDecision {
        if (embedding.isEmpty()) return SpeakerDecision(UNKNOWN, 0f, false)
        val best = bestMatch(embedding)
        val decision = when {
            best != null && best.second >= matchMin -> {
                if (updateProfile) addExemplar(best.first, embedding)
                SpeakerDecision(best.first.id, best.second, false)
            }
            (best == null || best.second <= newMax) && profiles.size < maxSpeakers -> {
                val id = "SPEAKER_${profiles.size + 1}"
                profiles += Profile(id, mutableListOf(embedding.copyOf()))
                SpeakerDecision(id, best?.second ?: 1f, true)
            }
            else -> SpeakerDecision(UNKNOWN, best?.second ?: 0f, false)
        }
        if (decision.speakerId != UNKNOWN && lastSpeaker != UNKNOWN && decision.speakerId != lastSpeaker) changes += 1
        if (decision.speakerId != UNKNOWN) lastSpeaker = decision.speakerId
        return decision
    }

    private fun bestMatch(embedding: FloatArray): Pair<Profile, Float>? {
        var best: Pair<Profile, Float>? = null
        for (profile in profiles) {
            val score = profile.exemplars.maxOf { RoleClassifier.cosine(embedding, it) }
            if (best == null || score > best.second) best = profile to score
        }
        return best
    }

    private fun addExemplar(profile: Profile, embedding: FloatArray) {
        val close = profile.exemplars.any { RoleClassifier.cosine(embedding, it) >= 0.92f }
        if (close) return
        if (profile.exemplars.size >= maxExemplars) profile.exemplars.removeAt(0)
        profile.exemplars += embedding.copyOf()
    }

    companion object {
        const val UNKNOWN = "UNKNOWN"
    }
}

object SpeakerText {
    data class Word(val text: String, val startMs: Long, val endMs: Long)

    /** Splits only on server word times. Returns null when words are missing. */
    fun split(words: List<Word>, changeMs: Long): Pair<String, String>? {
        if (words.isEmpty() || changeMs <= 0L) return null
        val left = words.filter { (it.startMs + it.endMs) / 2 < changeMs }.joinToString(" ") { it.text }.trim()
        val right = words.filter { (it.startMs + it.endMs) / 2 >= changeMs }.joinToString(" ") { it.text }.trim()
        if (left.isEmpty() || right.isEmpty()) return null
        return left to right
    }
}
