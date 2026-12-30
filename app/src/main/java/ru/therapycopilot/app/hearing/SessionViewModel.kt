package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class SessionUiState(
    val consent: Boolean = false,
    val live: SessionLiveState = SessionLiveState(),
    val openSession: Boolean = false,
    val message: String = "",
)

class SessionViewModel(application: Application) : AndroidViewModel(application) {
    private val files = SessionFiles(application)
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state

    init {
        refresh()
        viewModelScope.launch {
            SessionRuntime.state.collect { live ->
                _state.value = _state.value.copy(live = live, openSession = files.snapshot()?.open == true)
            }
        }
    }

    fun refresh() {
        val snap = files.snapshot()
        SessionRuntime.update {
            it.copy(
                seconds = ((snap?.samples ?: 0L) / 16_000L).toInt(),
                bytes = files.bytes(),
                gaps = snap?.gaps?.size ?: 0,
                restored = snap?.open == true && !it.recording,
                status = if (snap?.open == true && !it.recording) "Есть незавершённая запись. Её можно продолжить." else it.status,
            )
        }
        _state.value = _state.value.copy(openSession = snap?.open == true, live = SessionRuntime.state.value)
    }

    fun askConsent() {
        _state.value = _state.value.copy(consent = true, message = "")
    }

    fun cancelConsent() {
        _state.value = _state.value.copy(consent = false)
    }

    fun start(hearing: HearingViewModel, resume: Boolean) {
        if (HearingRuntime.snapshot().recording) {
            _state.value = _state.value.copy(message = "Сначала остановите запись слуха.")
            return
        }
        hearing.refreshInputs()
        val selected = hearing.state.value.selectedInput
        if (selected == null) {
            _state.value = _state.value.copy(message = "Микрофон не найден.")
            return
        }
        val context = getApplication<Application>()
        val intent = Intent(context, SessionCaptureService::class.java)
            .putExtra(SessionCaptureService.EXTRA_INPUT_ID, selected.id)
            .putExtra(SessionCaptureService.EXTRA_INPUT_TYPE, selected.type)
            .putExtra(SessionCaptureService.EXTRA_INPUT_NAME, selected.name)
            .putExtra(SessionCaptureService.EXTRA_RESUME, resume)
        ContextCompat.startForegroundService(context, intent)
        _state.value = _state.value.copy(consent = false, message = "")
    }

    fun stop() {
        val context = getApplication<Application>()
        context.startService(Intent(context, SessionCaptureService::class.java).setAction(SessionCaptureService.ACTION_STOP))
    }

    fun delete() {
        if (SessionRuntime.state.value.recording) return
        files.delete()
        SessionRuntime.update { SessionLiveState(status = "Запись удалена.") }
        refresh()
    }
}
