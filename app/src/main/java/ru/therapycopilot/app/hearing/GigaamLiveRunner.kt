package ru.therapycopilot.app.hearing

import android.content.Context
import android.os.Debug
import android.os.PowerManager
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import ru.therapycopilot.speech.LiveSegmenter
import ru.therapycopilot.speech.TranscriptJournal

/** Local two-pass GigaAM recognition for one meeting. Audio stays on the phone. */
class GigaamLiveRunner(private val context: Context) {
    private val live = ru.therapycopilot.speech.LiveTranscript()
    private val segmenter = LiveSegmenter()
    private var recognizer: OfflineRecognizer? = null
    private var loadMs = 0
    private var partialMs = 0
    private var finalMs = 0
    private var decodeMs = 0L
    private var decodedSamples = 0L
    private var finals = 0
    private var partials = 0
    private var words = 0
    private var errors = 0
    private var processed = 0L
    private var finalIndex = 0L

    fun run(stillRunning: () -> Boolean) {
        val files = SessionFiles(context, SessionFiles(context).id())
        val stored = TranscriptJournal.parse(files.transcriptText()).lines
        live.restore(stored, stored.maxOfOrNull { it.endSamples } ?: 0L)
        val origin = GigaamLiveBus.originSamples
        segmenter.startAt(origin)
        processed = origin
        publish("Подготавливаю распознавание…", "загрузка")
        if (!GigaamFiles(context).ready()) {
            publish("Модель GigaAM не скачана. Живое распознавание ждёт.", "нет модели")
            while (stillRunning() && files.snapshot()?.open == true) Thread.sleep(500)
            return
        }
        try {
            val started = System.nanoTime()
            recognizer = GigaamFiles(context).recognizer()
            loadMs = ((System.nanoTime() - started) / 1_000_000L).toInt()
            publish("Слушаю…", "локально")
            var idleFinalized = false
            while (stillRunning()) {
                val snap = files.snapshot() ?: break
                val paused = snap.open && !GigaamLiveBus.active
                drain()
                if (paused || !snap.open) {
                    if (!idleFinalized && GigaamLiveBus.queue.queuedSamples() == 0) {
                        segmenter.finish()?.let { finalizeCut(files, it.samples, it.startSample) }
                        idleFinalized = true
                        publish(if (snap.open) "Запись приостановлена." else "Сохраняю последние слова…", if (snap.open) "пауза" else "завершение")
                    }
                    if (!snap.open && GigaamLiveBus.queue.queuedSamples() == 0) break
                    Thread.sleep(40)
                    continue
                }
                idleFinalized = false
                if (GigaamLiveBus.queue.queuedSamples() == 0) {
                    val status = when {
                        segmenter.bufferedSamples() == 0 -> "Слушаю…"
                        lagSeconds() >= 2 -> "Обрабатываю запись…"
                        else -> "Распознаю речь…"
                    }
                    publish(status, "локально")
                    Thread.sleep(30)
                }
            }
            drain()
            segmenter.finish()?.let { finalizeCut(files, it.samples, it.startSample) }
            persist(files)
            publish("Расшифровка сохранена.", "локально")
        } catch (_: Exception) {
            errors += 1
            publish("Распознавание GigaAM остановилось.", "ошибка")
        } finally {
            recognizer?.release()
            recognizer = null
        }
    }

    private fun drain() {
        while (true) {
            val block = GigaamLiveBus.queue.poll() ?: return
            val samples = FloatArray(block.size) { block[it] / 32768f }
            block.fill(0)
            val lagging = lagSeconds() >= 2
            for (cut in segmenter.accept(samples)) {
                if (cut.final) finalizeCut(SessionFiles(context, SessionFiles(context).id()), cut.samples, cut.startSample)
                else if (!lagging) partial(cut.samples, cut.startSample)
            }
            samples.fill(0f)
            processed = segmenter.originSample() + segmenter.bufferedSamples()
        }
    }

    private fun partial(samples: FloatArray, start: Long) {
        val text = decode(samples) ?: return
        partials += 1
        if (text.isNotBlank()) live.showPartial(start, text)
        publish("Распознаю речь…", "локально")
    }

    private fun finalizeCut(files: SessionFiles, samples: FloatArray, start: Long) {
        val decoded = decode(samples)
        val text = decoded ?: live.visible().lastOrNull { it.partial }?.text.orEmpty()
        finals += 1
        words += text.split(Regex("\\s+")).count { it.isNotBlank() }
        finalIndex += 1
        val end = start + samples.size
        live.showFinal("gigaam", finalIndex, start, end, "неясно", text)
        processed = end
        persist(files)
        publish("Слушаю…", "локально")
    }

    private fun decode(samples: FloatArray): String? {
        val engine = recognizer ?: return null
        if (samples.size < 1_600) return ""
        val started = System.nanoTime()
        return try {
            val stream = engine.createStream()
            stream.acceptWaveform(samples, 16_000)
            engine.decode(stream)
            val text = engine.getResult(stream).text.trim()
            stream.release()
            val spent = (System.nanoTime() - started) / 1_000_000L
            decodeMs += spent
            decodedSamples += samples.size
            if (samples.size < 16_000 * 6) partialMs = spent.toInt() else finalMs = spent.toInt()
            text
        } catch (_: Exception) {
            errors += 1
            null
        }
    }

    private fun persist(files: SessionFiles) {
        val merged = files.saveTranscript(live.finals())
        if (merged.size > live.finals().size) live.restore(merged, live.lastFinalEndSample())
    }

    private fun lagSeconds(): Int {
        val captured = maxOf(GigaamLiveBus.capturedSamples, SessionRuntime.state.value.capturedSamples)
        return (((captured - processed).coerceAtLeast(0)) / 16_000L).toInt()
    }

    private fun publish(status: String, connection: String) {
        val audioSec = decodedSamples / 16_000.0
        val rtf = if (audioSec <= 0.0) "нет данных" else "%.3f".format((decodeMs / 1000.0) / audioSec)
        val report = listOf(
            "движок=GigaAM",
            "загрузка=${loadMs} мс",
            "запись=${SessionRuntime.state.value.seconds} с",
            "обработано=${processed / 16_000} с",
            "очередь=${GigaamLiveBus.queue.queuedSamples() / 16_000} с",
            "partial=${partialMs} мс",
            "final=${finalMs} мс",
            "RTF=$rtf",
            "фрагменты=$finals",
            "слова=$words",
            "память=${memoryMb()} МБ",
            "тепло=${thermal()}",
            "пропуски=${GigaamLiveBus.queue.skippedSamples}",
            "ошибки=$errors",
        ).joinToString("; ")
        TranscriptRuntime.update {
            it.copy(
                running = true,
                status = status,
                lagSeconds = lagSeconds(),
                lines = live.visible(),
                engine = "GigaAM",
                connection = connection,
                processedSeconds = (processed / 16_000L).toInt(),
                unsentSeconds = GigaamLiveBus.queue.queuedSamples() / 16_000,
                errors = errors,
                partialCount = partials,
                finalCount = finals,
                audioSeconds = SessionRuntime.state.value.seconds,
                liveSession = SessionRuntime.state.value.recording,
                report = report,
                modelLoadMs = loadMs,
                partialMs = partialMs,
                finalMs = finalMs,
                words = words,
                memoryMb = memoryMb().toInt(),
                thermal = thermal(),
                skippedSamples = GigaamLiveBus.queue.skippedSamples.toInt(),
            )
        }
    }

    private fun memoryMb(): Long =
        (Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)

    private fun thermal(): String {
        val power = context.getSystemService(PowerManager::class.java)
        return if (android.os.Build.VERSION.SDK_INT >= 29) power.currentThermalStatus.toString() else "нет данных"
    }
}
