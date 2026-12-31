package ru.therapycopilot.app.hearing

import android.content.Context
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import ru.therapycopilot.speech.LiveCut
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
    private var blankPreviews = 0
    private var skippedPreviews = 0
    private var words = 0
    private var errors = 0
    private var processed = 0L
    private var finalIndex = 0L
    private var generation = 0

    fun run(stillRunning: () -> Boolean) {
        val files = SessionFiles(context, SessionFiles(context).id())
        generation = GigaamLiveBus.generation
        val stored = TranscriptJournal.parse(files.transcriptText()).lines
        live.restore(stored, stored.maxOfOrNull { it.endSamples } ?: 0L)
        finalIndex = stored.mapNotNull { line ->
            line.id.removePrefix("gigaam-").substringBefore("-").toLongOrNull()
        }.maxOrNull() ?: stored.size.toLong()
        val origin = (GigaamLiveBus.capturedSamples - GigaamLiveBus.queue.queuedSamples()).coerceAtLeast(GigaamLiveBus.originSamples)
        segmenter.startAt(origin)
        processed = origin
        Log.i(TAG, "start meeting=${files.id()} origin=$origin")
        publish("Подготавливаю распознавание…", "загрузка")
        if (!GigaamFiles(context).ready()) {
            publish("Модель GigaAM не скачана.", "нет модели")
            while (alive(stillRunning) && !GigaamLiveBus.ended) Thread.sleep(400)
            return
        }
        try {
            val started = System.nanoTime()
            recognizer = GigaamFiles(context).recognizer()
            loadMs = ((System.nanoTime() - started) / 1_000_000L).toInt()
            Log.i(TAG, "model loaded ms=$loadMs")
            publish("Слушаю…", "локально")
            var idleFinalized = false
            while (alive(stillRunning)) {
                val snap = files.snapshot()
                val ended = GigaamLiveBus.ended || snap?.open != true
                val paused = !ended && !GigaamLiveBus.active
                drain(files)
                if (paused || ended) {
                    if (!idleFinalized && GigaamLiveBus.queue.queuedSamples() == 0) {
                        segmenter.finish()?.let { finalizeCut(files, it.samples, it.startSample) }
                        idleFinalized = true
                        persist(files)
                        if (ended) Log.i(TAG, "finalizing tail")
                        publish(
                            if (ended) "Обрабатываю текст…" else "Запись приостановлена.",
                            if (ended) "завершение" else "пауза",
                        )
                    }
                    if (ended && GigaamLiveBus.queue.queuedSamples() == 0) break
                    Thread.sleep(40)
                    continue
                }
                idleFinalized = false
                if (GigaamLiveBus.queue.queuedSamples() == 0) {
                    publish(liveStatus(), "локально")
                    Thread.sleep(30)
                }
            }
            if (GigaamLiveBus.generation == generation) {
                drain(files)
                segmenter.finish()?.let { finalizeCut(files, it.samples, it.startSample) }
                persist(files)
                Log.i(TAG, "final saved lines=${live.finals().size}")
                publish("Расшифровка сохранена.", "локально")
            }
        } catch (_: Exception) {
            errors += 1
            Log.i(TAG, "finalization failed")
            publish("Финальная обработка недоступна, сохранена сырая стенограмма.", "ошибка")
        } finally {
            recognizer?.release()
            recognizer = null
        }
    }

    private fun alive(stillRunning: () -> Boolean): Boolean =
        stillRunning() && GigaamLiveBus.generation == generation

    private fun drain(files: SessionFiles) {
        var held: LiveCut? = null
        while (GigaamLiveBus.generation == generation) {
            val block = GigaamLiveBus.queue.poll() ?: break
            val samples = FloatArray(block.size) { block[it] / 32768f }
            block.fill(0)
            for (cut in segmenter.accept(samples)) {
                if (cut.final) {
                    held = null
                    finalizeCut(files, cut.samples, cut.startSample)
                } else if (!previewLagging() || live.visible().none { it.partial }) {
                    held = null
                    partial(cut.samples, cut.startSample)
                } else {
                    held = cut
                    skippedPreviews += 1
                }
            }
            samples.fill(0f)
            processed = segmenter.originSample() + segmenter.bufferedSamples()
        }
        val preview = held ?: return
        if (!previewLagging() || live.visible().none { it.partial }) partial(preview.samples, preview.startSample)
    }

    private fun previewLagging(): Boolean = GigaamLiveBus.queue.queuedSamples() >= 32_000

    private fun partial(samples: FloatArray, start: Long) {
        val text = decode(samples) ?: return
        partials += 1
        if (text.isNotBlank()) live.showPartial(start, text) else blankPreviews += 1
        publish("Распознаю речь…", "локально")
    }

    private fun finalizeCut(files: SessionFiles, samples: FloatArray, start: Long) {
        val decoded = decode(samples)
        val text = decoded?.takeIf { it.isNotBlank() }
            ?: live.visible().lastOrNull { it.partial && it.atSamples == start }?.text.orEmpty()
        finals += 1
        words += text.split(Regex("\\s+")).count { it.isNotBlank() }
        val end = start + samples.size
        if (text.isNotBlank()) {
            finalIndex += 1
            live.showFinal("gigaam", finalIndex, start, end, "неясно", text)
            persist(files)
        }
        processed = end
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
            Log.i(TAG, "decoded samples=${samples.size} ms=$spent")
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
        val captured = GigaamLiveBus.capturedSamples
        return (((captured - processed).coerceAtLeast(0)) / 16_000L).toInt()
    }

    private fun liveStatus(): String {
        val captured = GigaamLiveBus.capturedSamples
        return when {
            recognizer == null -> "Модель GigaAM не запустилась."
            GigaamLiveBus.blocks == 0L && SessionRuntime.state.value.seconds >= 2 -> "Звук с микрофона не поступает."
            lagSeconds() >= 2 || GigaamLiveBus.queue.queuedSamples() >= 32_000 -> "Обрабатываю запись…"
            segmenter.bufferedSamples() == 0 && captured >= 0L -> "Слушаю…"
            else -> "Распознаю речь…"
        }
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
            "черновики=$partials",
            "пустые=$blankPreviews",
            "пропуск_черновиков=$skippedPreviews",
            "rms=${"%.4f".format(segmenter.lastRms)}",
            "rms_макс=${"%.4f".format(segmenter.maxRms)}",
            "блоки=${segmenter.blocks}",
            "речь_блоки=${segmenter.speechBlocks}",
            "речь_с=${segmenter.speechSamples / 16_000.0}",
            "микрофон_rms=${GigaamLiveBus.lastRms.toInt()}",
            "микрофон_макс=${GigaamLiveBus.maxRms.toInt()}",
            "микрофон_блоки=${GigaamLiveBus.blocks}",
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
                lines = live.visible().toList(),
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

    private companion object {
        const val TAG = "GigaamLive"
    }
}
