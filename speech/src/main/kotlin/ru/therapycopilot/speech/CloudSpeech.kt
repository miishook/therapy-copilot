package ru.therapycopilot.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

object Wav {
    const val SAMPLE_RATE = 16_000

    /** 16 kHz mono 16-bit PCM WAV, built in memory. */
    fun encode(samples: FloatArray): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        out.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        out.put("data".toByteArray()).putInt(dataBytes)
        for (sample in samples) out.putShort((sample * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
        return out.array()
    }
}

/** Thrown with a message that is safe to show: no audio, text, keys or response bodies. */
class CloudSpeechException(message: String) : Exception(message)

class CloudSpeechCancelled : Exception()

/** GigaAM runs next to GigaChat; its text and safety check are ready if GigaChat fails. */
class CloudRecognizer(
    private val now: () -> Long,
    private val local: (FloatArray) -> String,
    private val unsafe: (String) -> Boolean,
    private val send: (ByteArray) -> CloudText,
    private val timeoutMs: Long = TIMEOUT_MS,
) : SpeechRecognizer {
    class CloudText(val text: String, val tokens: Int?)

    override val cloud = true
    private val lock = Object()
    private val queue = ArrayDeque<Piece>()
    private var closed = false
    private var cancelled = false
    private var busy = false
    private val worker = Thread({ loop() }, "speech-cloud").apply { start() }
    private val localPool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "speech-gigaam").apply { isDaemon = true } }

    @Volatile
    var safetyLocked = false

    private class Piece(val cut: RecognitionCuts.Cut, val endedAt: Long, val settle: () -> Unit, val done: (Spoken) -> Unit) {
        @Volatile var localText: String? = null
        @Volatile var localError = false
    }

    override fun submit(samples: FloatArray, endedAt: Long, settle: () -> Unit, done: (Spoken) -> Unit) {
        val cut = RecognitionCuts.Cut(samples, 0, samples.size)
        submit(cut, endedAt, settle, done)
    }

    fun submit(cut: RecognitionCuts.Cut, endedAt: Long, settle: () -> Unit, done: (Spoken) -> Unit) {
        synchronized(lock) {
            check(!closed) { "recognizer finished" }
            queue.addLast(Piece(cut, endedAt, settle, done))
            lock.notifyAll()
        }
    }

    fun pending(): Int = synchronized(lock) { queue.size + if (busy) 1 else 0 }

    override fun finish() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
            while (!cancelled && (queue.isNotEmpty() || busy)) lock.wait()
        }
        worker.join()
        localPool.shutdown()
    }

    override fun cancel() {
        synchronized(lock) {
            cancelled = true
            queue.forEach { it.cut.samples.fill(0f) }
            queue.clear()
            lock.notifyAll()
        }
        localPool.shutdown()
    }

    private fun loop() {
        while (true) {
            val piece = synchronized(lock) {
                while (queue.isEmpty() && !closed && !cancelled) lock.wait()
                if (cancelled || queue.isEmpty()) return
                busy = true
                queue.removeFirst()
            }
            val spoken = recognize(piece)
            synchronized(lock) {
                if (!cancelled) {
                    piece.settle()
                    piece.done(spoken)
                }
                busy = false
                lock.notifyAll()
            }
        }
    }

    private fun core(piece: Piece): FloatArray = piece.cut.samples.copyOfRange(piece.cut.from, piece.cut.to)

    private fun localText(piece: Piece): String {
        piece.localText?.let { return it }
        val core = core(piece)
        val text = local(core).trim()
        core.fill(0f)
        piece.localText = text
        if (unsafe(text)) safetyLocked = true
        return text
    }

    private fun recognize(piece: Piece): Spoken {
        val localFuture = localPool.submit<Unit> {
            try {
                localText(piece)
            } catch (_: Exception) {
                piece.localError = true
            }
        }
        fun phone(reason: String): Spoken {
            localFuture.get()
            val text = piece.localText.orEmpty()
            return Spoken(core(piece), text, true, reason, now() - piece.endedAt, null)
        }
        localFuture.get()
        if (safetyLocked) return phone(SAFETY_REASON)
        val wavSamples = RecognitionCuts.padded(piece.cut)
        if (RecognitionCuts.silent(wavSamples)) {
            wavSamples.fill(0f)
            return phone("")
        }
        val wav = Wav.encode(wavSamples)
        wavSamples.fill(0f)
        val task = java.util.concurrent.FutureTask { send(wav) }
        Thread(task, "speech-gigachat").apply { isDaemon = true }.start()
        return try {
            val answer = task.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            val text = answer.text.trim()
            if (unsafe(text)) {
                safetyLocked = true
                return phone(SAFETY_REASON)
            }
            Spoken(core(piece), text, false, "", now() - piece.endedAt, answer.tokens)
        } catch (_: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            phone("GigaChat не ответил за 10 секунд")
        } catch (error: Exception) {
            val cause = (error as? java.util.concurrent.ExecutionException)?.cause ?: error
            phone((cause as? CloudSpeechException)?.message ?: "Запрос к GigaChat не выполнен")
        } finally {
            wav.fill(0)
        }
    }

    companion object {
        const val TIMEOUT_MS = 10_000L
        const val SAFETY_REASON = "сигнал безопасности, звук больше не отправляется"
    }
}
