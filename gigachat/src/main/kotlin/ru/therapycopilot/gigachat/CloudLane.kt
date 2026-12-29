package ru.therapycopilot.gigachat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One request at a time for the personal key. Speech requests go before waiting hints,
 * and a running hint made under [background] gives up its turn to speech.
 */
class CloudLane {
    private class Waiter(val ready: CompletableDeferred<Unit> = CompletableDeferred())

    private val lock = Any()
    private val speechQueue = ArrayDeque<Waiter>()
    private val hintQueue = ArrayDeque<Waiter>()
    private var busy = false
    private var runningBackground: Job? = null

    val waitingSpeech: Int get() = synchronized(lock) { speechQueue.size }

    suspend fun <T> speech(block: suspend () -> T): T = enter(true, block)

    suspend fun <T> hint(block: suspend () -> T): T = enter(false, block)

    private suspend fun <T> enter(speech: Boolean, block: suspend () -> T): T {
        val background = !speech && currentCoroutineContext()[Background] != null
        val waiter = Waiter()
        synchronized(lock) {
            (if (speech) speechQueue else hintQueue).addLast(waiter)
            if (speech) runningBackground?.cancel()
            grant()
        }
        try {
            waiter.ready.await()
        } catch (error: Throwable) {
            withContext(NonCancellable) { leave(waiter, speech) }
            throw error
        }
        try {
            if (!background) return block()
            return coroutineScope {
                synchronized(lock) {
                    runningBackground = coroutineContext[Job]
                    if (speechQueue.isNotEmpty()) runningBackground?.cancel()
                }
                block()
            }
        } finally {
            synchronized(lock) {
                runningBackground = null
                busy = false
                grant()
            }
        }
    }

    private fun leave(waiter: Waiter, speech: Boolean) = synchronized(lock) {
        val removed = (if (speech) speechQueue else hintQueue).remove(waiter)
        if (!removed && waiter.ready.isCompleted && !waiter.ready.isCancelled) busy = false
        grant()
    }

    private fun grant() {
        if (busy) return
        val next = speechQueue.pollFirst() ?: hintQueue.pollFirst() ?: return
        busy = true
        next.ready.complete(Unit)
    }

    companion object {
        private class Background : AbstractCoroutineContextElement(Key) {
            companion object Key : CoroutineContext.Key<Background>
        }

        suspend fun <T> background(block: suspend () -> T): T = withContext(Background()) { block() }
    }
}
