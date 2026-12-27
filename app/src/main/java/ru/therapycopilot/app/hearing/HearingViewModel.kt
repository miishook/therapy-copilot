package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.therapycopilot.speech.CalibrationScore
import ru.therapycopilot.speech.CalibrationScript
import ru.therapycopilot.speech.HeardRole
import ru.therapycopilot.speech.RoleThresholds

enum class HearingScreen { HOME, ENROLL, CALIBRATE, LISTEN, CUE }

data class HearingUiState(
    val screen: HearingScreen = HearingScreen.HOME,
    val modelsReady: Boolean = false,
    val modelMessage: String = "Проверяю модели…",
    val persistPrint: Boolean = false,
    val printReady: Boolean = false,
    val source: MicSource = MicSource.VOICE_RECOGNITION,
    val specialistMin: Float = 0.55f,
    val interlocutorMax: Float = 0.35f,
    val calibrationText: String = "",
    val live: HearingLiveState = HearingLiveState(),
)

class HearingViewModel(application: Application) : AndroidViewModel(application) {
    private val models = ModelStore(application)
    private val prints = VoicePrintStore(application)
    private val _state = MutableStateFlow(HearingUiState())
    val state: StateFlow<HearingUiState> = _state
    private var acceptedEnrollment: FloatArray? = null

    init {
        HearingRuntime.voicePrint = prints.current()
        _state.update {
            it.copy(
                printReady = HearingRuntime.voicePrint != null,
                calibrationText = CalibrationScript.turns.joinToString("\n\n") { turn ->
                    "${turn.role.titleRu}: ${turn.text}"
                },
            )
        }
        viewModelScope.launch {
            HearingRuntime.state.collect { live ->
                _state.update { ui -> ui.copy(live = live, printReady = ui.printReady || live.enrollmentEmbedding != null) }
                val embedding = live.enrollmentEmbedding
                if (embedding != null && embedding !== acceptedEnrollment) {
                    acceptedEnrollment = embedding
                    acceptEnrollment(embedding)
                }
            }
        }
        refreshModels()
    }

    fun open(screen: HearingScreen) {
        _state.update { it.copy(screen = screen) }
    }

    fun refreshModels() {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { models.prepareBundled() }
            val ready = models.readyRoot() != null
            _state.update {
                it.copy(
                    modelsReady = ready,
                    modelMessage = if (ready) "Модели слуха готовы. Во время работы приложение их не скачивает." else (message ?: "Модели не готовы."),
                )
            }
        }
    }

    fun importArchive(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(modelMessage = "Проверяю архив…") }
            val error = withContext(Dispatchers.IO) { models.importArchive(uri) }
            val ready = models.readyRoot() != null
            _state.update {
                it.copy(
                    modelsReady = ready,
                    modelMessage = error ?: "Архив принят. Модели слуха готовы.",
                )
            }
        }
    }

    fun setPersistPrint(enabled: Boolean) {
        _state.update { it.copy(persistPrint = enabled) }
        HearingRuntime.voicePrint?.let { prints.save(it, enabled) }
    }

    fun setSource(source: MicSource) {
        _state.update { it.copy(source = source) }
    }

    fun setThresholds(specialistMin: Float, interlocutorMax: Float) {
        val safeSpecialist = specialistMin.coerceIn(0.2f, 0.9f)
        val safeInterlocutor = interlocutorMax.coerceIn(0.05f, safeSpecialist - 0.05f)
        HearingRuntime.thresholds = RoleThresholds(safeSpecialist, safeInterlocutor)
        _state.update { it.copy(specialistMin = safeSpecialist, interlocutorMax = safeInterlocutor) }
    }

    fun start(mode: CaptureMode) {
        if (!_state.value.modelsReady) {
            _state.update { it.copy(modelMessage = "Сначала дождитесь моделей или импортируйте архив.") }
            return
        }
        if (HearingRuntime.snapshot().recording) return
        if (mode != CaptureMode.ENROLL && HearingRuntime.voicePrint == null) {
            _state.update { it.copy(modelMessage = "Сначала запишите голос специалиста.") }
            return
        }
        val context = getApplication<Application>()
        val intent = Intent(context, HearingCaptureService::class.java)
            .putExtra(HearingCaptureService.EXTRA_MODE, mode.name)
            .putExtra(HearingCaptureService.EXTRA_SOURCE, _state.value.source.name)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop() {
        val context = getApplication<Application>()
        context.stopService(Intent(context, HearingCaptureService::class.java))
    }

    fun correctRole(id: Int, role: HeardRole) {
        HearingRuntime.update { live ->
            live.copy(utterances = live.utterances.map { if (it.id == id) it.copy(role = role) else it })
        }
    }

    fun calibrationSummary(): String {
        val result = CalibrationScore.score(CalibrationScript.turns, HearingRuntime.snapshot().segments)
        val wer = "ошибок по словам: ${"%.1f".format(result.wordErrorRate * 100)}%"
        val roles = result.roleAccuracy?.let { "точность ролей: ${"%.1f".format(it * 100)}%" } ?: "точность ролей: мало длинных реплик"
        val unclear = "неясных длинных реплик: ${result.unclearSegments} из ${result.scoredSegments}"
        val latency = result.maxLatencyMs?.let { "самая долгая готовность текста: $it мс" } ?: "задержка ещё не измерена"
        val suggestion = CalibrationScore.suggestThresholds(CalibrationScript.turns, HearingRuntime.snapshot().segments)
        val hint = if (suggestion == null) {
            "Пороги по этой записи подобрать нельзя: голоса слишком похожи или длинных реплик мало."
        } else {
            "По этой записи можно поставить порог специалиста ${"%.2f".format(suggestion.specialistMin)} и порог собеседника ${"%.2f".format(suggestion.interlocutorMax)}. После этого калибровку нужно пройти ещё раз."
        }
        return "$wer. $roles. $unclear. $latency. $hint Порог этапа: не больше 15% ошибок, не меньше 90% ролей, текст не позже 1500 мс."
    }

    fun applySuggestedThresholds() {
        val suggestion = CalibrationScore.suggestThresholds(CalibrationScript.turns, HearingRuntime.snapshot().segments) ?: return
        setThresholds(suggestion.specialistMin, suggestion.interlocutorMax)
    }

    private fun acceptEnrollment(embedding: FloatArray) {
        prints.save(embedding, _state.value.persistPrint)
        HearingRuntime.voicePrint = embedding
        _state.update { it.copy(printReady = true) }
    }
}
