package ru.therapycopilot.speech

/**
 * Session text shown while speech is still being recognized.
 * A partial line is replaced in place. A final is stored by stream and final index.
 * The same words spoken again are kept.
 */
class LiveTranscript {
    private data class Stored(
        val sessionId: String,
        val finalIndex: Long,
        var line: TranscriptLine,
    )

    private val finals = ArrayList<Stored>()
    private var partial: TranscriptLine? = null
    private var lastFinalEnd = -1L

    fun finals(): List<TranscriptLine> = finals.map { it.line }

    fun visible(): List<TranscriptLine> = finals() + listOfNotNull(partial)

    fun lastFinalEndSample(): Long = lastFinalEnd

    fun showPartial(atSamples: Long, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        partial = TranscriptLine("live", atSamples, "", clean, partial = true)
    }

    fun showFinal(
        sessionId: String,
        finalIndex: Long,
        atSamples: Long,
        endSamples: Long,
        role: String,
        text: String,
        note: String = "",
    ): Boolean {
        val clean = text.trim()
        partial = null
        if (clean.isEmpty()) {
            if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
            return false
        }
        val existing = finals.indexOfLast { it.sessionId == sessionId && it.finalIndex == finalIndex }
        if (existing >= 0) {
            val previous = finals[existing].line
            val sameUtterance = atSamples <= previous.endSamples + 8_000
            if (sameUtterance) {
                val refined = previous.textVersion > 1 && previous.text != previous.rawText
                finals[existing].line = previous.copy(
                    text = if (refined) previous.text else clean,
                    rawText = previous.rawText.ifBlank { clean },
                    note = note,
                    endSamples = maxOf(previous.endSamples, endSamples),
                )
                if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
                return true
            }
        }
        val id = if (existing >= 0) "$sessionId-$finalIndex-$atSamples" else "$sessionId-$finalIndex"
        finals += Stored(
            sessionId,
            finalIndex,
            TranscriptLine(
                "live",
                atSamples,
                TranscriptJournal.shownRole(role),
                clean,
                note,
                id = id,
                endSamples = endSamples,
                voiceRole = TranscriptJournal.shownRole(role),
                roleSource = "",
                speakerId = SpeakerTracker.UNKNOWN,
                rawText = clean,
            ),
        )
        finals.sortBy { it.line.atSamples }
        if (endSamples > lastFinalEnd) lastFinalEnd = endSamples
        return true
    }

    fun refine(sessionId: String, finalIndex: Long, text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val existing = finals.lastOrNull { it.sessionId == sessionId && it.finalIndex == finalIndex }
            ?: finals.lastOrNull { it.line.id == "$sessionId-$finalIndex" || it.line.id.startsWith("$sessionId-$finalIndex-") }
            ?: return false
        existing.line = existing.line.copy(
            rawText = existing.line.rawText.ifBlank { existing.line.text },
            text = clean,
            textVersion = existing.line.textVersion + 1,
        )
        return true
    }

    fun assignSpeaker(id: String, speakerId: String, mixed: Boolean, voiceRole: String) {
        val existing = finals.firstOrNull { it.line.id == id } ?: return
        if (existing.line.speakerManual) return
        existing.line = existing.line.copy(speakerId = speakerId, mixed = mixed, voiceRole = voiceRole)
    }

    fun replaceFinal(id: String, parts: List<TranscriptLine>) {
        val index = finals.indexOfFirst { it.line.id == id }
        if (index < 0 || finals[index].line.speakerManual || parts.isEmpty()) return
        val stored = finals[index]
        finals.removeAt(index)
        parts.forEachIndexed { offset, line ->
            finals.add(index + offset, stored.copy(line = line))
        }
    }

    fun updateRole(sessionId: String, finalIndex: Long, role: String) {
        val existing = finals.firstOrNull { it.sessionId == sessionId && it.finalIndex == finalIndex } ?: return
        existing.line = existing.line.copy(role = TranscriptJournal.shownRole(role))
    }

    fun showGap(atSamples: Long, reason: String) {
        partial = null
        finals += Stored("gap", atSamples, TranscriptLine("gap", atSamples, "неясно", "", reason))
    }

    fun restore(lines: List<TranscriptLine>, processedEnd: Long) {
        finals.clear()
        lines.filter { !it.partial }.forEachIndexed { index, line ->
            val id = line.id.ifBlank { "restored-$index" }
            finals += Stored("restored", index.toLong(), line.copy(id = id))
        }
        partial = null
        lastFinalEnd = processedEnd
    }
}
