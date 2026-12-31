package ru.therapycopilot.app.hearing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class SessionLiveState(
    val recording: Boolean = false,
    val paused: Boolean = false,
    val status: String = "",
    val seconds: Int = 0,
    val bytes: Long = 0,
    val battery: Int? = null,
    val gaps: Int = 0,
    val restored: Boolean = false,
    val capturedSamples: Long = 0,
    val level: Float = 0f,
)

object SessionRuntime {
    private val _state = MutableStateFlow(SessionLiveState())
    val state: StateFlow<SessionLiveState> = _state

    fun update(block: (SessionLiveState) -> SessionLiveState) = _state.update(block)
}
