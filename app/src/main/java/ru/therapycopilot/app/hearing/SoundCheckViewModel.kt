package ru.therapycopilot.app.hearing

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.SoundCheckBuffer
import kotlin.concurrent.thread

enum class SoundCheckPhase { IDLE, RECORDING, PLAYING, RECOGNIZING }

data class SoundCheckState(
    val phase: SoundCheckPhase = SoundCheckPhase.IDLE,
    val status: String = "Записи пока нет.",
    val secondsLeft: Int = 0,
    val hasAudio: Boolean = false,
    val details: String = "",
    val transcript: String = "",
)

/** Records 20 seconds the same way live capture does and plays them back. Audio stays in memory. */
class SoundCheckViewModel(application: Application) : AndroidViewModel(application) {
    private val manager = application.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(SoundCheckState())
    val state: StateFlow<SoundCheckState> = _state

    private val lock = Any()
    private var job: Job? = null
    private var worker: Thread? = null
    private var audio: SoundCheckBuffer? = null

    private class Job {
        @Volatile var cancelled = false
        @Volatile var discard = false
    }

    fun showMessage(message: String) {
        synchronized(lock) {
            if (job == null) _state.value = _state.value.copy(status = message)
        }
    }

    fun record(source: MicSource, input: InputDevice?) {
        if (HearingRuntime.snapshot().recording) {
            showMessage("Сейчас идёт запись слуха. Сначала остановите её.")
            return
        }
        if (input == null) {
            showMessage("Микрофон не найден. Обновите список микрофонов.")
            return
        }
        launch(SoundCheckState(SoundCheckPhase.RECORDING, "Открываю микрофон…", SoundCheckBuffer.SECONDS), keepAudio = false) { current ->
            val buffer = SoundCheckBuffer()
            try {
                val details = MemoryCapture(manager).capture(buffer, source, input, { current.cancelled }) { status, left ->
                    update(current) { it.copy(status = status ?: it.status, secondsLeft = left ?: it.secondsLeft) }
                }
                synchronized(lock) {
                    if (current.discard) return@launch
                    if (buffer.size == 0) {
                        finish(current, "Запись отменена.")
                        return@launch
                    }
                    audio = buffer
                    _state.value = _state.value.copy(hasAudio = true, details = details)
                    if (current.cancelled) {
                        finish(current, "Запись остановлена. Её можно проиграть.")
                        return@launch
                    }
                    _state.value = _state.value.copy(
                        phase = SoundCheckPhase.PLAYING,
                        status = "Проигрываю запись.",
                        secondsLeft = seconds(buffer.size),
                    )
                }
                playAndFinish(current, buffer, recognizeAfter = ru.therapycopilot.app.BuildConfig.LAB)
            } finally {
                synchronized(lock) { if (audio !== buffer) buffer.clear() }
            }
        }
    }

    fun play() {
        if (HearingRuntime.snapshot().recording) {
            showMessage("Сейчас идёт запись слуха. Сначала остановите её.")
            return
        }
        synchronized(lock) {
            val buffer = audio ?: return
            val next = _state.value.copy(phase = SoundCheckPhase.PLAYING, status = "Проигрываю запись.", secondsLeft = seconds(buffer.size))
            launch(next, keepAudio = true) { current -> playAndFinish(current, buffer) }
        }
    }

    fun stop() {
        synchronized(lock) { job?.cancelled = true }
    }

    fun clear() {
        synchronized(lock) {
            job?.let {
                it.discard = true
                it.cancelled = true
            }
            job = null
            audio?.clear()
            audio = null
            _state.value = SoundCheckState()
        }
    }

    override fun onCleared() {
        clear()
    }

    private fun launch(initial: SoundCheckState, keepAudio: Boolean, body: (Job) -> Unit) {
        synchronized(lock) {
            if (job != null) return
            if (!keepAudio) {
                audio?.clear()
                audio = null
            }
            val current = Job()
            job = current
            _state.value = initial
            val previous = worker
            worker = thread(name = "sound-check") {
                previous?.join()
                try {
                    if (!current.discard) body(current)
                } catch (error: CheckError) {
                    finish(current, error.message.orEmpty())
                } catch (_: Exception) {
                    finish(current, "Не удалось записать или проиграть звук. Попробуйте ещё раз.")
                }
            }
        }
    }

    private fun update(current: Job, block: (SoundCheckState) -> SoundCheckState) {
        synchronized(lock) { if (job === current) _state.value = block(_state.value) }
    }

    private fun finish(current: Job, status: String) {
        synchronized(lock) {
            if (job !== current) return
            job = null
            _state.value = _state.value.copy(phase = SoundCheckPhase.IDLE, status = status, secondsLeft = 0)
        }
    }

    /** Lab: after playback the recording goes through the same recognizer as live speech. */
    private fun recognize(current: Job, buffer: SoundCheckBuffer) {
        update(current) { it.copy(phase = SoundCheckPhase.RECOGNIZING, status = "Распознаю запись…", secondsLeft = 0) }
        val app = getApplication<Application>()
        val root = ModelStore(app).readyRoot()
        if (root == null) {
            finish(current, "Запись проиграна. Модели слуха не готовы, поэтому текст не распознан.")
            return
        }
        val engine = SherpaEngine(root)
        var pieces = emptyList<ru.therapycopilot.speech.SpeechPiece>()
        try {
            pieces = SpeechModule.cut(engine, buffer, bySpeaker = false)
            val recognizer = SpeechModule.recognizer(app, engine)
            val lines = ArrayList<String>()
            var tokens = 0
            for (piece in pieces) {
                if (current.cancelled) break
                val started = SystemClock.elapsedRealtime()
                val result = recognizer.recognize(piece.samples) { current.cancelled }
                if (current.cancelled) break
                tokens += result.tokens ?: 0
                lines += result.text.ifBlank { "…" } + "\n" + SpeechModule.note(SystemClock.elapsedRealtime() - started, result.tokens, result.fallback)
                update(current) { it.copy(transcript = lines.joinToString("\n\n") + "\n\nТокены: $tokens") }
            }
            if (pieces.isEmpty()) update(current) { it.copy(transcript = "Речи не найдено.") }
            finish(current, if (current.cancelled) "Распознавание остановлено." else "Запись проиграна и распознана.")
        } finally {
            pieces.forEach { it.samples.fill(0f) }
            engine.release()
        }
    }

    private fun playAndFinish(current: Job, buffer: SoundCheckBuffer, recognizeAfter: Boolean = false) {
        val rate = SoundCheckBuffer.SAMPLE_RATE
        MediaRouteKeeper.keepMediaPlayback(manager)
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, rate))
            .build()
        try {
            track.play()
            // A short lead-in and tail keep Bluetooth output from cutting the edges.
            val silence = ShortArray(rate / 2)
            track.write(silence, 0, rate / 4)
            val total = buffer.size
            val started = SystemClock.elapsedRealtime()
            var offset = 0
            var shown = -1
            while (offset < total && !current.cancelled) {
                val wrote = track.write(buffer.samples, offset, minOf(1024, total - offset))
                if (wrote <= 0) throw CheckError("Воспроизведение остановилось (код $wrote).")
                offset += wrote
                val left = seconds(total - offset)
                if (left != shown) {
                    shown = left
                    update(current) { it.copy(secondsLeft = left) }
                }
            }
            if (!current.cancelled) {
                track.write(silence, 0, silence.size)
                val deadline = started + total * 1000L / rate + 1_000L
                while (!current.cancelled && SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
            }
        } finally {
            runCatching { track.pause() }
            runCatching { track.flush() }
            track.release()
        }
        if (recognizeAfter && !current.cancelled) return recognize(current, buffer)
        finish(current, if (current.cancelled) "Воспроизведение остановлено." else "Запись проиграна. Её можно проиграть ещё раз.")
    }

    private fun seconds(samples: Int): Int = (samples + SoundCheckBuffer.SAMPLE_RATE - 1) / SoundCheckBuffer.SAMPLE_RATE

}
