package ru.therapycopilot.speechkit

import io.grpc.Status
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class FullDataResult(
    val ok: Boolean,
    val status: String,
    val code: String,
    val phrases: List<SpeakerPhrase>,
    val events: Int,
    val elapsedMs: Int,
)

/** Sends a finished WAV once. Does not use REAL_TIME and does not call GigaChat. */
object FullDataRecognizer {
    fun recognize(apiKey: String, wav: ByteArray): FullDataResult {
        val started = System.nanoTime()
        val events = ConcurrentLinkedQueue<SpeechkitEvent>()
        var closed: Status? = null
        val done = CountDownLatch(1)
        val grpc = SpeechkitGrpc()
        return try {
            val call = grpc.open(apiKey, object : SpeechkitListener {
                override fun onEvent(event: SpeechkitEvent) {
                    events += event
                }
                override fun onClosed(status: Status) {
                    closed = status
                    done.countDown()
                }
            }, SpeechkitProto.fullDataSessionOptions())
            var offset = 0
            while (offset < wav.size) {
                val end = minOf(wav.size, offset + SpeechkitProto.CHUNK_BYTES)
                val slice = wav.copyOfRange(offset, end)
                if (slice.size % 2 == 1) {
                    call.send(SpeechkitProto.audioChunk(slice.copyOf(slice.size - 1)))
                } else {
                    call.send(SpeechkitProto.audioChunk(slice))
                }
                offset = end
            }
            call.finish()
            if (!done.await(180, TimeUnit.SECONDS)) {
                call.finish()
                return FullDataResult(false, "Yandex SpeechKit не вернул результат FULL_DATA вовремя.", "DEADLINE", emptyList(), events.size, elapsed(started))
            }
            val status = closed ?: Status.UNKNOWN
            if (!status.isOk) {
                val mapped = speechkitStatusMessage(status.code, status.description)
                return FullDataResult(false, mapped.userMessage, status.code.name, emptyList(), events.size, elapsed(started))
            }
            FullDataResult(true, "OK", "OK", phrases(events.toList()), events.size, elapsed(started))
        } catch (error: Exception) {
            val status = Status.fromThrowable(error)
            val mapped = speechkitStatusMessage(status.code, status.description)
            FullDataResult(false, mapped.userMessage, status.code.name, emptyList(), events.size, elapsed(started))
        } finally {
            grpc.shutdown()
        }
    }

    fun phrases(events: List<SpeechkitEvent>): List<SpeakerPhrase> {
        val finals = LinkedHashMap<Long, SpeakerPhrase>()
        for (event in events) {
            when (event.kind) {
                EventKind.FINAL -> if (event.text.isNotBlank()) {
                    finals[event.finalIndex] = SpeakerPhrase(
                        event.channelTag,
                        event.startMs,
                        event.endMs,
                        event.text.trim(),
                        normalized = false,
                        wordTimes = event.words.isNotEmpty(),
                    )
                }
                EventKind.FINAL_REFINEMENT -> {
                    val previous = finals[event.finalIndex] ?: continue
                    if (event.text.isNotBlank()) {
                        finals[event.finalIndex] = previous.copy(
                            text = event.text.trim(),
                            normalized = true,
                            channelTag = previous.channelTag.ifBlank { event.channelTag },
                        )
                    }
                }
                else -> Unit
            }
        }
        return finals.values.toList()
    }

    private fun elapsed(started: Long): Int = ((System.nanoTime() - started) / 1_000_000L).toInt()
}
