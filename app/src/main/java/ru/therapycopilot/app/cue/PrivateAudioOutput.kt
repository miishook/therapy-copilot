package ru.therapycopilot.app.cue

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import ru.therapycopilot.app.hearing.MediaRouteKeeper
import ru.therapycopilot.audio.AndroidOutputTypes
import ru.therapycopilot.audio.FocusPolicy
import ru.therapycopilot.audio.OutputDevice
import ru.therapycopilot.audio.OutputKind
import ru.therapycopilot.audio.OutputPolicy
import ru.therapycopilot.audio.PcmPlayback
import ru.therapycopilot.audio.RouteDecision
import ru.therapycopilot.speech.PcmAudio
import java.util.concurrent.atomic.AtomicBoolean

enum class PlayOutcome {
    PLAYED,
    SCREEN_ONLY,
    STOPPED,
}

data class PlayResult(
    val outcome: PlayOutcome,
    val message: String = "",
)

class PrivateAudioOutput(
    context: Context,
    private val onRouteLost: () -> Unit,
    private val onDevicesChanged: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val cancelled = AtomicBoolean(false)
    private val playing = AtomicBoolean(false)
    @Volatile private var track: AudioTrack? = null
    @Volatile var confirmed: OutputDevice? = null
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            onDevicesChanged()
            mainHandler.postDelayed({ onDevicesChanged() }, 400)
            mainHandler.postDelayed({ onDevicesChanged() }, 1_200)
            mainHandler.postDelayed({ onDevicesChanged() }, 2_500)
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            onDevicesChanged()
            mainHandler.postDelayed({ onDevicesChanged() }, 800)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val current = confirmed
            onDevicesChanged()
            if (current != null && removedDevices.any { removed ->
                    removed.id == current.id || sameOutput(removed, current)
                }
            ) {
                mainHandler.postDelayed({
                    if (confirmed?.id == current.id && findOutput(current) == null) {
                        stopAndClear()
                        confirmed = null
                        onRouteLost()
                    } else {
                        onDevicesChanged()
                    }
                }, 700)
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (FocusPolicy.interruptsCue(change)) {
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
        keepMediaRoute()
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        val filter = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(bluetoothReceiver, filter)
        }
    }

    fun keepMediaRoute() {
        MediaRouteKeeper.keepMediaPlayback(audioManager)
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

    fun play(audio: PcmAudio, shouldCancel: () -> Boolean, onAudible: () -> Unit = {}): PlayResult {
        val target = confirmed ?: return PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(null))
        if (!OutputPolicy.allowed(target.type)) {
            return PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(target.type))
        }
        val device = findOutput(target)
            ?: return PlayResult(
                PlayOutcome.SCREEN_ONLY,
                "Выбранный наушник больше не виден. Подключите его и выберите снова.",
            )
        if (audio.sampleRate <= 0 || audio.samples.isEmpty()) {
            return PlayResult(PlayOutcome.SCREEN_ONLY, "Голос не собрал звук. Подсказка осталась на экране.")
        }
        cancelled.set(false)
        playing.set(true)
        keepMediaRoute()
        val focus = audioManager.requestAudioFocus(focusRequest)
        if (focus != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playing.set(false)
            return PlayResult(PlayOutcome.SCREEN_ONLY, "Телефон не отдал звук приложению. Голос выключен.")
        }
        val prepared = PcmPlayback.prepare(audio.samples, audio.sampleRate)
        val created = buildTrack(prepared.sampleRate)
        track = created
        return try {
            if (!created.setPreferredDevice(device)) {
                stopTrack(created)
                return PlayResult(PlayOutcome.SCREEN_ONLY, "Телефон не принял выбранный наушник. Голос выключен.")
            }
            created.play()
            val written = IntArray(1)
            val waiting = awaitHeadset(created, target, prepared.sampleRate, shouldCancel, written)
            if (waiting != null) return waiting
            val pcm = toShorts(prepared.samples)
            var offset = 0
            var started = false
            var unknownRoute = 0
            while (offset < pcm.size) {
                if (cancelled.get() || shouldCancel()) {
                    stopTrack(created)
                    return PlayResult(PlayOutcome.STOPPED, "Озвучка остановлена. Пропущенная метка не повторяется.")
                }
                val routed = created.routedDevice
                if (routed == null) {
                    unknownRoute += 1
                    if (unknownRoute >= 6) {
                        stopTrack(created)
                        return PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(null))
                    }
                } else if (!routeOk(created, target)) {
                    stopTrack(created)
                    return PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(routed.type))
                } else {
                    unknownRoute = 0
                }
                val wrote = created.write(pcm, offset, minOf(4_800, pcm.size - offset))
                if (wrote <= 0) {
                    stopTrack(created)
                    return PlayResult(PlayOutcome.STOPPED, "Озвучка остановилась. Пропущенная метка не повторяется.")
                }
                offset += wrote
                written[0] += wrote
                if (!started) {
                    started = true
                    onAudible()
                }
            }
            if (started) drain(created, written[0], prepared.sampleRate)
            if (started) PlayResult(PlayOutcome.PLAYED) else PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(null))
        } catch (_: Exception) {
            stopTrack(created)
            PlayResult(PlayOutcome.SCREEN_ONLY, "Проверка звука не удалась. Приложение осталось открытым, голос выключен.")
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
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { appContext.unregisterReceiver(bluetoothReceiver) }
    }

    private fun awaitHeadset(
        track: AudioTrack,
        target: OutputDevice,
        sampleRate: Int,
        shouldCancel: () -> Boolean,
        written: IntArray,
    ): PlayResult? {
        val started = SystemClock.elapsedRealtime()
        var nudged = false
        while (true) {
            if (cancelled.get() || shouldCancel()) {
                stopTrack(track)
                return PlayResult(PlayOutcome.STOPPED, "Озвучка остановлена.")
            }
            val routed = track.routedDevice
            val decision = OutputPolicy.observeRoute(
                confirmedId = target.id,
                confirmedType = target.type,
                actualId = routed?.id,
                actualType = routed?.type,
                elapsedMs = SystemClock.elapsedRealtime() - started,
                confirmedName = target.name,
                actualName = routed?.let { outputName(it) },
            )
            when (decision) {
                RouteDecision.MATCH -> return null
                RouteDecision.REJECT -> {
                    stopTrack(track)
                    return PlayResult(PlayOutcome.SCREEN_ONLY, OutputPolicy.routeFailure(routed?.type))
                }
                RouteDecision.WAIT -> {
                    if (!nudged && SystemClock.elapsedRealtime() - started > 400) {
                        val fresh = findOutput(target)
                        if (fresh != null) track.setPreferredDevice(fresh)
                        nudged = true
                    }
                    val wrote = writeSilence(track, sampleRate, 40)
                    if (wrote > 0) written[0] += wrote else Thread.sleep(30)
                }
            }
        }
    }

    private fun routeOk(track: AudioTrack, target: OutputDevice): Boolean {
        val routed = track.routedDevice ?: return false
        return OutputPolicy.routeMatches(
            target.id,
            target.type,
            routed.id,
            routed.type,
            target.name,
            outputName(routed),
        )
    }

    fun findOutput(target: OutputDevice): AudioDeviceInfo? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.firstOrNull { it.id == target.id && OutputPolicy.allowed(it.type) }
            ?: outputs.firstOrNull { OutputPolicy.allowed(it.type) && it.type == target.type && outputName(it) == target.name }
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
            .setBufferSizeInBytes(maxOf(min * 2, sampleRate * 4))
            .build()
    }

    private fun drain(track: AudioTrack, writtenFrames: Int, sampleRate: Int) {
        if (sampleRate <= 0 || writtenFrames <= 0) {
            runCatching { track.stop() }
            return
        }
        val playMs = writtenFrames * 1000L / sampleRate + 600L
        val deadline = SystemClock.elapsedRealtime() + playMs.coerceAtMost(12_000L)
        while (!cancelled.get() && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(20)
        }
        runCatching { track.stop() }
    }

    private fun writeSilence(track: AudioTrack, sampleRate: Int, durationMs: Int): Int {
        val frames = sampleRate * durationMs / 1000
        if (frames <= 0) return 0
        val silence = ShortArray(frames)
        var offset = 0
        var wroteTotal = 0
        while (offset < silence.size) {
            val wrote = track.write(silence, offset, minOf(512, silence.size - offset))
            if (wrote <= 0) return wroteTotal
            offset += wrote
            wroteTotal += wrote
        }
        return wroteTotal
    }

    private fun stopTrack(track: AudioTrack) {
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
    }

    private fun attributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

    private fun sameOutput(info: AudioDeviceInfo, target: OutputDevice): Boolean =
        OutputPolicy.allowed(info.type) && info.type == target.type && outputName(info) == target.name

    private fun outputName(info: AudioDeviceInfo): String =
        runCatching { info.productName?.toString()?.ifBlank { null } }.getOrNull() ?: kindTitle(info.type)

    private fun AudioDeviceInfo.toOutput(): OutputDevice {
        return OutputDevice(id, type, outputName(this), OutputPolicy.kindOf(type))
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
