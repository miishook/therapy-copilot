package ru.therapycopilot.app.meeting

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.therapycopilot.app.cue.CueViewModel
import ru.therapycopilot.app.hearing.CaptureMode
import ru.therapycopilot.app.hearing.HearingRuntime
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.audio.FocusPolicy
import ru.therapycopilot.hint.meeting.MeetingNumbers
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.TrainingGoals

enum class MeetingPhase { SETUP, LIVE, PAUSED, DEBRIEF }

data class MeetingUiState(
    val phase: MeetingPhase = MeetingPhase.SETUP,
    val autoApproach: Boolean = false,
    val approach: Approach = Approach.ACT,
    val goalId: String = TrainingGoals.all.first().id,
    val goalLine: String = "",
    val plannedMinutes: Int = 45,
    val consent: Boolean = false,
    val elapsedMs: Long = 0,
    val pauseReason: String = "",
    val debrief: MeetingNumbers? = null,
    val batteryStart: Int = -1,
    val batteryEnd: Int = -1,
    val thermalStart: Int = -1,
    val thermalEnd: Int = -1,
    val saveHistory: Boolean = false,
    val history: List<MeetingHistoryRecord> = emptyList(),
    val message: String = "",
)

class MeetingViewModel(application: Application) : AndroidViewModel(application) {
    private val historyStore = MeetingHistoryStore(application)
    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(MeetingUiState(history = historyStore.load()))
    val state: StateFlow<MeetingUiState> = _state
    private var timerJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var hearingViewModel: HearingViewModel? = null
    private var cueViewModel: CueViewModel? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val live = _state.value.phase == MeetingPhase.LIVE
        val cueBusy = HearingRuntime.playbackActive || cueViewModel?.state?.value?.busy == true
        if (live && FocusPolicy.interruptsCue(change) && !cueBusy) {
            pause("Потерян аудиофокус. Встреча на паузе и сама не продолжится.")
        }
    }

    fun bind(hearing: HearingViewModel, cue: CueViewModel) {
        hearingViewModel = hearing
        cueViewModel = cue
    }

    fun setAuto(enabled: Boolean) {
        _state.update { it.copy(autoApproach = enabled) }
    }

    fun setApproach(approach: Approach) {
        _state.update { it.copy(approach = approach, autoApproach = false) }
    }

    fun setGoal(goalId: String) {
        _state.update { it.copy(goalId = goalId) }
    }

    fun setGoalLine(line: String) {
        _state.update { it.copy(goalLine = line.take(80)) }
    }

    fun setConsent(consent: Boolean) {
        _state.update { it.copy(consent = consent) }
    }

    fun setSaveHistory(enabled: Boolean) {
        _state.update { it.copy(saveHistory = enabled) }
    }

    fun start() {
        val hearing = hearingViewModel ?: return
        val cue = cueViewModel ?: return
        val current = _state.value
        if (!current.consent) {
            _state.update { it.copy(message = "Сначала подтвердите согласие всех участников тренировки.") }
            return
        }
        if (!hearing.state.value.modelsReady || !hearing.state.value.printReady) {
            _state.update { it.copy(message = "Сначала подготовьте модели и запишите голос специалиста на экране слуха.") }
            return
        }
        MeetingTally.reset()
        HearingRuntime.clearMeeting()
        cue.clearMeetingSession()
        if (current.autoApproach) cue.setAutoApproach() else cue.setApproach(current.approach)
        cue.setGoal(current.goalId)
        cue.resumeCues()
        hearing.stop()
        viewModelScope.launch {
            waitUntilMicFree()
            hearing.start(CaptureMode.LISTEN, keepContext = false)
        }
        requestFocus()
        watchMode()
        _state.update {
            it.copy(
                phase = MeetingPhase.LIVE,
                elapsedMs = 0,
                pauseReason = "",
                debrief = null,
                batteryStart = batteryPercent(),
                thermalStart = thermalStatus(),
                batteryEnd = -1,
                thermalEnd = -1,
                message = "Встреча идёт. Экран можно погасить.",
            )
        }
        startTimer()
    }

    fun pause(reason: String = "Встреча на паузе. Микрофон свободен.") {
        if (_state.value.phase != MeetingPhase.LIVE) return
        hearingViewModel?.stop()
        cueViewModel?.pauseCues()
        timerJob?.cancel()
        _state.update { it.copy(phase = MeetingPhase.PAUSED, pauseReason = reason, message = reason) }
    }

    fun resume() {
        if (_state.value.phase != MeetingPhase.PAUSED) return
        val hearing = hearingViewModel ?: return
        cueViewModel?.resumeCues()
        viewModelScope.launch {
            waitUntilMicFree()
            hearing.start(CaptureMode.LISTEN, keepContext = true)
        }
        requestFocus()
        _state.update { it.copy(phase = MeetingPhase.LIVE, pauseReason = "", message = "Встреча продолжается.") }
        startTimer()
    }

    fun finish() {
        if (_state.value.phase != MeetingPhase.LIVE && _state.value.phase != MeetingPhase.PAUSED) return
        hearingViewModel?.stop()
        cueViewModel?.pauseCues()
        timerJob?.cancel()
        abandonFocus()
        val numbers = MeetingTally.numbers(cueViewModel?.hintsRequested() ?: 0)
        _state.update {
            it.copy(
                phase = MeetingPhase.DEBRIEF,
                debrief = numbers,
                batteryEnd = batteryPercent(),
                thermalEnd = thermalStatus(),
                message = "Разбор. Текст встречи ещё в памяти, пока вы не завершите очистку.",
            )
        }
    }

    fun clearAndClose() {
        val current = _state.value
        val numbers = current.debrief
        if (current.saveHistory && numbers != null) {
            historyStore.append(
                MeetingHistoryRecord(
                    specialistSharePercent = numbers.specialistSharePercent,
                    specialistQuestions = numbers.specialistQuestions,
                    specialistReflections = numbers.specialistReflections,
                    hintsRequested = numbers.hintsRequested,
                    durationSeconds = (current.elapsedMs / 1000L).toInt(),
                    batteryStart = current.batteryStart,
                    batteryEnd = current.batteryEnd,
                    thermalStart = current.thermalStart,
                    thermalEnd = current.thermalEnd,
                ),
            )
        }
        hearingViewModel?.stop()
        ru.therapycopilot.app.hearing.CloudSpeechRuntime.select(ru.therapycopilot.speech.RecognitionMode.PHONE)
        HearingRuntime.clearMeeting()
        MeetingTally.reset()
        cueViewModel?.clearMeetingSession()
        abandonFocus()
        timerJob?.cancel()
        _state.value = MeetingUiState(history = historyStore.load(), message = "Встреча очищена. Старый ответ в новой встрече не прозвучит.")
    }

    override fun onCleared() {
        abandonFocus()
        stopWatchingMode()
        super.onCleared()
    }

    private suspend fun waitUntilMicFree() {
        repeat(30) {
            if (!HearingRuntime.snapshot().recording) return
            delay(100)
        }
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive && _state.value.phase == MeetingPhase.LIVE) {
                delay(1_000)
                if (_state.value.phase == MeetingPhase.LIVE) {
                    _state.update { it.copy(elapsedMs = it.elapsedMs + 1_000) }
                }
            }
        }
    }

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun watchMode() {
        if (Build.VERSION.SDK_INT < 31 || modeListener != null) return
        val listener = AudioManager.OnModeChangedListener { mode ->
            if (_state.value.phase == MeetingPhase.LIVE &&
                (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION)
            ) {
                pause("Входящий вызов или разговор. Встреча на паузе и сама не продолжится.")
            }
        }
        modeListener = listener
        audioManager.addOnModeChangedListener(getApplication<Application>().mainExecutor, listener)
    }

    private fun stopWatchingMode() {
        val listener = modeListener ?: return
        if (Build.VERSION.SDK_INT >= 31) audioManager.removeOnModeChangedListener(listener)
        modeListener = null
    }

    private fun batteryPercent(): Int {
        val manager = getApplication<Application>().getSystemService(BatteryManager::class.java)
        return manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun thermalStatus(): Int =
        getApplication<Application>().getSystemService(PowerManager::class.java).currentThermalStatus
}
