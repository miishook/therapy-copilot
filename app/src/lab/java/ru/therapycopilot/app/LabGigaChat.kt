package ru.therapycopilot.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ru.therapycopilot.gigachat.CloudLane
import ru.therapycopilot.gigachat.CloudSession
import java.util.concurrent.CopyOnWriteArrayList

/** One GigaChat key allows one request at a time, shared by recognition and hints. */
object LabGigaChat {
    val lane = CloudLane()
    val sessions = CopyOnWriteArrayList<CloudSession>()

    private val _hintTokens = MutableStateFlow(0)
    val hintTokens: StateFlow<Int> = _hintTokens

    @Volatile
    var onKeyChanged: () -> Unit = {}

    fun keyChanged() = onKeyChanged()

    fun addHintTokens(tokens: Int) = _hintTokens.update { it + tokens }

    fun resetHintTokens() {
        _hintTokens.value = 0
    }
}
