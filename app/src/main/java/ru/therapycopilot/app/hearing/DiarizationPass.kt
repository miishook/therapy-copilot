package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.speech.RoleAudio
import ru.therapycopilot.speech.SpeakerTracker
import ru.therapycopilot.speech.TranscriptJournal

/** Re-reads encrypted session audio after pause. Does not call Yandex or GigaChat. */
object DiarizationPass {
    @Volatile private var running = false

    fun request(context: Context, thenRoles: Boolean, finishing: Boolean) {
        if (running) return
        running = true
        Thread({
            try {
                refine(context.applicationContext)
                if (thenRoles) RoleAnalysis.request(context.applicationContext, finishing)
            } finally {
                running = false
            }
        }, "session-diarization").start()
    }

    private fun refine(context: Context) {
        val root = ModelStore(context).readyRoot() ?: run {
            MeetingSpeakers.refineStatus = "нет модели голоса"
            return
        }
        val files = SessionFiles(context, SessionFiles(context).id())
        val lines = TranscriptJournal.parse(files.transcriptText()).lines.filter { it.text.isNotBlank() || it.note.isNotBlank() }
        if (lines.none { it.text.isNotBlank() }) {
            MeetingSpeakers.refineStatus = "нет реплик"
            return
        }
        MeetingSpeakers.refineStatus = "идёт"
        TranscriptRuntime.update { it.copy(status = "Уточняю говорящих по сохранённой записи…") }
        val engine = SherpaEngine(root)
        val print = HearingRuntime.voicePrint ?: VoicePrintStore(context).current()
        try {
            synchronized(MeetingSpeakers.tracker) { MeetingSpeakers.tracker.reset() }
            val updated = lines.toMutableList()
            for (index in updated.indices) {
                val line = updated[index]
                if (line.text.isBlank() || line.speakerManual) continue
                val span = RoleAudio.span(line.atSamples, line.endSamples.coerceAtLeast(line.atSamples + 1), sessionSamples(files))
                val pcm = readSession(files, span.first, (span.second - span.first).toInt()) ?: continue
                val samples = floats(pcm)
                pcm.fill(0)
                val guess = SpeakerAnalysis.guess(samples, engine::embedding, print, updateProfiles = true)
                samples.fill(0f)
                updated[index] = line.copy(
                    speakerId = guess.speakerId,
                    mixed = guess.mixed,
                    voiceRole = SpeakerAnalysis.voiceMark(guess.similarity, print != null),
                )
            }
            smooth(updated)
            val merged = files.saveTranscript(updated)
            val unknown = updated.count { it.text.isNotBlank() && (it.speakerId.isBlank() || it.speakerId == SpeakerTracker.UNKNOWN || it.mixed) }
            MeetingSpeakers.refineStatus = "готово, не определено $unknown"
            TranscriptRuntime.update {
                it.copy(
                    lines = merged.filter { line -> line.text.isNotBlank() },
                    status = "Говорящие уточнены. Не определено: $unknown.",
                )
            }
        } finally {
            engine.release()
        }
    }

    private fun smooth(lines: MutableList<ru.therapycopilot.speech.TranscriptLine>) {
        for (index in 1 until lines.lastIndex) {
            val line = lines[index]
            if (line.speakerManual || line.text.isBlank()) continue
            val prev = lines[index - 1].speakerId
            val next = lines[index + 1].speakerId
            val short = line.endSamples - line.atSamples < 20_000
            if (short && prev.isNotBlank() && prev == next && prev != SpeakerTracker.UNKNOWN && line.speakerId != prev) {
                lines[index] = line.copy(speakerId = prev, mixed = false)
            }
        }
    }

    private fun sessionSamples(files: SessionFiles): Long = files.snapshot()?.samples ?: 0L

    private fun readSession(files: SessionFiles, from: Long, samples: Int): ByteArray? {
        val journal = files.journalPlain()
        val snap = files.snapshot() ?: return null
        var cursor = 0L
        val out = ByteArray(samples * 2)
        var written = 0
        for (name in snap.chunks) {
            val count = ru.therapycopilot.speech.SessionJournal.chunkSamples(journal, name)
            val chunkStart = cursor
            val chunkEnd = cursor + count
            cursor = chunkEnd
            if (chunkEnd <= from || chunkStart >= from + samples) continue
            val pcm = files.readChunk(name)
            val localFrom = ((from - chunkStart).coerceAtLeast(0)).toInt()
            val localTo = minOf(count, (from + samples - chunkStart).toInt())
            val bytes = (localTo - localFrom) * 2
            if (bytes > 0 && localFrom * 2 + bytes <= pcm.size) {
                pcm.copyInto(out, written, localFrom * 2, localFrom * 2 + bytes)
                written += bytes
            }
            pcm.fill(0)
        }
        return if (written >= 2) out.copyOf(written) else null
    }

    private fun floats(pcm: ByteArray): FloatArray = FloatArray(pcm.size / 2) { index ->
        val lo = pcm[index * 2].toInt() and 0xff
        val hi = pcm[index * 2 + 1].toInt()
        var value = (hi shl 8) or lo
        if (value > 32767) value -= 65536
        value / 32768f
    }
}
