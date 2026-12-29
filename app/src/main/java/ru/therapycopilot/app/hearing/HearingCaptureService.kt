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
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.HeardSegment
import ru.therapycopilot.speech.RoleClassifier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import ru.therapycopilot.speech.SpeakerTurnSplit

class HearingCaptureService : Service() {
    private var worker: Thread? = null
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var engine: SherpaEngine? = null
    private var selectedInputId: Int = -1
    private var selectedInputType: Int = AndroidInputTypes.BUILTIN_MIC
    private var selectedInputName: String = ""
    private var lastRouteNote: String = ""
    private val cloud by lazy { CloudSpeechRuntime.get(this) }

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
        if (!keepContext) HearingRuntime.speechSafetyLocked = false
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
                loop(loaded, record, mode)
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

    private fun loop(engine: SherpaEngine, record: AudioRecord, mode: CaptureMode) {
        val enroll = ArrayList<FloatArray>()
        val enrollAudio = ArrayList<Float>()
        val openSpeech = ArrayList<Float>()
        val openEmitted = AtomicInteger(0)
        var openStart = 0L
        var openActive = false
        var nextId = (HearingRuntime.snapshot().utterances.maxOfOrNull { it.id } ?: 0) + 1
        val publishLock = Any()
        lateinit var pipeline: SpeechPipeline
        pipeline = SpeechPipeline(
            engine = engine,
            mode = mode,
            cloud = cloud,
            publish = { piece ->
                synchronized(publishLock) {
                    nextId = publishPiece(engine, mode, piece, enroll, enrollAudio, nextId)
                }
            },
            onSpeakerCut = { cut ->
                openEmitted.addAndGet(cut)
                synchronized(openSpeech) { repeat(minOf(cut, openSpeech.size)) { openSpeech.removeAt(0) } }
            },
            onPending = { pending ->
                HearingRuntime.update { it.copy(pendingSpeech = pending) }
            },
        )
        val channels = record.channelCount.coerceAtLeast(1)
        val buffer = ShortArray(512 * channels)
        val floats = FloatArray(512)
        var speechSamples = 0
        var lastSpeaking = false
        var lastRouteCheck = 0L
        var samplesSeen = 0L
        val started = SystemClock.elapsedRealtime()

        fun drain(trailingSilenceMs: Int): Int {
            var speech = 0
            while (engine.vad.empty().not()) {
                val segment = engine.vad.front()
                engine.vad.pop()
                speech += segment.samples.size
                val skip = if (mode == CaptureMode.ENROLL) 0 else openEmitted.getAndSet(0)
                pipeline.post(SpeechEvent.VadSegment(segment, SystemClock.elapsedRealtime() - trailingSilenceMs, skip))
            }
            return speech
        }

        try {
            while (running) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastRouteCheck > 1_500) {
                    applyPreferredInput(record)
                    lastRouteCheck = now
                }
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                val frames = if (channels == 1) {
                    for (i in 0 until read) floats[i] = buffer[i] / 32768f
                    read
                } else {
                    val count = read / channels
                    for (i in 0 until count) {
                        var sum = 0
                        for (channel in 0 until channels) sum += buffer[i * channels + channel]
                        floats[i] = (sum / channels) / 32768f
                    }
                    count
                }
                val chunk = if (frames == floats.size) floats else floats.copyOf(frames)
                if (HearingRuntime.playbackActive) {
                    if (lastSpeaking) {
                        lastSpeaking = false
                        HearingRuntime.update { it.copy(speaking = false) }
                    }
                    continue
                }
                pipeline.history.append(chunk)
                samplesSeen += chunk.size
                engine.vad.acceptWaveform(chunk)
                if (mode != CaptureMode.ENROLL) {
                    val speakingNow = engine.vad.isSpeechDetected()
                    if (speakingNow != lastSpeaking) {
                        lastSpeaking = speakingNow
                        HearingRuntime.update { it.copy(speaking = speakingNow) }
                    }
                    synchronized(openSpeech) {
                        if (speakingNow) {
                            if (!openActive) {
                                openActive = true
                                openSpeech.clear()
                                openEmitted.set(0)
                                openStart = samplesSeen - chunk.size
                            }
                            for (sample in chunk) openSpeech.add(sample)
                            val grown = openSpeech.size - openEmitted.get()
                            if (openSpeech.size >= SpeakerTurnSplit.MIN_PIECE_SAMPLES * 2 && grown >= SpeakerTurnSplit.HOP_SAMPLES && pipeline.pending == 0) {
                                val snapshot = FloatArray(openSpeech.size) { index -> openSpeech[index] }
                                pipeline.post(SpeechEvent.SpeakerCheck(openStart, snapshot, openEmitted.get()))
                            }
                        } else if (openActive && engine.vad.empty()) {
                            openActive = false
                        }
                    }
                }
                speechSamples += drain(SILENCE_MS)
                if (mode == CaptureMode.ENROLL) {
                    val progress = (speechSamples / 16_000f / 25f).coerceAtMost(1f)
                    HearingRuntime.update { it.copy(enrollmentProgress = progress) }
                }
                if (mode == CaptureMode.ENROLL && SystemClock.elapsedRealtime() - started >= 30_000L && speechSamples >= 20 * 16_000) {
                    break
                }
            }
            engine.vad.flush()
            drain(0)
        } finally {
            pipeline.finish()
            HearingRuntime.update { it.copy(pendingSpeech = 0) }
        }
        if (mode == CaptureMode.ENROLL) {
            val fromSpeech = if (enrollAudio.size >= 16_000) {
                engine.embedding(enrollAudio.toFloatArray())
            } else {
                null
            }
            val print = fromSpeech ?: RoleClassifier.average(enroll)
            enrollAudio.clear()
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

    private fun publishPiece(
        engine: SherpaEngine,
        mode: CaptureMode,
        piece: RecognizedPiece,
        enroll: MutableList<FloatArray>,
        enrollAudio: MutableList<Float>,
        nextId: Int,
    ): Int {
        val samples = piece.samples
        val duration = samples.size / 16_000f
        val text = piece.text
        val latency = piece.delayMs
        val embedding = engine.embedding(samples)
        if (mode == CaptureMode.ENROLL) {
            if (embedding != null) enroll += embedding
            if (enrollAudio.size < 30 * 16_000) {
                val room = 30 * 16_000 - enrollAudio.size
                val take = minOf(room, samples.size)
                for (i in 0 until take) enrollAudio += samples[i]
            }
        }
        val print = HearingRuntime.voicePrint
        val similarity = if (embedding != null && print != null) RoleClassifier.cosine(embedding, print) else null
        val role = if (mode == CaptureMode.ENROLL) {
            HeardRole.SPECIALIST
        } else {
            RoleClassifier.classify(similarity, duration, overlap = false, HearingRuntime.thresholds)
        }
        val utterance = LiveUtterance(
            nextId, role, text.ifBlank { "…" }, duration, latency, similarity,
            onPhone = piece.onPhone && ru.therapycopilot.app.BuildConfig.LAB && mode != CaptureMode.ENROLL,
            reason = piece.reason,
            tokens = piece.tokens,
        )
        ru.therapycopilot.app.meeting.MeetingTally.record(utterance)
        HearingRuntime.update { current ->
            val kept = (current.utterances + utterance).takeLast(12)
            current.copy(
                utterances = kept,
                segments = current.segments + HeardSegment(role, text, duration, latency, similarity),
                speechTokens = current.speechTokens + (piece.tokens ?: 0),
                status = "Идёт запись. Последняя реплика готова за $latency мс.",
            )
        }
        return nextId + 1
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
        worker?.join(90_000)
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
