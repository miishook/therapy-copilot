package ru.therapycopilot.gigachat

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object CloudLane {
    private val mutex = Mutex()

    suspend fun <T> withLane(block: suspend () -> T): T = mutex.withLock { block() }
}
