package ru.therapycopilot.speech

data class TranscriptLine(
    val chunk: String,
    val atSamples: Long,
    val role: String,
    val text: String,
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
        for (line in text.lineSequence()) {
            when {
                line.startsWith("done=") -> done += line.substringAfter("done=")
                line.startsWith("at=") -> at = line.substringAfter("at=").toLongOrNull() ?: 0L
                line.startsWith("chunk=") -> chunk = line.substringAfter("chunk=")
                line.startsWith("role=") -> role = line.substringAfter("role=")
                line.startsWith("samples=") -> samples += line.substringAfter("samples=").toLongOrNull() ?: 0L
                line.startsWith("text=") -> lines += TranscriptLine(chunk, at, role, line.substringAfter("text="))
            }
        }
        return TranscriptSnapshot(done, lines, samples)
    }

    fun add(text: String, chunk: String, atSamples: Long, samples: Int, role: String, spoken: String): String {
        val safe = spoken.replace('\n', ' ').replace('\r', ' ').trim()
        return text.trimEnd() + "\ndone=$chunk\nat=$atSamples\nchunk=$chunk\nsamples=$samples\nrole=$role\ntext=$safe\n"
    }

    fun nextChunk(sessionChunks: List<String>, done: List<String>): String? =
        sessionChunks.firstOrNull { it !in done }

    fun lagSeconds(recordedSamples: Long, transcribedSamples: Long): Int =
        (((recordedSamples - transcribedSamples).coerceAtLeast(0)) / 16_000L).toInt()

    fun roleTitle(role: HeardRole): String = when (role) {
        HeardRole.SPECIALIST -> "специалист"
        HeardRole.INTERLOCUTOR -> "клиент"
        HeardRole.UNCLEAR -> "неясно"
    }
}
