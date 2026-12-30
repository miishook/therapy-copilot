package ru.therapycopilot.app.hearing

import android.content.Context
import ru.therapycopilot.speechkit.FullDataRecognizer
import ru.therapycopilot.speechkit.FullDataSpeakers
import ru.therapycopilot.speechkit.PcmWav
import ru.therapycopilot.speechkit.SpeechkitProto
import kotlin.math.sqrt

data class ExperimentLine(
    val speaker: String,
    val time: String,
    val text: String,
    val channelTag: String = "",
)

data class ExperimentState(
    val confirm: Boolean = false,
    val confirmFixture: Boolean = false,
    val running: Boolean = false,
    val showSpeakers: Boolean = false,
    val lines: List<ExperimentLine> = emptyList(),
    val report: String = "",
    val status: String = "",
)

object ExperimentRuntime {
    @Volatile var state = ExperimentState()
        private set

    fun update(block: (ExperimentState) -> ExperimentState) {
        state = block(state)
        TranscriptRuntime.update { it.copy(experiment = state) }
    }
}

/** Paid FULL_DATA pass over already saved session audio. Starts only after confirmation. */
object FullDataExperiment {
    @Volatile private var running = false

    fun request(context: Context) = start(context, fixture = false)

    fun requestFixture(context: Context) = start(context, fixture = true)

    private fun start(context: Context, fixture: Boolean) {
        if (running) return
        running = true
        ExperimentRuntime.update {
            it.copy(
                confirm = false,
                confirmFixture = false,
                running = true,
                status = if (fixture) "Отправляю тестовый WAV в Yandex SpeechKit FULL_DATA…" else "Отправляю сохранённый фрагмент в Yandex SpeechKit FULL_DATA…",
            )
        }
        Thread({
            try {
                if (fixture) runFixture(context.applicationContext) else run(context.applicationContext)
            } finally {
                running = false
                ExperimentRuntime.update { it.copy(running = false) }
            }
        }, "session-fulldata").start()
    }

    private fun runFixture(context: Context) {
        val key = RecognitionSettings(context).yandexKeys.readKey()
        if (key.isNullOrBlank()) {
            fail("Нет API-ключа Yandex SpeechKit.", "NO_KEY")
            return
        }
        val wav = context.assets.open("diarization/aba.wav").use { it.readBytes() }
        val info = PcmWav.inspect(wav)
        if (!info.riff || !info.pcm || info.channels != 1 || info.sampleRate != 16_000 || info.bits != 16) {
            fail("Тестовый WAV собран неверно.", "WAV")
            return
        }
        publish(FullDataRecognizer.recognize(key, wav), info, gaps = 0, source = "тестовый WAV А-Б-А")
    }

    private fun run(context: Context) {
        val key = RecognitionSettings(context).yandexKeys.readKey()
        if (key.isNullOrBlank()) {
            fail("Нет API-ключа Yandex SpeechKit.", "NO_KEY")
            return
        }
        val files = SessionFiles(context, SessionFiles(context).id())
        val audio = readPrefix(files, SpeechkitProto.FULL_DATA_SECONDS * SpeechkitProto.SAMPLE_RATE)
        if (audio.pcm.size < SpeechkitProto.SAMPLE_RATE * 2) {
            fail("В сохранённой записи слишком мало звука.", "SHORT_AUDIO")
            return
        }
        if (audio.rms < 80.0) {
            fail("В сохранённом фрагменте нет слышимого звука.", "SILENCE")
            return
        }
        val wav = PcmWav.wrap(audio.pcm)
        val info = PcmWav.inspect(wav)
        if (!info.riff || !info.pcm || info.channels != 1 || info.sampleRate != 16_000 || info.bits != 16 || info.dataBytes != audio.pcm.size) {
            fail("Не удалось собрать корректный моно WAV.", "WAV")
            return
        }
        val result = FullDataRecognizer.recognize(key, wav)
        wav.fill(0)
        audio.pcm.fill(0)
        publish(result, info, audio.gaps, "SessionFiles")
    }

    private fun publish(result: ru.therapycopilot.speechkit.FullDataResult, info: ru.therapycopilot.speechkit.WavInfo, gaps: Int, source: String) {
        if (!result.ok) {
            fail(result.status, result.code, info.durationMs, result.elapsedMs, result.events)
            return
        }
        val rawTags = result.phrases.joinToString(",") { it.channelTag.ifBlank { "пусто" } }
        val tags = FullDataSpeakers.uniqueTags(result.phrases)
        val lines = ArrayList<ExperimentLine>()
        for (phrase in result.phrases) {
            val speaker = FullDataSpeakers.speakerTitle(phrase.channelTag, tags)
            for (paragraph in FullDataSpeakers.paragraphs(phrase.text)) {
                lines += ExperimentLine(speaker, clock(phrase.startMs), paragraph, phrase.channelTag.ifBlank { "пусто" })
            }
        }
        val counts = tags.joinToString(", ") { tag ->
            "${FullDataSpeakers.speakerTitle(tag, tags)}: ${result.phrases.count { it.channelTag == tag }}"
        }.ifBlank { "меток нет" }
        val report = buildString {
            append("источник=$source; режим=FULL_DATA; модель=${SpeechkitProto.FULL_DATA_MODEL}; ")
            append("SPEAKER_LABELING_ENABLED; длительность=${info.durationMs / 1000.0} с; статус=${result.status}; код=${result.code}; ")
            append("время=${result.elapsedMs} мс; результатов до обработки=${result.events}; после обработки=${result.phrases.size}; ")
            append("события=${result.trace}; ")
            append("channel_tag до группировки=$rawTags; уникальных=${tags.size}; фрагменты=$counts; ")
            append("времена слов=${if (result.phrases.any { it.wordTimes }) "есть" else "нет"}; ")
            append("нормализованный текст=${if (result.phrases.any { it.normalized }) "есть" else "нет"}; ")
            append("разрывы записи=$gaps; каналы=${info.channels}; частота=${info.sampleRate}")
        }
        ExperimentRuntime.update {
            it.copy(
                showSpeakers = true,
                lines = lines,
                report = report,
                status = if (lines.isEmpty()) "Яндекс не вернул фраз с разделением голосов." else "Готова расшифровка Яндекса с разделением голосов.",
            )
        }
        TranscriptRuntime.update { it.copy(status = ExperimentRuntime.state.status) }
    }

    private fun fail(message: String, code: String, durationMs: Long = 0, elapsedMs: Int = 0, events: Int = 0) {
        ExperimentRuntime.update {
            it.copy(
                showSpeakers = false,
                lines = emptyList(),
                report = "режим=FULL_DATA; модель=${SpeechkitProto.FULL_DATA_MODEL}; длительность=${durationMs / 1000} с; статус=ошибка; код=$code; время=$elapsedMs мс; событий=$events",
                status = message,
            )
        }
        TranscriptRuntime.update { it.copy(status = message) }
    }

    private data class Prefix(val pcm: ByteArray, val rms: Double, val gaps: Int)

    private fun readPrefix(files: SessionFiles, maxSamples: Int): Prefix {
        val journal = files.journalPlain()
        val snap = files.snapshot() ?: return Prefix(ByteArray(0), 0.0, 0)
        val out = ByteArray(maxSamples * 2)
        var written = 0
        for (name in snap.chunks) {
            if (written >= out.size) break
            val pcm = files.readChunk(name)
            val take = minOf(pcm.size, out.size - written)
            pcm.copyInto(out, written, 0, take)
            written += take
            pcm.fill(0)
        }
        val pcm = out.copyOf(written - written % 2)
        out.fill(0)
        var energy = 0.0
        var count = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val value = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)
            val signed = if (value > 32767) value - 65536 else value
            energy += signed.toDouble() * signed
            count += 1
            i += 2
        }
        val gaps = snap.gaps.count { it.atSamples < maxSamples }
        return Prefix(pcm, if (count == 0) 0.0 else sqrt(energy / count), gaps)
    }

    private fun clock(ms: Long): String {
        val total = (ms / 1000L).toInt().coerceAtLeast(0)
        return "%02d:%02d:%02d".format(total / 3600, (total % 3600) / 60, total % 60)
    }
}
