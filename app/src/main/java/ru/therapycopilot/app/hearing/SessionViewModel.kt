package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import ru.therapycopilot.speech.TranscriptJournal
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class SessionUiState(
    val consent: Boolean = false,
    val live: SessionLiveState = SessionLiveState(),
    val transcript: TranscriptLiveState = TranscriptLiveState(),
    val openSession: Boolean = false,
    val message: String = "",
    val speechTokens: Int = 0,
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
        viewModelScope.launch {
            TranscriptRuntime.state.collect { transcript ->
                _state.value = _state.value.copy(
                    transcript = transcript,
                    speechTokens = CloudSpeechRuntime.state.value.speechTokens,
                )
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
        CloudSpeechRuntime.get(getApplication())
        _state.value = _state.value.copy(
            openSession = snap?.open == true,
            live = SessionRuntime.state.value,
            speechTokens = CloudSpeechRuntime.state.value.speechTokens,
        )
        if (snap != null && snap.chunks.isNotEmpty()) {
            ContextCompat.startForegroundService(getApplication(), Intent(getApplication(), TranscriptService::class.java))
        }
        val transcript = runCatching { TranscriptJournal.parse(files.transcriptText()) }.getOrNull()
        if (transcript != null && snap != null) {
            TranscriptRuntime.update {
                it.copy(
                    lines = transcript.lines.filter { line -> line.text.isNotBlank() },
                    lagSeconds = TranscriptJournal.lagSeconds(snap.samples, transcript.samples),
                )
            }
        }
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
        if (HearingRuntime.voicePrint == null) {
            HearingRuntime.voicePrint = VoicePrintStore(getApplication()).current()
        }
        if (HearingRuntime.voicePrint == null) {
            _state.value = _state.value.copy(message = "Сначала запишите голос специалиста.")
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

    fun pause() {
        val context = getApplication<Application>()
        context.startService(Intent(context, SessionCaptureService::class.java).setAction(SessionCaptureService.ACTION_PAUSE))
        TranscriptRuntime.update { it.copy(status = "Запись приостановлена.") }
    }

    fun continueRecording() {
        val context = getApplication<Application>()
        context.startService(Intent(context, SessionCaptureService::class.java).setAction(SessionCaptureService.ACTION_CONTINUE))
    }

    fun grantRoleConsent() {
        RecognitionSettings(getApplication()).setRoleConsent(true)
        RoleAnalysis.request(getApplication(), finishing = false)
    }

    fun correctRole(id: String, role: String) {
        val files = SessionFiles(getApplication())
        val lines = TranscriptJournal.parse(files.transcriptText()).lines.map { line ->
            if (line.id == id) line.copy(role = TranscriptJournal.shownRole(role), manual = true, roleSource = "вручную") else line
        }
        files.writeTranscript(TranscriptJournal.writeAll(lines))
        TranscriptRuntime.update { it.copy(lines = lines.filter { line -> line.text.isNotBlank() }) }
    }

    fun delete() {
        if (SessionRuntime.state.value.recording) return
        getApplication<Application>().stopService(Intent(getApplication(), TranscriptService::class.java))
        files.delete()
        SessionRuntime.update { SessionLiveState(status = "Запись удалена.") }
        TranscriptRuntime.update { TranscriptLiveState() }
        refresh()
    }
}
