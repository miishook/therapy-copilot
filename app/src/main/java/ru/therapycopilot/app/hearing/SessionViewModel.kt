package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import ru.therapycopilot.speech.TranscriptJournal
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SessionUiState(
    val consent: Boolean = false,
    val live: SessionLiveState = SessionLiveState(),
    val transcript: TranscriptLiveState = TranscriptLiveState(),
    val openSession: Boolean = false,
    val message: String = "",
    val speechTokens: Int = 0,
    val meetings: List<ru.therapycopilot.speech.MeetingInfo> = emptyList(),
    val meetingId: String = "",
)

class SessionViewModel(application: Application) : AndroidViewModel(application) {
    private val files = SessionFiles(application)
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state

    init {
        refresh()
        viewModelScope.launch {
            SessionRuntime.state.collect { live ->
                val old = _state.value
                val transition = old.live.recording != live.recording
                if (!transition) {
                    _state.value = old.copy(live = live)
                } else {
                    val meetingId = withContext(Dispatchers.IO) { files.id() }
                    val meetings = withContext(Dispatchers.IO) { files.list() }
                    val open = withContext(Dispatchers.IO) { files.snapshot()?.open == true }
                    _state.value = old.copy(
                        live = live,
                        meetingId = meetingId,
                        meetings = meetings,
                        openSession = open,
                    )
                }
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
        val recording = SessionRuntime.state.value.recording
        val transcriptRunning = TranscriptRuntime.state.value.running
        val snap = files.snapshot()
        CloudSpeechRuntime.get(getApplication())
        _state.value = _state.value.copy(
            openSession = snap?.open == true,
            live = if (recording) SessionRuntime.state.value else _state.value.live,
            speechTokens = CloudSpeechRuntime.state.value.speechTokens,
            meetings = files.list(),
            meetingId = files.id(),
        )
        if (recording || transcriptRunning) return
        SessionRuntime.update {
            it.copy(
                seconds = ((snap?.samples ?: 0L) / 16_000L).toInt(),
                bytes = files.bytes(),
                gaps = snap?.gaps?.size ?: 0,
                restored = snap?.open == true && !it.recording,
                status = if (snap?.open == true && !it.recording) "Есть незавершённая запись. Её можно продолжить." else it.status,
            )
        }
        _state.value = _state.value.copy(live = SessionRuntime.state.value)
        val transcript = runCatching { TranscriptJournal.parse(files.transcriptText()) }.getOrNull()
        if (transcript != null && snap != null) {
            TranscriptRuntime.update {
                it.copy(
                    lines = transcript.lines.filter { line -> line.text.isNotBlank() },
                    lagSeconds = -1,
                    restoredLines = transcript.lines.count { line -> line.text.isNotBlank() },
                    loadedChars = transcript.lines.sumOf { line -> line.text.length },
                    audioSeconds = (snap.samples / 16_000L).toInt(),
                    lastLineMs = transcript.lines.maxOfOrNull { (it.endSamples * 1000L / 16_000L).toInt() } ?: -1,
                    normalizedRestored = transcript.lines.count { it.rawText.isNotBlank() && it.text != it.rawText },
                    connection = "нет данных",
                    liveSession = false,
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
        if (SessionRuntime.state.value.recording) return
        if (HearingRuntime.snapshot().recording) {
            _state.value = _state.value.copy(message = "Сначала остановите запись слуха.")
            return
        }
        if (HearingRuntime.voicePrint == null) {
            HearingRuntime.voicePrint = VoicePrintStore(getApplication()).current()
        }
        if (!resume) MeetingSpeakers.reset()
        hearing.refreshInputs()
        val selected = hearing.state.value.selectedInput
        if (selected == null) {
            _state.value = _state.value.copy(message = "Микрофон не найден.")
            return
        }
        if (!resume) {
            TranscriptRuntime.update { TranscriptLiveState() }
            SessionRuntime.update { SessionLiveState() }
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

    fun askFullData() {
        ExperimentRuntime.update { it.copy(confirm = true) }
        TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
    }

    fun cancelFullData() {
        ExperimentRuntime.update { it.copy(confirm = false) }
        TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
    }

    fun confirmFullData() {
        FullDataExperiment.request(getApplication())
    }

    fun askFixture() {
        ExperimentRuntime.update { it.copy(confirmFixture = true, confirm = false) }
        TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
    }

    fun cancelFixture() {
        ExperimentRuntime.update { it.copy(confirmFixture = false) }
        TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
    }

    fun confirmFixture() {
        FullDataExperiment.requestFixture(getApplication())
    }

    fun showLiveTranscript() {
        ExperimentRuntime.update { it.copy(showSpeakers = false) }
        TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
    }

    fun showSpeakerTranscript() {
        if (ExperimentRuntime.state.lines.isNotEmpty()) {
            ExperimentRuntime.update { it.copy(showSpeakers = true) }
            TranscriptRuntime.update { it.copy(experiment = ExperimentRuntime.state) }
        }
    }

    fun grantRoleConsent() {
        RecognitionSettings(getApplication()).setRoleConsent(true)
        RoleAnalysis.request(getApplication(), finishing = false)
    }

    fun assignSpeakerRole(speakerId: String, role: String) {
        rewrite { line ->
            if (line.speakerId == speakerId) line.copy(role = TranscriptJournal.shownRole(role), manual = true, roleSource = "вручную") else line
        }
    }

    fun swapSpeakerRoles() {
        rewrite { line ->
            when (line.speakerId) {
                "SPEAKER_1" -> line.copy(role = swapped(line, "SPEAKER_2"), manual = true, roleSource = "вручную")
                "SPEAKER_2" -> line.copy(role = swapped(line, "SPEAKER_1"), manual = true, roleSource = "вручную")
                else -> line
            }
        }
    }

    fun correctSpeaker(id: String, speakerId: String) {
        rewrite { line -> if (line.id == id) line.copy(speakerId = speakerId, speakerManual = true, mixed = false) else line }
    }

    private fun swapped(line: ru.therapycopilot.speech.TranscriptLine, other: String): String {
        val files = SessionFiles(getApplication())
        val sample = TranscriptJournal.parse(files.transcriptText()).lines.firstOrNull { it.speakerId == other && it.role != "неясно" }
        return sample?.role ?: "неясно"
    }

    private fun rewrite(change: (ru.therapycopilot.speech.TranscriptLine) -> ru.therapycopilot.speech.TranscriptLine) {
        val files = SessionFiles(getApplication())
        val lines = TranscriptJournal.parse(files.transcriptText()).lines.map(change)
        val saved = files.saveTranscript(lines)
        TranscriptRuntime.update { it.copy(lines = saved.filter { line -> line.text.isNotBlank() }) }
    }

    fun correctRole(id: String, role: String) {
        val files = SessionFiles(getApplication())
        val lines = TranscriptJournal.parse(files.transcriptText()).lines.map { line ->
            if (line.id == id) line.copy(role = TranscriptJournal.shownRole(role), manual = true, roleSource = "вручную") else line
        }
        val saved = files.saveTranscript(lines)
        TranscriptRuntime.update { it.copy(lines = saved.filter { line -> line.text.isNotBlank() }) }
    }

    fun openMeeting(id: String) {
        if (
            SessionRuntime.state.value.recording ||
            TranscriptRuntime.state.value.running ||
            id.isBlank()
        ) return
        files.open(id)
        TranscriptRuntime.update { TranscriptLiveState() }
        refresh()
    }

    fun renameMeeting(id: String, title: String) {
        if (title.isBlank()) return
        files.rename(id, title)
        refresh()
    }

    fun deleteMeeting(id: String) {
        if (SessionRuntime.state.value.recording) return
        if (files.id() == id) {
            getApplication<Application>().stopService(Intent(getApplication(), TranscriptService::class.java))
            MeetingSpeakers.reset()
            SessionRuntime.update { SessionLiveState(status = "Запись удалена.") }
            TranscriptRuntime.update { TranscriptLiveState() }
        }
        files.delete(id)
        refresh()
    }

    fun delete() {
        if (SessionRuntime.state.value.recording) return
        deleteMeeting(files.id())
    }
}
