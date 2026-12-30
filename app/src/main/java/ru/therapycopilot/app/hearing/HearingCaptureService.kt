package ru.therapycopilot.app.hearing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import ru.therapycopilot.audio.AndroidInputTypes
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment
import ru.therapycopilot.speech.RoleClassifier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class HearingCaptureService : Service() {
    private var worker: Thread? = null
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var engine: SherpaEngine? = null
    private var selectedInputId: Int = -1
    private var selectedInputType: Int = AndroidInputTypes.BUILTIN_MIC
    private var selectedInputName: String = ""
    private var lastRouteNote: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        val mode = runCatching { CaptureMode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: "") }.getOrDefault(CaptureMode.LISTEN)
        val source = runCatching { MicSource.valueOf(intent?.getStringExtra(EXTRA_SOURCE) ?: "") }.getOrDefault(MicSource.VOICE_RECOGNITION)
        selectedInputId = intent?.getIntExtra(EXTRA_INPUT_ID, -1) ?: -1
        selectedInputType = intent?.getIntExtra(EXTRA_INPUT_TYPE, AndroidInputTypes.BUILTIN_MIC) ?: AndroidInputTypes.BUILTIN_MIC
        selectedInputName = intent?.getStringExtra(EXTRA_INPUT_NAME).orEmpty()
        startForeground(
            NOTIFICATION_ID,
            notification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        if (!running) {
            startCapture(mode, source, intent?.getBooleanExtra(EXTRA_KEEP_CONTEXT, false) == true)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun startCapture(mode: CaptureMode, source: MicSource, keepContext: Boolean) {
        val root = ModelStore(this).readyRoot()
        if (root == null) {
            HearingRuntime.update { it.copy(recording = false, error = "Модели слуха не готовы.", status = "Запись не начата.") }
            stopSelf()
            return
        }
        running = true
        if (keepContext) HearingRuntime.resumeLive(mode, source) else HearingRuntime.resetLive(mode, source)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "therapy:hearing")
            .also { it.acquire(50 * 60 * 1000L) }
        worker = thread(name = "hearing-capture") {
            var record: AudioRecord? = null
            try {
                val loaded = SherpaEngine(root)
                engine = loaded
                record = openRecorder(source)
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Микрофон не открылся")
                }
                record.startRecording()
                applyPreferredInput(record)
                HearingRuntime.update {
                    it.copy(status = "Идёт запись. Микрофон: ${InputPolicy.title(selectedInputName, selectedInputType)}. Можно погасить экран.")
                }
                liveLoop(loaded, record, mode, keepContext)
            } catch (error: Exception) {
                HearingRuntime.update {
                    it.copy(
                        recording = false,
                        speaking = false,
                        error = error.message ?: "Запись остановилась.",
                        status = "Запись остановлена.",
                    )
                }
            } finally {
                runCatching { record?.stop() }
                record?.release()
                engine?.release()
                engine = null
                running = false
                if (InputPolicy.wirelessBluetooth(selectedInputType)) {
                    WirelessMicRoute.release(getSystemService(AudioManager::class.java))
                }
                releaseWakeLock()
                HearingRuntime.update { current ->
                    current.copy(recording = false, speaking = false, status = if (current.recording) "Запись остановлена." else current.status)
                }
            }
        }
    }

    private fun liveLoop(engine: SherpaEngine, record: AudioRecord, mode: CaptureMode, keepContext: Boolean) {
        val live = LiveSpeech(this, engine, mode, keepContext)
        val channels = record.channelCount.coerceAtLeast(1)
        val buffer = ShortArray(512 * channels)
        var lastSpeaking = false
        var lastRouteCheck = 0L
        val started = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastRouteCheck > 1_500) {
                    applyPreferredInput(record)
                    lastRouteCheck = now
                }
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                val chunk = FloatArray(read / channels) { i ->
                    var sum = 0
                    for (channel in 0 until channels) sum += buffer[i * channels + channel]
                    (sum / channels) / 32768f
                }
                if (HearingRuntime.playbackActive) {
                    live.pause()
                    if (lastSpeaking) {
                        lastSpeaking = false
                        HearingRuntime.update { it.copy(speaking = false) }
                    }
                    continue
                }
                live.accept(chunk)
                chunk.fill(0f)
                if (mode != CaptureMode.ENROLL) {
                    val speakingNow = engine.vad.isSpeechDetected()
                    if (speakingNow != lastSpeaking) {
                        lastSpeaking = speakingNow
                        HearingRuntime.update { it.copy(speaking = speakingNow) }
                    }
                } else {
                    val progress = (live.speechSamples / 16_000f / 25f).coerceAtMost(1f)
                    HearingRuntime.update { it.copy(enrollmentProgress = progress) }
                    if (now - started >= 30_000L && live.speechSamples >= 20 * 16_000) break
                }
            }
        } finally {
            buffer.fill(0)
            live.finish()
        }
        if (mode == CaptureMode.ENROLL) {
            val audio = live.enrollAudio.toFloatArray()
            val print = (if (audio.size >= 16_000) engine.embedding(audio) else null) ?: RoleClassifier.average(live.enroll)
            audio.fill(0f)
            live.enrollAudio.clear()
            HearingRuntime.update {
                it.copy(
                    recording = false,
                    enrollmentEmbedding = print,
                    enrollmentProgress = 1f,
                    status = if (print == null) "Голоса мало для отпечатка. Прочитайте текст ещё раз." else "Отпечаток голоса готов.",
                )
            }
        }
    }

    private fun openRecorder(source: MicSource): AudioRecord {
        val wireless = InputPolicy.wirelessBluetooth(selectedInputType)
        val audioSource = when {
            wireless -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            source == MicSource.MIC -> MediaRecorder.AudioSource.MIC
            else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        val manager = getSystemService(AudioManager::class.java)
        if (wireless) {
            if (InputPolicy.earpieceMic(selectedInputName, selectedInputType, WirelessMicRoute.headsetNames(manager))) {
                throw IllegalStateException("Микрофон наушника не используется. Выберите отдельный беспроводной микрофон.")
            }
            if (!WirelessMicRoute.activate(manager, selectedInputName, selectedInputType)) {
                throw IllegalStateException("Беспроводной микрофон не открылся. Подключите его в настройках Bluetooth и выберите снова.")
            }
        } else {
            MediaRouteKeeper.keepMediaPlayback(manager)
        }
        val mono = buildRecorder(audioSource, AudioFormat.CHANNEL_IN_MONO)
        val record = if (mono.state == AudioRecord.STATE_INITIALIZED) {
            mono
        } else {
            mono.release()
            buildRecorder(audioSource, AudioFormat.CHANNEL_IN_STEREO)
        }
        applyPreferredInput(record)
        return record
    }

    private fun buildRecorder(audioSource: Int, channelMask: Int): AudioRecord {
        val min = AudioRecord.getMinBufferSize(16_000, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord(
            audioSource,
            16_000,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, 16_000 * 2 * 3),
        )
    }

    private fun applyPreferredInput(record: AudioRecord) {
        val manager = getSystemService(AudioManager::class.java)
        val wireless = InputPolicy.wirelessBluetooth(selectedInputType)
        if (!wireless) {
            MediaRouteKeeper.keepMediaPlayback(manager)
        }
        val headsetNames = WirelessMicRoute.headsetNames(manager)
        val inputs = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val chosen = inputs.firstOrNull {
            it.id == selectedInputId && InputPolicy.allowed(it.type) && !InputPolicy.earpieceMic(inputName(it), it.type, headsetNames)
        } ?: inputs.firstOrNull {
            InputPolicy.allowed(it.type) &&
                it.type == selectedInputType &&
                InputPolicy.sameName(inputName(it), selectedInputName) &&
                !InputPolicy.earpieceMic(inputName(it), it.type, headsetNames)
        }
        val fallback = chosen == null && InputPolicy.external(selectedInputType)
        val device = chosen ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (device != null) {
            record.preferredDevice = device
        }
        val routed = record.routedDevice
        val note = when {
            wireless && routed != null && routed.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                "Беспроводной микрофон ещё не отдаёт звук. Подождите пару секунд и говорите в него."
            !wireless && routed != null && InputPolicy.earpieceMic(inputName(routed), routed.type, headsetNames) ->
                "Телефон открыл микрофон наушника. Остановите запись и выберите микрофон телефона или отдельный беспроводной микрофон."
            fallback ->
                "Внешний микрофон отключился. Запись идёт с микрофона телефона."
            routed != null && device != null && routed.id != device.id && InputPolicy.allowed(routed.type) ->
                "Идёт запись. Микрофон: ${InputPolicy.title(inputName(routed), routed.type)}."
            else -> ""
        }
        if (note.isNotBlank() && note != lastRouteNote) {
            lastRouteNote = note
            HearingRuntime.update { it.copy(status = note) }
        }
    }

    private fun inputName(info: AudioDeviceInfo): String =
        info.productName?.toString()?.ifBlank { null } ?: InputPolicy.title("", info.type)

    private fun stopCapture() {
        running = false
        worker?.join(20_000)
        worker = null
        releaseWakeLock()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Запись слуха", NotificationManager.IMPORTANCE_LOW),
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Идёт учебная запись")
            .setContentText("Микрофон включён. Звук не сохраняется.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "ru.therapycopilot.app.STOP_HEARING"
        const val EXTRA_MODE = "mode"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_INPUT_ID = "input_id"
        const val EXTRA_INPUT_TYPE = "input_type"
        const val EXTRA_INPUT_NAME = "input_name"
        const val EXTRA_KEEP_CONTEXT = "keep_context"
        private const val CHANNEL_ID = "hearing"
        private const val NOTIFICATION_ID = 17
        private const val SILENCE_MS = 220
    }
}
