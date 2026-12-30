package ru.therapycopilot.speech

/**
 * Session text shown while speech is still being recognized.
 * A partial line is replaced in place. A final line stays once.
 */
class LiveTranscript {
    private val finals = ArrayList<TranscriptLine>()
    private var partial: TranscriptLine? = null
    private var lastFinalEnd = -1L

    fun finals(): List<TranscriptLine> = finals.toList()

    fun visible(): List<TranscriptLine> = finals + listOfNotNull(partial)

    fun lastFinalEndSample(): Long = lastFinalEnd

    fun showPartial(atSamples: Long, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (atSamples < lastFinalEnd) return
        partial = TranscriptLine("live", atSamples, "", clean, partial = true)
    }

    /** Returns true when this final line was added. */
    fun showFinal(atSamples: Long, endSamples: Long, role: String, text: String, note: String = ""): Boolean {
        val clean = text.trim()
        partial = null
        if (clean.isEmpty()) {
            if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
            return false
        }
        val lastSpeech = finals.lastOrNull { it.text.isNotBlank() }
        val duplicate = finals.any { line -> line.text == clean && line.atSamples == atSamples } ||
            (lastSpeech?.text == clean && atSamples <= lastFinalEnd)
        if (duplicate) {
            if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
            return false
        }
        finals += TranscriptLine("live", atSamples, TranscriptJournal.shownRole(role), clean, note)
        if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
        return true
    }

    fun showGap(atSamples: Long, reason: String) {
        partial = null
        finals += TranscriptLine("gap", atSamples, "неясно", "", reason)
    }

    fun restore(lines: List<TranscriptLine>, processedEnd: Long) {
        finals.clear()
        finals += lines.filter { !it.partial }
        partial = null
        lastFinalEnd = processedEnd
    }
}
