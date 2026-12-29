package ru.therapycopilot.app.hearing

import android.app.Application
import android.media.AudioManager
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.SoundCheckBuffer
import ru.therapycopilot.speech.CloudSpeechCancelled
import ru.therapycopilot.speech.ComparisonRun
import ru.therapycopilot.speech.ComparisonScript
import ru.therapycopilot.speech.SpeechComparison
import ru.therapycopilot.speech.SpeechPiece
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

/** Quality test: one minute of reading goes through the same recognizer cuts, GigaChat and phone. */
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
                    update(current) { ComparisonState(status = "Тест отменён.") }
                } catch (error: CheckError) {
                    update(current) { ComparisonState(status = error.message.orEmpty()) }
                } catch (_: Exception) {
                    update(current) { ComparisonState(status = "Тест не удался. Попробуйте ещё раз.") }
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
        val cuts = ArrayList<SpeechPiece>()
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
            cuts += SpeechModule.cut(loaded, buffer, bySpeaker = false)
            buffer.clear()
            if (cuts.isEmpty()) throw CheckError("В записи не найдено речи.")
            val pieces = cuts.map { it.samples }
            val recognizer = SpeechModule.recognizer(app, loaded)
            val model = CloudSpeechRuntime.state.value.model
            val phoneRun = SpeechComparison.run("На телефоне", pieces, { SystemClock.elapsedRealtime() }, { current.cancelled }) {
                recognizer.recognizeOnPhone(it)
            }
            val lines = ArrayList<String>()
            var tokens = 0
            var fallbacks = 0
            var index = 0
            val cloudRun = SpeechComparison.run(
                model, pieces, { SystemClock.elapsedRealtime() }, { current.cancelled },
                progress = { n -> update(current) { it.copy(status = "GigaChat: кусок $n из ${pieces.size}") } },
            ) { piece ->
                val started = SystemClock.elapsedRealtime()
                val result = recognizer.recognize(piece) { current.cancelled }
                if (current.cancelled) throw CloudSpeechCancelled()
                tokens += result.tokens ?: 0
                if (result.onPhone) fallbacks++
                lines += "Кусок ${++index}: " + SpeechModule.note(SystemClock.elapsedRealtime() - started, result.tokens, result.fallback)
                result.text
            }
            val (scored, used) = SpeechComparison.score(ComparisonScript.text, listOf(phoneRun, cloudRun), timeUp)
            val words = WordErrorRate.normalize(ComparisonScript.text).size
            val partial = if (used < words) "Минута закончилась раньше текста, поэтому оценка по первым $used словам из $words.\n" else ""
            val summary = "${partial}Кусков речи: ${cuts.size}. Токены GigaChat: $tokens. Кусков распознано на телефоне: $fallbacks.\n" +
                lines.joinToString("\n") + "\n" + details.lines().take(2).joinToString("\n") + "\n" + cloud.warning()
            update(current) { ComparisonState(runs = scored, summary = summary.trim()) }
        } finally {
            buffer.clear()
            cuts.forEach { it.samples.fill(0f) }
            engine?.release()
        }
    }
}
