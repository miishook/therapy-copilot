package ru.therapycopilot.app.hearing

import android.app.Application
import android.media.AudioManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.SoundCheckBuffer
import ru.therapycopilot.speech.CloudPieces
import ru.therapycopilot.speech.CloudSpeechCancelled
import ru.therapycopilot.speech.ComparisonRun
import ru.therapycopilot.speech.ComparisonScript
import ru.therapycopilot.speech.RecognitionMode
import ru.therapycopilot.speech.SpeechComparison
import ru.therapycopilot.speech.WordErrorRate
import kotlin.concurrent.thread

enum class ComparisonPhase { IDLE, RECORDING, RUNNING }

data class ComparisonState(
    val phase: ComparisonPhase = ComparisonPhase.IDLE,
    val status: String = "",
    val secondsLeft: Int = ComparisonScript.SECONDS,
    val runs: List<ComparisonRun> = emptyList(),
    val summary: String = "",
)

class ComparisonViewModel(application: Application) : AndroidViewModel(application) {
    private val cloud = CloudSpeechRuntime.get(application)
    private val _state = MutableStateFlow(ComparisonState())
    val state: StateFlow<ComparisonState> = _state
    private val lock = Any()
    private var job: Job? = null
    private var worker: Thread? = null

    private class Job {
        @Volatile var finished = false
        @Volatile var cancelled = false
    }

    fun showMessage(message: String) {
        synchronized(lock) { if (job == null) _state.value = _state.value.copy(status = message) }
    }

    fun start(source: MicSource, input: InputDevice?) {
        if (HearingRuntime.snapshot().recording) return showMessage("Сейчас идёт запись слуха. Сначала остановите её.")
        if (input == null) return showMessage("Микрофон не найден. Обновите список микрофонов.")
        synchronized(lock) {
            if (job != null) return
            val current = Job()
            job = current
            _state.value = ComparisonState(ComparisonPhase.RECORDING, "Открываю микрофон…")
            val previous = worker
            worker = thread(name = "speech-compare") {
                previous?.join()
                try {
                    compare(current, source, input)
                } catch (_: CloudSpeechCancelled) {
                    update(current) { ComparisonState(status = "Сравнение отменено.") }
                } catch (error: CheckError) {
                    update(current) { ComparisonState(status = error.message.orEmpty()) }
                } catch (_: Exception) {
                    update(current) { ComparisonState(status = "Сравнение не удалось. Попробуйте ещё раз.") }
                } finally {
                    synchronized(lock) { if (job === current) job = null }
                }
            }
        }
    }

    fun finishReading() {
        synchronized(lock) { job?.finished = true }
    }

    fun cancel() {
        synchronized(lock) { job?.cancelled = true }
    }

    fun clear() {
        synchronized(lock) {
            job?.cancelled = true
            job = null
            _state.value = ComparisonState()
        }
    }

    override fun onCleared() = clear()

    private fun update(current: Job, block: (ComparisonState) -> ComparisonState) {
        synchronized(lock) { if (job === current) _state.value = block(_state.value) }
    }

    private fun compare(current: Job, source: MicSource, input: InputDevice) {
        val app = getApplication<Application>()
        val buffer = SoundCheckBuffer(SoundCheckBuffer.SAMPLE_RATE * ComparisonScript.SECONDS)
        val pieces = ArrayList<FloatArray>()
        var engine: SherpaEngine? = null
        try {
            val details = MemoryCapture(app.getSystemService(AudioManager::class.java))
                .capture(buffer, source, input, { current.finished || current.cancelled }) { status, left ->
                    update(current) { it.copy(status = status ?: it.status, secondsLeft = left ?: it.secondsLeft) }
                }
            if (current.cancelled) throw CloudSpeechCancelled()
            val timeUp = buffer.full
            update(current) { it.copy(phase = ComparisonPhase.RUNNING, status = "Готовлю распознавание…") }
            val root = ModelStore(app).readyRoot() ?: throw CheckError("Модели слуха не готовы. Откройте экран слуха и дождитесь их.")
            val loaded = SherpaEngine(root)
            engine = loaded
            split(loaded, buffer, pieces)
            buffer.clear()
            if (pieces.isEmpty()) throw CheckError("В записи не найдено речи.")

            val runs = RecognitionMode.entries.map { mode ->
                if (!cloud.hasKey(mode)) {
                    ComparisonRun(mode, error = "Нет ключа. Введите его в настройках на стенде.")
                } else {
                    SpeechComparison.run(
                        mode,
                        pieces,
                        now = { SystemClock.elapsedRealtime() },
                        cancelled = { current.cancelled },
                        progress = { n -> update(current) { it.copy(status = "${mode.titleRu}: кусок $n из ${pieces.size}") } },
                    ) { piece ->
                        if (mode == RecognitionMode.PHONE) {
                            loaded.transcribe(piece)
                        } else {
                            CloudPieces.send(piece) { wav -> CloudSpeechRuntime.transcribeBlocking(cloud, mode, wav) { current.cancelled } }
                        }
                    }
                }
            }
            val (scored, used) = SpeechComparison.score(ComparisonScript.text, runs, timeUp)
            val words = WordErrorRate.normalize(ComparisonScript.text).size
            val partial = if (used < words) "Минута закончилась раньше текста, поэтому оценка по первым $used словам из $words.\n" else ""
            val summary = "${partial}Кусков речи: ${pieces.size}.\n${details.lines().take(2).joinToString("\n")}\n${cloud.warning()}".trim()
            update(current) { ComparisonState(runs = scored, summary = summary) }
        } finally {
            buffer.clear()
            pieces.forEach { it.fill(0f) }
            engine?.release()
        }
    }

    private fun split(engine: SherpaEngine, buffer: SoundCheckBuffer, pieces: MutableList<FloatArray>) {
        fun drain() {
            while (!engine.vad.empty()) {
                val segment = engine.vad.front()
                engine.vad.pop()
                if (!CloudPieces.silent(segment.samples)) pieces += segment.samples.copyOf()
                segment.samples.fill(0f)
            }
        }
        var offset = 0
        while (offset < buffer.size) {
            val count = minOf(512, buffer.size - offset)
            val chunk = FloatArray(count) { buffer.samples[offset + it] / 32768f }
            engine.vad.acceptWaveform(chunk)
            chunk.fill(0f)
            drain()
            offset += count
        }
        engine.vad.flush()
        drain()
    }
}
