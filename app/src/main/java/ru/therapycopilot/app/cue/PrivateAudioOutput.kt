package ru.therapycopilot.app.cue

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import ru.therapycopilot.audio.AndroidOutputTypes
import ru.therapycopilot.audio.OutputDevice
import ru.therapycopilot.audio.OutputKind
import ru.therapycopilot.audio.OutputPolicy
import ru.therapycopilot.speech.PcmAudio
import java.util.concurrent.atomic.AtomicBoolean

enum class PlayOutcome {
    PLAYED,
    SCREEN_ONLY,
    STOPPED,
}

class PrivateAudioOutput(
    context: Context,
    private val onRouteLost: () -> Unit,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val cancelled = AtomicBoolean(false)
    private val playing = AtomicBoolean(false)
    @Volatile private var track: AudioTrack? = null
    @Volatile var confirmed: OutputDevice? = null
        private set

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val current = confirmed ?: return
            if (removedDevices.any { it.id == current.id }) {
                stopAndClear()
                confirmed = null
                onRouteLost()
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) {
            stopAndClear()
            confirmed = null
            onRouteLost()
        }
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes())
        .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
        .build()

    init {
        audioManager.mode = AudioManager.MODE_NORMAL
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
    }

    fun listHeadsets(): List<OutputDevice> =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { it.toOutput() }
            .filter { it.kind == OutputKind.HEADSET }

    fun listRejected(): List<OutputDevice> =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { it.toOutput() }
            .filter { it.kind != OutputKind.HEADSET }

    fun select(device: OutputDevice) {
        stopAndClear()
        confirmed = if (OutputPolicy.allowed(device.type)) device else null
    }

    fun clearConfirmation() {
        stopAndClear()
        confirmed = null
    }

    fun play(audio: PcmAudio, shouldCancel: () -> Boolean): PlayOutcome {
        val target = confirmed ?: return PlayOutcome.SCREEN_ONLY
        if (!OutputPolicy.allowed(target.type)) return PlayOutcome.SCREEN_ONLY
        val device = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == target.id }
            ?: return PlayOutcome.SCREEN_ONLY
        if (audio.sampleRate <= 0 || audio.samples.isEmpty()) return PlayOutcome.SCREEN_ONLY
        cancelled.set(false)
        playing.set(true)
        val focus = audioManager.requestAudioFocus(focusRequest)
        if (focus != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playing.set(false)
            return PlayOutcome.SCREEN_ONLY
        }
        val created = buildTrack(audio.sampleRate)
        track = created
        return try {
            created.preferredDevice = device
            created.play()
            writeSilence(created, audio.sampleRate, 180)
            if (!routeOk(created, target) || cancelled.get() || shouldCancel()) {
                stopTrack(created)
                return if (cancelled.get() || shouldCancel()) PlayOutcome.STOPPED else PlayOutcome.SCREEN_ONLY
            }
            val pcm = toShorts(audio.samples)
            var offset = 0
            var started = false
            while (offset < pcm.size) {
                if (cancelled.get() || shouldCancel() || !routeOk(created, target)) {
                    stopTrack(created)
                    return if (!routeOk(created, target)) PlayOutcome.SCREEN_ONLY else PlayOutcome.STOPPED
                }
                val wrote = created.write(pcm, offset, minOf(512, pcm.size - offset))
                if (wrote <= 0) {
                    stopTrack(created)
                    return PlayOutcome.STOPPED
                }
                offset += wrote
                started = true
            }
            created.stop()
            if (started) PlayOutcome.PLAYED else PlayOutcome.SCREEN_ONLY
        } catch (_: Exception) {
            stopTrack(created)
            PlayOutcome.SCREEN_ONLY
        } finally {
            created.release()
            if (track === created) track = null
            playing.set(false)
            audioManager.abandonAudioFocusRequest(focusRequest)
            pcmClear(audio)
        }
    }

    fun stopAndClear() {
        cancelled.set(true)
        track?.let { stopTrack(it) }
    }

    fun release() {
        stopAndClear()
        confirmed = null
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun routeOk(track: AudioTrack, target: OutputDevice): Boolean {
        val routed = track.routedDevice ?: return false
        return OutputPolicy.routeMatches(target.id, target.type, routed.id, routed.type)
    }

    private fun buildTrack(sampleRate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        return AudioTrack.Builder()
            .setAudioAttributes(attributes())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, sampleRate))
            .build()
    }

    private fun writeSilence(track: AudioTrack, sampleRate: Int, durationMs: Int) {
        val frames = sampleRate * durationMs / 1000
        val silence = ShortArray(frames)
        var offset = 0
        while (offset < silence.size) {
            val wrote = track.write(silence, offset, minOf(512, silence.size - offset))
            if (wrote <= 0) break
            offset += wrote
        }
    }

    private fun stopTrack(track: AudioTrack) {
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
    }

    private fun attributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun AudioDeviceInfo.toOutput(): OutputDevice {
        val label = productName?.toString()?.ifBlank { null } ?: kindTitle(type)
        return OutputDevice(id, type, label, OutputPolicy.kindOf(type))
    }

    private fun kindTitle(type: Int): String = when (OutputPolicy.kindOf(type)) {
        OutputKind.HEADSET -> "Наушник"
        OutputKind.SPEAKER -> "Динамик"
        OutputKind.CAR -> "Автомобиль"
        OutputKind.UNKNOWN -> "Неизвестный выход"
    }

    private fun toShorts(samples: FloatArray): ShortArray {
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val clipped = samples[i].coerceIn(-1f, 1f)
            out[i] = (clipped * 32767f).toInt().toShort()
        }
        return out
    }

    private fun pcmClear(audio: PcmAudio) {
        audio.samples.fill(0f)
    }

    companion object {
        fun isHeadsetType(type: Int): Boolean = OutputPolicy.allowed(type)

        fun rejectedReason(type: Int): String = when (OutputPolicy.kindOf(type)) {
            OutputKind.SPEAKER -> "колонка или динамик"
            OutputKind.CAR -> "автомобиль"
            OutputKind.UNKNOWN -> "неизвестный выход"
            OutputKind.HEADSET -> "наушник"
        }

        @Suppress("unused")
        private val keepScoVisible = AndroidOutputTypes.BLUETOOTH_SCO
    }
}
