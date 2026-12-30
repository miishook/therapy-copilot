package ru.therapycopilot.speech

data class TranscriptLine(
    val chunk: String,
    val atSamples: Long,
    val role: String,
    val text: String,
    val note: String = "",
    val partial: Boolean = false,
)

data class TranscriptSnapshot(
    val done: List<String>,
    val lines: List<TranscriptLine>,
    val samples: Long,
)

/** Encrypted later by the app. Text stays out of logs. */
object TranscriptJournal {
    fun empty(): String = "v1\n"

    fun parse(text: String): TranscriptSnapshot {
        val done = ArrayList<String>()
        val lines = ArrayList<TranscriptLine>()
        var samples = 0L
        var chunk = ""
        var at = 0L
        var role = "неясно"
        var note = ""
        for (line in text.lineSequence()) {
            when {
                line.startsWith("done=") -> done += line.substringAfter("done=")
                line.startsWith("at=") -> at = line.substringAfter("at=").toLongOrNull() ?: 0L
                line.startsWith("chunk=") -> chunk = line.substringAfter("chunk=")
                line.startsWith("role=") -> role = shownRole(line.substringAfter("role="))
                line.startsWith("note=") -> note = line.substringAfter("note=")
                line.startsWith("samples=") -> samples += line.substringAfter("samples=").toLongOrNull() ?: 0L
                line.startsWith("text=") -> {
                    lines += TranscriptLine(chunk, at, role, line.substringAfter("text="), note)
                    note = ""
                }
            }
        }
        return TranscriptSnapshot(done, lines, samples)
    }

    fun add(text: String, chunk: String, atSamples: Long, samples: Int, role: String, spoken: String, note: String = ""): String {
        val safe = spoken.replace('\n', ' ').replace('\r', ' ').trim()
        val mark = note.replace('\n', ' ').trim()
        return text.trimEnd() + "\ndone=$chunk\nat=$atSamples\nchunk=$chunk\nsamples=$samples\nrole=$role\nnote=$mark\ntext=$safe\n"
    }

    fun nextChunk(sessionChunks: List<String>, done: List<String>): String? =
        sessionChunks.firstOrNull { it !in done }

    fun lagSeconds(recordedSamples: Long, transcribedSamples: Long): Int =
        (((recordedSamples - transcribedSamples).coerceAtLeast(0)) / 16_000L).toInt()

    fun roleTitle(role: HeardRole): String = when (role) {
        HeardRole.SPECIALIST -> "специалист"
        HeardRole.INTERLOCUTOR -> "собеседник"
        HeardRole.UNCLEAR -> "неясно"
    }

    /** Session screen keeps an unknown role unknown. */
    fun shownRole(role: String): String = when (role) {
        "специалист" -> "специалист"
        "собеседник", "клиент" -> "собеседник"
        else -> "неясно"
    }
}
