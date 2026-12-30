package ru.therapycopilot.app.hearing

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.audio.SoundCheckBuffer
import ru.therapycopilot.speech.RecognitionCatalog
import ru.therapycopilot.speech.RecognitionScorecard
import ru.therapycopilot.speech.SpeechPiece
import kotlin.concurrent.thread
import kotlin.math.roundToInt

enum class CheckPhase { IDLE, WORKING }

data class CheckState(
    val phase: CheckPhase = CheckPhase.IDLE,
    val status: String = "",
    val pasted: String = "",
    val transcript: String = "",
    val report: String = "",
)

/** Check mode: a loaded file or pasted dialogue text, without the microphone. */
class CheckViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(CheckState())
    val state: StateFlow<CheckState> = _state
    private val lock = Any()
    private var worker: Thread? = null
    @Volatile private var cancelled = false

    fun setPasted(text: String) {
        _state.value = _state.value.copy(pasted = text)
    }

    fun showPasted() {
        val text = _state.value.pasted.trim()
        if (text.isEmpty()) {
            _state.value = _state.value.copy(status = "Вставьте текст диалога.")
            return
        }
        _state.value = _state.value.copy(
            status = "Текст принят. Распознавание для него не запускалось.",
            transcript = text,
            report = "",
        )
    }

    fun load(uri: Uri) {
        if (HearingRuntime.snapshot().recording) {
            _state.value = _state.value.copy(status = "Сейчас идёт запись слуха. Сначала остановите её.")
            return
        }
        synchronized(lock) {
            if (_state.value.phase == CheckPhase.WORKING) return
            cancelled = false
            _state.value = _state.value.copy(phase = CheckPhase.WORKING, status = "Читаю файл…", transcript = "", report = "")
            worker = thread(name = "speech-check") { run(uri) }
        }
    }

    fun cancel() {
        cancelled = true
    }

    fun clear() {
        cancelled = true
        _state.value = CheckState(pasted = _state.value.pasted)
    }

    override fun onCleared() = clear()

    private fun run(uri: Uri) {
        val app = getApplication<Application>()
        var samples = FloatArray(0)
        var pieces = emptyList<SpeechPiece>()
        var engine: SherpaEngine? = null
        try {
            samples = AudioFileDecoder.decode(app, uri)
            if (cancelled) throw CheckError("Проверка остановлена.")
            val seconds = samples.size / 16_000f
            _state.value = _state.value.copy(status = "Распознаю на телефоне…")
            val root = ModelStore(app).readyRoot() ?: throw CheckError("Модели слуха не готовы. Вернитесь на экран слуха и дождитесь их.")
            val loaded = SherpaEngine(root)
            engine = loaded
            val buffer = SoundCheckBuffer(samples.size + 1)
            val shorts = ShortArray(samples.size) { (samples[it] * 32768f).roundToInt().coerceIn(-32768, 32767).toShort() }
            buffer.append(shorts, shorts.size, 1)
            shorts.fill(0)
            pieces = SpeechModule.cut(loaded, buffer, bySpeaker = false)
            buffer.clear()
            if (pieces.isEmpty()) throw CheckError("В записи не найдено речи.")
            val recognizer = SpeechModule.recognizer(loaded)
            val texts = ArrayList<String>()
            var totalMs = 0L
            for ((index, piece) in pieces.withIndex()) {
                if (cancelled) throw CheckError("Проверка остановлена.")
                _state.value = _state.value.copy(status = "Телефон: кусок ${index + 1} из ${pieces.size}")
                val started = SystemClock.elapsedRealtime()
                val result = recognizer.recognize(piece.samples) { cancelled }
                totalMs += SystemClock.elapsedRealtime() - started
                texts += result.text.trim()
            }
            val transcript = texts.filter { it.isNotEmpty() }.joinToString(" ")
            val reference = _state.value.pasted.trim()
            val report = buildString {
                append("Распознаёт ${RecognitionCatalog.working.titleRu}. ")
                append("Длина записи: ${"%.1f".format(seconds)} с. ")
                append("Кусков: ${pieces.size}. ")
                append("Время: ${"%.1f".format(totalMs / 1000.0)} с, ${"%.1f".format(totalMs / 1000.0 / (seconds / 60f))} с на минуту звука. ")
                append("Токены: 0, звук никуда не отправлялся.")
                if (reference.isNotEmpty()) {
                    val score = RecognitionScorecard.score(reference, transcript)
                    append("\nОшибок по словам: ${"%.1f".format(score.wordErrorRate * 100)}%. ")
                    append("Вставленных фраз: ${score.insertedPhrases}. ")
                    append("Пересказанных фраз: ${score.rewrittenPhrases}.")
                } else {
                    append("\nЧтобы посчитать ошибки, вставьте текст, который звучит в файле.")
                }
            }
            _state.value = _state.value.copy(phase = CheckPhase.IDLE, status = "Готово.", transcript = transcript.ifBlank { "Пустой ответ." }, report = report)
        } catch (error: AudioDecodeError) {
            _state.value = CheckState(pasted = _state.value.pasted, status = error.message.orEmpty())
        } catch (error: CheckError) {
            _state.value = CheckState(pasted = _state.value.pasted, status = error.message.orEmpty())
        } catch (_: Exception) {
            _state.value = CheckState(pasted = _state.value.pasted, status = "Проверка не удалась. Попробуйте другой файл.")
        } finally {
            samples.fill(0f)
            pieces.forEach { it.samples.fill(0f) }
            engine?.release()
        }
    }
}
