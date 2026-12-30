package ru.therapycopilot.speech

data class TranscriptLine(
    val chunk: String,
    val atSamples: Long,
    val role: String,
    val text: String,
    val note: String = "",
    val partial: Boolean = false,
    val id: String = "",
    val endSamples: Long = 0,
    val speakerId: String = "",
    val voiceRole: String = "",
    val roleSource: String = "",
    val manual: Boolean = false,
    val textVersion: Int = 1,
    val speakerManual: Boolean = false,
    val mixed: Boolean = false,
    val rawText: String = "",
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
        var id = ""
        var end = 0L
        var speaker = ""
        var voice = ""
        var source = ""
        var manual = false
        var version = 1
        var speakerManual = false
        var mixed = false
        var raw = ""
        for (line in text.lineSequence()) {
            when {
                line.startsWith("done=") -> done += line.substringAfter("done=")
                line.startsWith("at=") -> at = line.substringAfter("at=").toLongOrNull() ?: 0L
                line.startsWith("chunk=") -> chunk = line.substringAfter("chunk=")
                line.startsWith("role=") -> role = shownRole(line.substringAfter("role="))
                line.startsWith("note=") -> note = line.substringAfter("note=")
                line.startsWith("id=") -> id = line.substringAfter("id=")
                line.startsWith("end=") -> end = line.substringAfter("end=").toLongOrNull() ?: 0L
                line.startsWith("speaker=") -> speaker = line.substringAfter("speaker=")
                line.startsWith("voice=") -> voice = line.substringAfter("voice=")
                line.startsWith("source=") -> source = line.substringAfter("source=")
                line.startsWith("manual=") -> manual = line.substringAfter("manual=") == "1"
                line.startsWith("version=") -> version = line.substringAfter("version=").toIntOrNull() ?: 1
                line.startsWith("speakermanual=") -> speakerManual = line.substringAfter("speakermanual=") == "1"
                line.startsWith("mixed=") -> mixed = line.substringAfter("mixed=") == "1"
                line.startsWith("raw=") -> raw = line.substringAfter("raw=")
                line.startsWith("samples=") -> samples += line.substringAfter("samples=").toLongOrNull() ?: 0L
                line.startsWith("text=") -> {
                    val stable = id.ifBlank { "line-${lines.size + 1}" }
                    lines += TranscriptLine(chunk, at, role, line.substringAfter("text="), note, id = stable, endSamples = end, speakerId = speaker, voiceRole = voice, roleSource = source, manual = manual, textVersion = version, speakerManual = speakerManual, mixed = mixed, rawText = raw)
                    note = ""
                    id = ""
                    end = 0L
                    speaker = ""
                    voice = ""
                    source = ""
                    manual = false
                    version = 1
                    speakerManual = false
                    mixed = false
                    raw = ""
                }
            }
        }
        return TranscriptSnapshot(done, lines, samples)
    }

    fun add(text: String, chunk: String, atSamples: Long, samples: Int, role: String, spoken: String, note: String = ""): String =
        addLine(text, TranscriptLine(chunk, atSamples, role, spoken, note), samples)

    fun addLine(text: String, line: TranscriptLine, samples: Int = 0): String {
        val safe = line.text.replace('\n', ' ').replace('\r', ' ').trim()
        val mark = line.note.replace('\n', ' ').trim()
        return text.trimEnd() +
            "\ndone=${line.chunk}\nat=${line.atSamples}\nchunk=${line.chunk}\nsamples=$samples\nrole=${line.role}\nnote=$mark" +
            "\nid=${line.id}\nend=${line.endSamples}\nspeaker=${line.speakerId}\nvoice=${line.voiceRole}\nsource=${line.roleSource}" +
            "\nmanual=${if (line.manual) 1 else 0}\nversion=${line.textVersion}" +
            "\nspeakermanual=${if (line.speakerManual) 1 else 0}\nmixed=${if (line.mixed) 1 else 0}" +
            "\nraw=${line.rawText.replace('\n', ' ').replace('\r', ' ').trim()}\ntext=$safe\n"
    }

    /** A shorter copy must not erase lines that are already stored. */
    fun mergeKeeping(stored: List<TranscriptLine>, incoming: List<TranscriptLine>): List<TranscriptLine> {
        val byId = LinkedHashMap<String, TranscriptLine>()
        for (line in stored.filter { !it.partial }) {
            val id = line.id.ifBlank { "stored-${byId.size + 1}" }
            byId[id] = line.copy(id = id)
        }
        for (line in incoming.filter { !it.partial }) {
            val id = line.id.ifBlank { "incoming-${byId.size + 1}" }
            val previous = byId[id]
            byId[id] = if (previous == null) line.copy(id = id) else line.copy(
                id = id,
                role = if (previous.manual || previous.roleSource == "gigachat") previous.role else line.role,
                manual = previous.manual || line.manual,
                roleSource = if (previous.manual || previous.roleSource == "gigachat") previous.roleSource else line.roleSource,
                speakerId = when {
                    previous.speakerManual -> previous.speakerId
                    line.speakerId.isBlank() || line.speakerId == "UNKNOWN" -> previous.speakerId.ifBlank { line.speakerId }
                    else -> line.speakerId
                },
                speakerManual = previous.speakerManual || line.speakerManual,
                rawText = line.rawText.ifBlank { previous.rawText },
                text = keptText(previous, line),
            )
        }
        return byId.values.sortedBy { it.atSamples }
    }

    private fun keptText(previous: TranscriptLine, incoming: TranscriptLine): String {
        if (incoming.text.isBlank()) return previous.text
        val previousNormalized = previous.rawText.isNotBlank() && previous.text != previous.rawText
        val incomingRaw = incoming.rawText.ifBlank { incoming.text }
        if (previousNormalized && incoming.text == incomingRaw) return previous.text
        return incoming.text
    }

    fun writeAll(lines: List<TranscriptLine>): String {
        var text = empty()
        for (line in lines.filter { !it.partial }) text = addLine(text, line)
        return text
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
        "собеседник", "клиент" -> "клиент"
        else -> "неясно"
    }
}
