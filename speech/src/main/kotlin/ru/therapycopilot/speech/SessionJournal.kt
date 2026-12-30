package ru.therapycopilot.speech

data class SessionGap(val reason: String, val atSamples: Long)

data class SessionSnapshot(
    val open: Boolean,
    val chunks: List<String>,
    val samples: Long,
    val gaps: List<SessionGap>,
    val batteryStart: Int?,
    val batteryEnd: Int?,
) {
    val seconds: Double get() = samples / 16_000.0
}

/** Plain journal text. The app stores only the encrypted form. */
object SessionJournal {
    const val MAX_SAMPLES = 90L * 60L * 16_000L
    const val PORTION_SAMPLES = 10 * 16_000

    fun empty(batteryStart: Int?): String = buildString {
        appendLine("v1")
        appendLine("open=1")
        if (batteryStart != null) appendLine("batteryStart=$batteryStart")
    }

    fun parse(text: String): SessionSnapshot {
        var open = false
        val chunks = ArrayList<String>()
        var samples = 0L
        val gaps = ArrayList<SessionGap>()
        var batteryStart: Int? = null
        var batteryEnd: Int? = null
        for (line in text.lineSequence()) {
            when {
                line == "open=1" -> open = true
                line == "open=0" -> open = false
                line.startsWith("batteryStart=") -> batteryStart = line.substringAfter("=").toIntOrNull()
                line.startsWith("batteryEnd=") -> batteryEnd = line.substringAfter("=").toIntOrNull()
                line.startsWith("chunk=") -> {
                    val name = line.substringAfter("chunk=").substringBefore(" ")
                    val count = line.substringAfter("samples=", "0").toLongOrNull() ?: 0L
                    chunks += name
                    samples += count
                }
                line.startsWith("gap=") -> {
                    val reason = line.substringAfter("gap=").substringBefore(" at=")
                    val at = line.substringAfter("at=", "0").toLongOrNull() ?: 0L
                    gaps += SessionGap(reason, at)
                }
            }
        }
        return SessionSnapshot(open, chunks, samples, gaps, batteryStart, batteryEnd)
    }

    fun addChunk(text: String, name: String, samples: Int): String =
        text.trimEnd() + "\nchunk=$name samples=$samples\n"

    fun addGap(text: String, reason: String, atSamples: Long): String =
        text.trimEnd() + "\ngap=$reason at=$atSamples\n"

    fun close(text: String, batteryEnd: Int?): String {
        val closed = text.replace("open=1", "open=0").trimEnd() + "\n"
        return if (batteryEnd == null) closed else closed + "batteryEnd=$batteryEnd\n"
    }

    fun room(samples: Long): Int = (MAX_SAMPLES - samples).coerceAtLeast(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun samplesBefore(text: String, chunk: String): Long {
        var samples = 0L
        for (line in text.lineSequence()) {
            if (!line.startsWith("chunk=")) continue
            val name = line.substringAfter("chunk=").substringBefore(" ")
            if (name == chunk) return samples
            samples += line.substringAfter("samples=", "0").toLongOrNull() ?: 0L
        }
        return samples
    }

    fun chunkSamples(text: String, chunk: String): Int {
        for (line in text.lineSequence()) {
            if (!line.startsWith("chunk=")) continue
            val name = line.substringAfter("chunk=").substringBefore(" ")
            if (name == chunk) return line.substringAfter("samples=", "0").toIntOrNull() ?: 0
        }
        return 0
    }
}
