package ru.therapycopilot.speech

data class TranscriptBlock(
    val speakerKey: String,
    val atSamples: Long,
    val lineIds: List<String>,
    val text: String,
    val partial: Boolean,
)

/** Visual grouping only. Stored lines, ids and times stay unchanged. */
object TranscriptView {
    const val PAUSE_SAMPLES = 40_000L

    fun blocks(lines: List<TranscriptLine>): List<TranscriptBlock> {
        val blocks = ArrayList<TranscriptBlock>()
        for (line in lines) {
            if (line.text.isBlank() && line.note.isBlank()) continue
            val key = speakerKey(line)
            val previous = blocks.lastOrNull()
            val canJoin = previous != null &&
                !line.partial &&
                !previous.partial &&
                key != "UNKNOWN" &&
                key == previous.speakerKey &&
                line.atSamples - previousEnd(lines, previous) <= PAUSE_SAMPLES
            if (canJoin && previous != null) {
                blocks[blocks.lastIndex] = previous.copy(
                    lineIds = previous.lineIds + line.id,
                    text = (previous.text + " " + line.text).trim(),
                )
            } else {
                blocks += TranscriptBlock(key, line.atSamples, listOf(line.id), line.text.ifBlank { line.note }, line.partial)
            }
        }
        return blocks
    }

    fun speakerKey(line: TranscriptLine): String = when {
        line.partial -> "PARTIAL"
        line.role == "специалист" -> "ROLE_THERAPIST"
        line.role == "клиент" || line.role == "собеседник" -> "ROLE_CLIENT"
        line.speakerId == "SPEAKER_1" || line.speakerId == "SPEAKER_2" -> line.speakerId
        else -> "UNKNOWN"
    }

    private fun previousEnd(lines: List<TranscriptLine>, block: TranscriptBlock): Long {
        val lastId = block.lineIds.last()
        return lines.firstOrNull { it.id == lastId }?.endSamples ?: block.atSamples
    }
}
