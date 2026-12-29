package ru.therapycopilot.app.hearing

import android.annotation.SuppressLint
import android.app.Application
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.audio.SoundCheckBuffer
import kotlin.concurrent.thread

enum class SoundCheckPhase { IDLE, RECORDING, PLAYING }

data class SoundCheckState(
    val phase: SoundCheckPhase = SoundCheckPhase.IDLE,
    val status: String = "Записи пока нет.",
    val secondsLeft: Int = 0,
    val hasAudio: Boolean = false,
    val details: String = "",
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

    private class CheckError(message: String) : Exception(message)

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
                val details = capture(current, buffer, source, input)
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
                playAndFinish(current, buffer)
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

    private fun capture(current: Job, buffer: SoundCheckBuffer, source: MicSource, input: InputDevice): String {
        val wireless = InputPolicy.wirelessBluetooth(input.type)
        val audioSource = when {
            wireless -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            source == MicSource.MIC -> MediaRecorder.AudioSource.MIC
            else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        var record: AudioRecord? = null
        val chunk = ShortArray(1024)
        try {
            if (wireless) {
                if (InputPolicy.earpieceMic(input.name, input.type, WirelessMicRoute.headsetNames(manager))) {
                    throw CheckError("Микрофон наушника не используется. Выберите отдельный беспроводной микрофон.")
                }
                if (!WirelessMicRoute.activate(manager, input.name, input.type)) {
                    throw CheckError("Беспроводной микрофон не открылся. Подключите его в настройках Bluetooth и выберите снова.")
                }
            } else {
                MediaRouteKeeper.keepMediaPlayback(manager)
            }
            val mono = buildRecorder(audioSource, AudioFormat.CHANNEL_IN_MONO)
            record = if (mono.state == AudioRecord.STATE_INITIALIZED) {
                mono
            } else {
                mono.release()
                buildRecorder(audioSource, AudioFormat.CHANNEL_IN_STEREO)
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) throw CheckError("Микрофон не открылся.")
            applyInput(record, input)
            record.startRecording()
            applyInput(record, input)
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw CheckError("Микрофон занят. Закройте другие приложения с микрофоном и попробуйте ещё раз.")
            }
            update(current) { it.copy(status = "Идёт запись. Говорите с рабочего расстояния.") }

            val channels = record.channelCount.coerceAtLeast(1)
            var routed: AudioDeviceInfo? = null
            var deviceRate: Int? = null
            var lastCheck = SystemClock.elapsedRealtime()
            var lastRead = lastCheck
            var shown = -1
            while (!current.cancelled && !buffer.full) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastCheck > 1_500) {
                    applyInput(record, input)
                    lastCheck = now
                    routed = record.routedDevice ?: routed
                    deviceRate = record.activeRecordingConfiguration?.format?.sampleRate ?: deviceRate
                }
                val read = record.read(chunk, 0, 512 * minOf(channels, 2), AudioRecord.READ_NON_BLOCKING)
                if (read < 0) throw CheckError("Микрофон перестал отдавать звук (код $read).")
                if (read == 0) {
                    if (now - lastRead > 5_000) throw CheckError("Микрофон не отдаёт звук.")
                    Thread.sleep(10)
                    continue
                }
                lastRead = now
                buffer.append(chunk, read, channels)
                val left = seconds(buffer.capacity - buffer.size)
                if (left != shown) {
                    shown = left
                    update(current) { it.copy(secondsLeft = left) }
                }
            }
            routed = record.routedDevice ?: routed
            deviceRate = record.activeRecordingConfiguration?.format?.sampleRate ?: deviceRate
            val sourceName = if (wireless) "VOICE_COMMUNICATION" else source.titleRu
            val mic = routed?.let { InputPolicy.title(name(it), it.type) } ?: "телефон не сообщил"
            val level = buffer.level()
            val loudness = if (level.peakDb == null) {
                "В записи полная тишина: микрофон отдал нули."
            } else {
                "Громкость: пик ${"%.0f".format(level.peakDb)} дБ, средняя ${"%.0f".format(level.averageDb)} дБ от максимума." +
                    if (level.clipped > 0) " Есть перегрузка." else ""
            }
            val hardware = deviceRate?.let { "\nСам микрофон работает на $it Гц." }.orEmpty()
            return "Источник: $sourceName\nМикрофон: $mic\nФормат: ${record.sampleRate} Гц, 16 бит, " +
                (if (channels == 1) "моно" else "стерео, сведено в моно") + hardware + "\n" + loudness
        } finally {
            chunk.fill(0)
            runCatching { record?.stop() }
            record?.release()
            if (wireless) WirelessMicRoute.release(manager)
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildRecorder(audioSource: Int, channelMask: Int): AudioRecord {
        val rate = SoundCheckBuffer.SAMPLE_RATE
        val min = AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord(audioSource, rate, channelMask, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate * 2 * 3))
    }

    private fun applyInput(record: AudioRecord, input: InputDevice) {
        if (!InputPolicy.wirelessBluetooth(input.type)) MediaRouteKeeper.keepMediaPlayback(manager)
        val headsets = WirelessMicRoute.headsetNames(manager)
        val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val usable = inputs.filter { InputPolicy.allowed(it.type) && !InputPolicy.earpieceMic(name(it), it.type, headsets) }
        val device = usable.firstOrNull { it.id == input.id }
            ?: usable.firstOrNull { it.type == input.type && InputPolicy.sameName(name(it), input.name) }
            ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (device != null) record.preferredDevice = device
    }

    private fun playAndFinish(current: Job, buffer: SoundCheckBuffer) {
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
        finish(current, if (current.cancelled) "Воспроизведение остановлено." else "Запись проиграна. Её можно проиграть ещё раз.")
    }

    private fun seconds(samples: Int): Int = (samples + SoundCheckBuffer.SAMPLE_RATE - 1) / SoundCheckBuffer.SAMPLE_RATE

    private fun name(info: AudioDeviceInfo): String =
        info.productName?.toString()?.ifBlank { null } ?: InputPolicy.title("", info.type)
}
