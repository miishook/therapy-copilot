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
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import ru.therapycopilot.audio.AndroidInputTypes
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.SessionJournal
import ru.therapycopilot.speech.SessionPortion
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/** Records a session to encrypted portions. Recognition is not started here. */
class SessionCaptureService : Service() {
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var pausedReason: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var selectedInputId = -1
    private var selectedInputType = AndroidInputTypes.BUILTIN_MIC
    private var selectedInputName = ""
    private var modeListener: AudioManager.OnModeChangedListener? = null
    @Volatile private var userStop = false
    @Volatile private var userPaused = false
    private var captureGeneration = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            userStop = true
            userPaused = false
            stopCapture(finish = true)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE) {
            userPaused = true
            pausedReason = "пауза"
            StreamAudioBus.active = false
            GigaamLiveBus.active = false
            publish(SessionFiles(this), "Запись приостановлена.")
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CONTINUE) {
            userPaused = false
            val engine = RecognitionSettings(this).engine()
            StreamAudioBus.active = false
            GigaamLiveBus.active = engine == RecognitionEngine.GIGAAM
            publish(SessionFiles(this), "Идёт запись сессии. Можно погасить экран.")
            return START_NOT_STICKY
        }
        selectedInputId = intent?.getIntExtra(EXTRA_INPUT_ID, -1) ?: -1
        selectedInputType = intent?.getIntExtra(EXTRA_INPUT_TYPE, AndroidInputTypes.BUILTIN_MIC) ?: AndroidInputTypes.BUILTIN_MIC
        selectedInputName = intent?.getStringExtra(EXTRA_INPUT_NAME).orEmpty()
        val resume = intent?.getBooleanExtra(EXTRA_RESUME, false) == true
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (!running) startCapture(resume)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture(finish = false)
        super.onDestroy()
    }

    private fun startCapture(resume: Boolean) {
        val files = SessionFiles(this)
        val battery = battery()
        if (resume) {
            files.reopen()
            files.addGap("продолжение после остановки")
        } else {
            files.start(battery)
        }
        val bound = SessionFiles(this, SessionFiles(this).id())
        running = true
        userStop = false
        pausedReason = null
        val engine = RecognitionSettings(this).engine()
        StreamAudioBus.reset()
        StreamAudioBus.active = false
        GigaamLiveBus.reset(bound.snapshot()?.samples ?: 0L)
        GigaamLiveBus.active = engine == RecognitionEngine.GIGAAM
        captureGeneration = GigaamLiveBus.generation
        watchCalls()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "therapy:session")
            .also { it.acquire(100 * 60 * 1000L) }
        publish(bound, "Идёт запись сессии. Можно погасить экран.")
        stopService(Intent(this, TranscriptService::class.java))
        ContextCompat.startForegroundService(this, Intent(this, TranscriptService::class.java))
        worker = thread(name = "session-capture") { loop(bound) }
    }

    private fun loop(files: SessionFiles) {
        val pending = ByteArrayOutputStream()
        var silentTail = 0
        var record: AudioRecord? = null
        var stored = files.snapshot()?.samples ?: 0L
        var lastPublishSecond = -1L
        try {
            while (running) {
                if (stored >= SessionJournal.MAX_SAMPLES) break
                if (userPaused) {
                    if (pausedReason != "пауза") {
                        stored += flush(files, pending)
                        pausedReason = "пауза"
                        record = close(record)
                        publish(files, "Запись приостановлена.")
                    }
                    Thread.sleep(200)
                    continue
                }
                val reason = pauseReason(record)
                if (reason != null) {
                    if (pausedReason == null) {
                        stored += flush(files, pending)
                        files.addGap(reason)
                        pausedReason = reason
                        publish(files, "Пауза: $reason.")
                    }
                    record = close(record)
                    Thread.sleep(400)
                    continue
                }
                if (pausedReason != null) {
                    pausedReason = null
                    publish(files, "Запись продолжается.")
                }
                if (record == null) {
                    record = openRecorder()
                    if (record.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Микрофон не открылся")
                    record.startRecording()
                }
                val buffer = ShortArray(512)
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    pausedReason = null
                    files.addGap("микрофон пропал")
                    record = close(record)
                    publish(files, "Пауза: микрофон пропал.")
                    continue
                }
                if (read == 0) continue
                val room = SessionJournal.room(stored + pending.size() / 2)
                val take = minOf(read, room)
                var energy = 0.0
                for (i in 0 until take) {
                    val value = buffer[i].toInt()
                    energy += value.toDouble() * value
                    pending.write(value and 0xff)
                    pending.write(value shr 8)
                }
                val rms = if (take == 0) 0.0 else kotlin.math.sqrt(energy / take)
                silentTail = if (SessionPortion.quiet(rms)) silentTail + take else 0
                val live = ByteArray(take * 2)
                for (i in 0 until take) {
                    val value = buffer[i].toInt()
                    live[i * 2] = (value and 0xff).toByte()
                    live[i * 2 + 1] = (value shr 8).toByte()
                }
                StreamAudioBus.offer(live)
                GigaamLiveBus.offer(live, rms)
                SessionRuntime.update { it.copy(level = (rms / 8_000.0).toFloat().coerceIn(0f, 1f)) }
                live.fill(0)
                buffer.fill(0)
                if (SessionPortion.shouldFlush(pending.size() / 2, silentTail)) {
                    stored += flushPortion(files, pending, keepTail = silentTail < SessionPortion.SILENCE_SAMPLES)
                    silentTail = 0
                }
                val captured = stored + pending.size() / 2
                val previous = SessionRuntime.state.value.capturedSamples
                SessionRuntime.update {
                    it.copy(
                        capturedSamples = captured,
                        seconds = (captured / 16_000L).toInt(),
                        level = (rms / 8_000.0).toFloat().coerceIn(0f, 1f),
                        recording = true,
                    )
                }
                if (previous / 16_000L != captured / 16_000L && captured / 16_000L != lastPublishSecond) {
                    lastPublishSecond = captured / 16_000L
                    publish(files, SessionRuntime.state.value.status.ifBlank { "Идёт запись сессии." })
                }
                if (take < read || stored + pending.size() / 2 >= SessionJournal.MAX_SAMPLES) break
            }
            stored += flush(files, pending)
            if (stored >= SessionJournal.MAX_SAMPLES) userStop = true
            if (userStop) files.finish(battery())
            publish(files, if (userStop) "Запись сессии сохранена." else "Запись прервана. Её можно продолжить.")
        } catch (error: Exception) {
            flush(files, pending)
            publish(files, error.message ?: "Запись остановилась.")
        } finally {
            close(record)
            pending.reset()
            StreamAudioBus.active = false
            if (GigaamLiveBus.generation == captureGeneration) {
                GigaamLiveBus.active = false
                GigaamLiveBus.ended = true
            }
            running = false
            SessionRuntime.update { it.copy(recording = false, paused = false) }
        }
    }

    private fun pauseReason(record: AudioRecord?): String? {
        val mode = getSystemService(AudioManager::class.java).mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE) {
            return "звонок"
        }
        if (InputPolicy.external(selectedInputType)) {
            val present = getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                .any { it.id == selectedInputId }
            if (!present) return "микрофон пропал"
        }
        if (record != null && record.recordingState != AudioRecord.RECORDSTATE_RECORDING) return "микрофон пропал"
        return null
    }

    private fun flush(files: SessionFiles, pending: ByteArrayOutputStream): Long {
        return flushPortion(files, pending, keepTail = false)
    }

    private fun flushPortion(files: SessionFiles, pending: ByteArrayOutputStream, keepTail: Boolean): Long {
        if (pending.size() < 2) return 0
        val pcm = pending.toByteArray()
        pending.reset()
        val samples = ShortArray(pcm.size / 2) { index ->
            val lo = pcm[index * 2].toInt() and 0xff
            val hi = pcm[index * 2 + 1].toInt()
            var value = (hi shl 8) or lo
            if (value > 32767) value -= 65536
            value.toShort()
        }
        val cut = if (keepTail) SessionPortion.cutAt(samples) else samples.size
        val saved = ByteArray(cut * 2)
        for (i in 0 until cut) {
            val value = samples[i].toInt()
            saved[i * 2] = (value and 0xff).toByte()
            saved[i * 2 + 1] = (value shr 8).toByte()
        }
        for (i in cut until samples.size) {
            val value = samples[i].toInt()
            pending.write(value and 0xff)
            pending.write(value shr 8)
        }
        samples.fill(0)
        pcm.fill(0)
        files.appendChunk(saved)
        saved.fill(0)
        if (RecognitionSettings(this).engine() != RecognitionEngine.GIGAAM) {
            ContextCompat.startForegroundService(this, Intent(this, TranscriptService::class.java))
        }
        return cut.toLong()
    }

    private fun publish(files: SessionFiles, status: String) {
        val snap = files.snapshot()
        SessionRuntime.update {
            it.copy(
                recording = running,
                paused = pausedReason != null,
                status = status,
                seconds = ((snap?.samples ?: 0L) / 16_000L).toInt(),
                bytes = files.bytes(),
                battery = battery(),
                gaps = snap?.gaps?.size ?: 0,
                restored = snap?.open == true && !running,
            )
        }
    }

    private fun battery(): Int? {
        val manager = getSystemService(BatteryManager::class.java)
        val value = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return value.takeIf { it in 0..100 }
    }

    private fun watchCalls() {
        val manager = getSystemService(AudioManager::class.java)
        val listener = AudioManager.OnModeChangedListener { }
        modeListener = listener
        manager.addOnModeChangedListener(mainExecutor, listener)
    }

    private fun openRecorder(): AudioRecord {
        val manager = getSystemService(AudioManager::class.java)
        MediaRouteKeeper.keepMediaPlayback(manager)
        val min = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            16_000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, 16_000 * 2),
        )
        val device = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == selectedInputId }
            ?: manager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (device != null) record.preferredDevice = device
        return record
    }

    private fun close(record: AudioRecord?): AudioRecord? {
        runCatching { record?.stop() }
        record?.release()
        return null
    }

    private fun stopCapture(finish: Boolean) {
        running = false
        worker?.join(15_000)
        worker = null
        modeListener?.let { getSystemService(AudioManager::class.java).removeOnModeChangedListener(it) }
        modeListener = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (finish) {
            val files = SessionFiles(this)
            if (files.snapshot()?.open == true) files.finish(battery())
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Запись сессии", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Идёт запись сессии")
            .setContentText("Звук хранится на телефоне в зашифрованном виде.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "ru.therapycopilot.app.STOP_SESSION"
        const val ACTION_PAUSE = "ru.therapycopilot.app.PAUSE_SESSION"
        const val ACTION_CONTINUE = "ru.therapycopilot.app.CONTINUE_SESSION"
        const val EXTRA_INPUT_ID = "input_id"
        const val EXTRA_INPUT_TYPE = "input_type"
        const val EXTRA_INPUT_NAME = "input_name"
        const val EXTRA_RESUME = "resume"
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 18
    }
}
