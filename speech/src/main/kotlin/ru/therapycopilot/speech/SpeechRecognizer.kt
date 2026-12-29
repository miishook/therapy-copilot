package ru.therapycopilot.speech

/** One recognized utterance. [samples] is the role audio without padding; wipe it after use. */
class Spoken(
    val samples: FloatArray,
    val text: String,
    val onPhone: Boolean,
    val reason: String,
    val delayMs: Long,
    val tokens: Int?,
)

/**
 * The only way speech becomes text. [submit] order defines utterance order:
 * every callback fires once, in submit order, on the worker thread.
 * [settle] runs on the worker before a result is delivered.
 */
interface SpeechRecognizer {
    val cloud: Boolean
    fun submit(samples: FloatArray, endedAt: Long, settle: () -> Unit, done: (Spoken) -> Unit)
    /** Stops accepting pieces and waits until delivered results are settled. */
    fun finish()
    /** Drops undelivered pieces. */
    fun cancel()
}

class PhoneRecognizer(
    private val now: () -> Long,
    private val transcribe: (FloatArray) -> String,
) : SpeechRecognizer {
    override val cloud = false
    private val lock = Object()
    private val queue = ArrayDeque<Job>()
    private var closed = false
    private var cancelled = false
    private var busy = 0
    private val worker = Thread({ loop() }, "speech-phone").apply { start() }

    private class Job(val samples: FloatArray, val endedAt: Long, val settle: () -> Unit, val done: (Spoken) -> Unit)

    override fun submit(samples: FloatArray, endedAt: Long, settle: () -> Unit, done: (Spoken) -> Unit) {
        synchronized(lock) {
            check(!closed) { "recognizer finished" }
            queue.addLast(Job(samples, endedAt, settle, done))
            lock.notifyAll()
        }
    }

    override fun finish() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
            while (!cancelled && (queue.isNotEmpty() || busy > 0)) lock.wait()
        }
        worker.join()
    }

    override fun cancel() {
        synchronized(lock) {
            cancelled = true
            queue.forEach { it.samples.fill(0f) }
            queue.clear()
            lock.notifyAll()
        }
    }

    private fun loop() {
        while (true) {
            val job = synchronized(lock) {
                while (queue.isEmpty() && !closed && !cancelled) lock.wait()
                if (cancelled || queue.isEmpty()) return
                busy++
                queue.removeFirst()
            }
            val text = try {
                transcribe(job.samples).trim()
            } catch (_: Exception) {
                ""
            }
            val spoken = Spoken(job.samples, text, true, "", now() - job.endedAt, null)
            synchronized(lock) {
                if (!cancelled) {
                    job.settle()
                    job.done(spoken)
                }
                busy--
                lock.notifyAll()
            }
        }
    }
}
