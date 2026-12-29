package ru.therapycopilot.gigachat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * One GigaChat request at a time. Speech goes ahead of waiting hints, and a running
 * background hint is aborted for speech. A hint requested by the user finishes first.
 */
class CloudLane {
    private class Waiter {
        val ready = CompletableDeferred<Unit>()
    }

    private val lock = Any()
    private val speechQueue = ArrayDeque<Waiter>()
    private val hintQueue = ArrayDeque<Waiter>()
    private var busy = false
    private var runningBackground: Turn? = null

    class Turn(private val background: Boolean) {
        private var abort: (() -> Unit)? = null

        @Volatile
        var preempted = false
            private set

        val isBackground get() = background

        @Synchronized
        fun onAbort(action: (() -> Unit)?) {
            abort = action
            if (preempted) action?.invoke()
        }

        @Synchronized
        fun preempt() {
            preempted = true
            abort?.invoke()
        }
    }

    suspend fun <T> speech(block: suspend () -> T): T = enter(true, false) { block() }

    suspend fun <T> hint(block: suspend (Turn) -> T): T =
        enter(false, currentCoroutineContext()[Background] != null, block)

    private suspend fun <T> enter(speech: Boolean, background: Boolean, block: suspend (Turn) -> T): T {
        val waiter = Waiter()
        val queue = if (speech) speechQueue else hintQueue
        synchronized(lock) {
            queue.addLast(waiter)
            if (speech) runningBackground?.preempt()
            grant()
        }
        try {
            waiter.ready.await()
        } catch (error: Throwable) {
            synchronized(lock) {
                if (!queue.remove(waiter)) release()
            }
            throw error
        }
        val turn = Turn(background)
        try {
            if (background) synchronized(lock) {
                runningBackground = turn
                if (speechQueue.isNotEmpty()) turn.preempt()
            }
            return block(turn)
        } finally {
            synchronized(lock) { release() }
        }
    }

    private fun release() {
        runningBackground = null
        busy = false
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

class HintPreempted : Exception("preempted")
