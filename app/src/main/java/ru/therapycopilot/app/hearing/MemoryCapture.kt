package ru.therapycopilot.app.hearing

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.audio.SoundCheckBuffer

class CheckError(message: String) : Exception(message)

/** Records into memory with the same settings as live capture. */
class MemoryCapture(private val manager: AudioManager) {
    fun capture(
        buffer: SoundCheckBuffer,
        source: MicSource,
        input: InputDevice,
        cancelled: () -> Boolean,
        progress: (String?, Int?) -> Unit,
    ): String {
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
            progress("Идёт запись. Говорите с рабочего расстояния.", null)

            val channels = record.channelCount.coerceAtLeast(1)
            var routed: AudioDeviceInfo? = null
            var deviceRate: Int? = null
            var lastCheck = SystemClock.elapsedRealtime()
            var lastRead = lastCheck
            var shown = -1
            while (!cancelled() && !buffer.full) {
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
                    progress(null, left)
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

    private fun seconds(samples: Int): Int = (samples + SoundCheckBuffer.SAMPLE_RATE - 1) / SoundCheckBuffer.SAMPLE_RATE

    private fun name(info: AudioDeviceInfo): String =
        info.productName?.toString()?.ifBlank { null } ?: InputPolicy.title("", info.type)
}
