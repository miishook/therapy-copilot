package ru.therapycopilot.gigachat

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.therapycopilot.hint.model.DialogueContext

class RequestGate {
    private val mutex = Mutex()
    private var activeKey: String? = null
    @Volatile
    private var generation: Int = 0

    suspend fun begin(context: DialogueContext): Int? = mutex.withLock {
        val key = keyOf(context)
        if (activeKey == key) {
            return null
        }
        if (activeKey != null) {
            generation += 1
        }
        activeKey = key
        generation += 1
        generation
    }

    suspend fun finish(token: Int) = mutex.withLock {
        if (token == generation) {
            activeKey = null
        }
    }

    suspend fun invalidate() = mutex.withLock {
        generation += 1
        activeKey = null
    }

    fun isCurrent(token: Int): Boolean = token == generation

    private fun keyOf(context: DialogueContext): String =
        "${context.meetingId}:${context.contextVersion}:${context.utterances.size}"
}
