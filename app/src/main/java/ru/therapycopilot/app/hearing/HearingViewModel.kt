package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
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
import ru.therapycopilot.audio.AndroidInputTypes
import ru.therapycopilot.audio.InputDevice
import ru.therapycopilot.audio.InputPolicy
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
    val inputs: List<InputDevice> = emptyList(),
    val rejectedInputs: List<InputDevice> = emptyList(),
    val selectedInput: InputDevice? = null,
    val specialistMin: Float = 0.55f,
    val interlocutorMax: Float = 0.35f,
    val calibrationText: String = "",
    val live: HearingLiveState = HearingLiveState(),
    val correctionAvailable: Boolean = false,
    val correctionEnabled: Boolean = false,
    val correctionBusy: Boolean = false,
    val rawWordError: Double? = null,
    val correctedWordError: Double? = null,
    val rawRoleAccuracy: Double? = null,
    val correctedRoleAccuracy: Double? = null,
    val correctionLatencyMs: Long? = null,
    val correctionNote: String = "",
)

class HearingViewModel(application: Application) : AndroidViewModel(application) {
    private val models = ModelStore(application)
    private val prints = VoicePrintStore(application)
    private val corrections = CorrectionStore(application)
    private val cloud = ru.therapycopilot.app.FlavorCloud(application)
    private val _state = MutableStateFlow(HearingUiState())
    val state: StateFlow<HearingUiState> = _state
    private var acceptedEnrollment: FloatArray? = null

    init {
        HearingRuntime.voicePrint = prints.current()
        TranscriptCorrector.attach(application)
        _state.update {
            it.copy(
                printReady = HearingRuntime.voicePrint != null,
                correctionAvailable = cloud.status().available,
                correctionEnabled = corrections.enabled(),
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
        refreshInputs()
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

    fun setCorrectionEnabled(enabled: Boolean) {
        corrections.setEnabled(enabled)
        TranscriptCorrector.setEnabled(enabled)
        _state.update { it.copy(correctionEnabled = enabled) }
    }

    fun correctCalibration() {
        val live = HearingRuntime.snapshot()
        if (live.recording || live.segments.isEmpty() || _state.value.correctionBusy) return
        val raw = CalibrationScore.score(CalibrationScript.turns, live.segments.map { it.copy(text = it.rawText, role = it.rawRole) })
        _state.update {
            it.copy(
                rawWordError = raw.wordErrorRate,
                rawRoleAccuracy = raw.roleAccuracy,
                correctionNote = if (!corrections.enabled()) "Правка текста ИИ выключена." else "Исправляю текст калибровки…",
                correctionBusy = corrections.enabled(),
            )
        }
        if (!corrections.enabled()) return
        if (!cloud.status().hasKey || !cloud.status().consentGranted) {
            _state.update {
                it.copy(
                    correctionBusy = false,
                    correctionNote = "Для правки нужны ключ GigaChat и согласие на отправку текста.",
                )
            }
            return
        }
        viewModelScope.launch {
            val corrected = TranscriptCorrector.correctSegments(live.segments)
            HearingRuntime.update { current -> current.copy(segments = corrected) }
            val after = CalibrationScore.score(CalibrationScript.turns, corrected)
            val improved = after.wordErrorRate < raw.wordErrorRate - 0.0001 ||
                (kotlin.math.abs(after.wordErrorRate - raw.wordErrorRate) < 0.0001 &&
                    (after.roleAccuracy ?: 0.0) > (raw.roleAccuracy ?: 0.0) + 0.0001)
            if (!improved) {
                setCorrectionEnabled(false)
            }
            val latencies = corrected.mapNotNull { it.correctionMs }.sorted()
            _state.update {
                it.copy(
                    correctionBusy = false,
                    correctedWordError = after.wordErrorRate,
                    correctedRoleAccuracy = after.roleAccuracy,
                    correctionLatencyMs = latencies.getOrNull(latencies.size / 2),
                    correctionEnabled = corrections.enabled(),
                    correctionNote = if (improved) {
                        "Правка улучшила точность и оставлена включённой."
                    } else {
                        "Правка не улучшила точность, поэтому по умолчанию выключена."
                    },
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

    fun refreshInputs() {
        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
        val headsetNames = WirelessMicRoute.headsetNames(manager)
        val devices = manager.getDevices(AudioManager.GET_DEVICES_INPUTS).map { info ->
            InputDevice(info.id, info.type, inputName(info))
        }
        val inputs = devices.filter { device ->
            InputPolicy.allowed(device.type) && !InputPolicy.earpieceMic(device.name, device.type, headsetNames)
        }.distinctBy { it.id }
        val rejected = devices.filter { device ->
            device.type != AndroidInputTypes.TELEPHONY &&
                (!InputPolicy.allowed(device.type) || InputPolicy.earpieceMic(device.name, device.type, headsetNames))
        }
        val current = _state.value.selectedInput
        val selected = inputs.firstOrNull { current != null && it.id == current.id }
            ?: inputs.firstOrNull { current != null && it.type == current.type && it.name == current.name }
            ?: inputs.firstOrNull { it.type == AndroidInputTypes.BUILTIN_MIC }
            ?: inputs.firstOrNull()
        val lostExternal = current != null &&
            InputPolicy.external(current.type) &&
            selected != null &&
            selected.id != current.id
        _state.update {
            it.copy(
                inputs = inputs,
                rejectedInputs = rejected,
                selectedInput = selected,
                modelMessage = if (lostExternal) {
                    "Внешний микрофон ${current.name} сейчас не найден. Выбран: ${InputPolicy.title(selected.name, selected.type)}."
                } else {
                    it.modelMessage
                },
            )
        }
    }

    fun selectInput(device: InputDevice) {
        if (!InputPolicy.allowed(device.type)) return
        val manager = getApplication<Application>().getSystemService(AudioManager::class.java)
        if (InputPolicy.earpieceMic(device.name, device.type, WirelessMicRoute.headsetNames(manager))) return
        _state.update { it.copy(selectedInput = device) }
    }

    private fun inputName(info: AudioDeviceInfo): String =
        info.productName?.toString()?.ifBlank { null } ?: InputPolicy.title("", info.type)

    fun setThresholds(specialistMin: Float, interlocutorMax: Float) {
        val safeSpecialist = specialistMin.coerceIn(0.2f, 0.9f)
        val safeInterlocutor = interlocutorMax.coerceIn(0.05f, safeSpecialist - 0.05f)
        HearingRuntime.thresholds = RoleThresholds(safeSpecialist, safeInterlocutor)
        _state.update { it.copy(specialistMin = safeSpecialist, interlocutorMax = safeInterlocutor) }
    }

    fun start(mode: CaptureMode, keepContext: Boolean = false) {
        if (!_state.value.modelsReady) {
            _state.update { it.copy(modelMessage = "Сначала дождитесь моделей или импортируйте архив.") }
            return
        }
        if (HearingRuntime.snapshot().recording) return
        if (mode != CaptureMode.ENROLL && HearingRuntime.voicePrint == null) {
            _state.update { it.copy(modelMessage = "Сначала запишите голос специалиста.") }
            return
        }
        val wanted = _state.value.selectedInput
        refreshInputs()
        val selected = _state.value.selectedInput
        if (selected == null) {
            _state.update { it.copy(modelMessage = "Микрофон не найден. Подключите внешний микрофон или выберите микрофон телефона.") }
            return
        }
        if (wanted != null && InputPolicy.external(wanted.type) && selected.id != wanted.id) {
            _state.update {
                it.copy(modelMessage = "Внешний микрофон ${wanted.name} сейчас не найден. Запись пойдёт с микрофона: ${InputPolicy.title(selected.name, selected.type)}.")
            }
        }
        val context = getApplication<Application>()
        val intent = Intent(context, HearingCaptureService::class.java)
            .putExtra(HearingCaptureService.EXTRA_MODE, mode.name)
            .putExtra(HearingCaptureService.EXTRA_SOURCE, _state.value.source.name)
            .putExtra(HearingCaptureService.EXTRA_INPUT_ID, selected.id)
            .putExtra(HearingCaptureService.EXTRA_INPUT_TYPE, selected.type)
            .putExtra(HearingCaptureService.EXTRA_INPUT_NAME, selected.name)
            .putExtra(HearingCaptureService.EXTRA_KEEP_CONTEXT, keepContext)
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
