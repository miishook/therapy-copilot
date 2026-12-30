package ru.therapycopilot.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.therapycopilot.hint.catalog.CheckDialog
import ru.therapycopilot.hint.catalog.DialogCatalog
import ru.therapycopilot.hint.engine.EngineKind
import ru.therapycopilot.hint.engine.RuleBaselineEngine
import ru.therapycopilot.hint.metrics.AttemptOutcome
import ru.therapycopilot.hint.metrics.AttemptRecord
import ru.therapycopilot.hint.metrics.HintMetrics
import ru.therapycopilot.hint.metrics.MetricSlice
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.InstructionText
import ru.therapycopilot.hint.model.TrainingGoals
import ru.therapycopilot.hint.pipeline.AttemptKind
import ru.therapycopilot.hint.pipeline.HintPipeline
import ru.therapycopilot.hint.pipeline.PipelineResult
import kotlin.random.Random

enum class StandScreen { HOME, DIALOG, SUMMARY, SETTINGS, CONSENT }

enum class RatingChoice(val code: Int, val title: String) {
    TAKE(2, "Взял бы"),
    NEUTRAL(1, "Нейтрально"),
    HINDERS(0, "Мешает"),
}

data class StandUiState(
    val screen: StandScreen = StandScreen.HOME,
    val approach: Approach = Approach.ACT,
    val includeGeneral: Boolean = false,
    val engine: EngineKind = EngineKind.RULES,
    val hideModelName: Boolean = false,
    val comparisonPass: Boolean = false,
    val dialogs: List<CheckDialog> = emptyList(),
    val current: CheckDialog? = null,
    val hint: Hint? = null,
    val safety: Boolean = false,
    val hiddenReason: String? = null,
    val busy: Boolean = false,
    val canRetry: Boolean = false,
    val cloud: CloudStatus = CloudStatus(false, false, false, "", false, false),
    val connectionMessage: String? = null,
    val connectionBusy: Boolean = false,
    val ratings: List<RatingRecord> = emptyList(),
    val metrics: List<MetricSlice> = emptyList(),
    val consentText: String = "",
    val keyPresentMessage: String = "",
)

class StandViewModel(
    private val ratingsStore: RatingStore,
    private val cloud: CloudFacade,
) : ViewModel() {
    private val catalog = DialogCatalog.load()
    private val rules = RuleBaselineEngine()
    private val pipeline = HintPipeline()
    private val attempts = mutableListOf<AttemptRecord>()
    private var contextVersion = 1
    private var lastPrimaryFailed = false

    private val _state = MutableStateFlow(
        StandUiState(
            dialogs = dialogsFor(Approach.ACT, general = false, shuffle = false),
            ratings = ratingsStore.load(),
            cloud = cloud.status(),
        ),
    )
    val state: StateFlow<StandUiState> = _state

    init {
        refreshMetrics()
    }

    fun chooseApproach(approach: Approach) {
        contextVersion += 1
        cloud.resetSafetyLock()
        _state.update {
            it.copy(
                approach = approach,
                includeGeneral = false,
                dialogs = dialogsFor(approach, general = false, shuffle = it.comparisonPass),
                current = null,
                hint = null,
                hiddenReason = null,
                screen = StandScreen.HOME,
            )
        }
    }

    fun showGeneral() {
        _state.update {
            it.copy(
                includeGeneral = true,
                dialogs = dialogsFor(it.approach, general = true, shuffle = false),
                screen = StandScreen.HOME,
            )
        }
    }

    fun chooseEngine(kind: EngineKind) {
        if (kind == EngineKind.GIGACHAT && !cloud.status().consentGranted) {
            openConsent()
            return
        }
        _state.update { it.copy(engine = kind, cloud = cloud.status()) }
    }

    fun openDialog(dialog: CheckDialog) {
        contextVersion += 1
        cloud.resetSafetyLock()
        lastPrimaryFailed = false
        _state.update {
            it.copy(
                screen = StandScreen.DIALOG,
                current = dialog,
                hint = null,
                safety = false,
                hiddenReason = null,
                canRetry = false,
            )
        }
    }

    fun requestHint(retry: Boolean = false) {
        val dialog = _state.value.current ?: return
        if (_state.value.busy) return
        val engine = currentEngine() ?: run {
            _state.update { it.copy(hiddenReason = "Сначала сохраните ключ и дайте согласие на эту тренировку.") }
            return
        }
        val context = dialogueContext(dialog)
        _state.update { it.copy(busy = true, hiddenReason = null, hint = null) }
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val first = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                pipeline.run(engine, context)
            }
            val retried = !retry && first is PipelineResult.Hidden && first.validation && engine.kind == EngineKind.GIGACHAT
            if (retried) {
                record(dialog, engine, true, AttemptOutcome.ERROR, System.currentTimeMillis() - started)
                lastPrimaryFailed = true
            }
            val result = if (retried) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    pipeline.run(engine, context)
                }
            } else {
                first
            }
            val latency = System.currentTimeMillis() - started
            val primary = !retry && !retried
            when (result) {
                is PipelineResult.Shown -> {
                    record(dialog, engine, primary, if (result.safety) AttemptOutcome.SAFETY else AttemptOutcome.VALID, latency)
                    lastPrimaryFailed = false
                    _state.update {
                        it.copy(busy = false, hint = result.hint, safety = result.safety, canRetry = false, hiddenReason = null)
                    }
                }
                is PipelineResult.Hidden -> {
                    val outcome = when (result.outcome) {
                        AttemptKind.REFUSAL -> AttemptOutcome.REFUSAL
                        AttemptKind.SAFETY -> AttemptOutcome.SAFETY
                        else -> AttemptOutcome.ERROR
                    }
                    record(dialog, engine, primary, outcome, latency)
                    if (primary) lastPrimaryFailed = true
                    _state.update {
                        it.copy(
                            busy = false,
                            hint = null,
                            hiddenReason = result.reason,
                            canRetry = lastPrimaryFailed,
                        )
                    }
                }
            }
            refreshMetrics()
        }
    }

    fun rate(choice: RatingChoice) {
        val dialog = _state.value.current ?: return
        val hintVisible = _state.value.hint != null || _state.value.hiddenReason != null
        if (!hintVisible) return
        val record = RatingRecord(
            dialogId = dialog.id,
            approach = if (dialog.general) "GENERAL" else dialog.approach.wire,
            engineId = _state.value.engine.id,
            modelId = currentModelId(),
            instructionVersion = InstructionText.VERSION,
            rating = choice.code,
            latencyMs = attempts.lastOrNull()?.latencyMs ?: 0,
            outcome = attempts.lastOrNull()?.outcome?.name ?: "ERROR",
            primary = true,
            general = dialog.general,
        )
        val updated = _state.value.ratings.filterNot {
            it.dialogId == record.dialogId && it.engineId == record.engineId && it.modelId == record.modelId
        } + record
        ratingsStore.save(updated)
        _state.update { it.copy(ratings = updated, screen = StandScreen.HOME) }
    }

    fun openSummary() {
        refreshMetrics()
        _state.update { it.copy(screen = StandScreen.SUMMARY) }
    }

    fun openSettings() {
        _state.update { it.copy(screen = StandScreen.SETTINGS, cloud = cloud.status(), connectionMessage = null) }
    }

    fun backHome() {
        _state.update { it.copy(screen = StandScreen.HOME, cloud = cloud.status()) }
    }

    fun saveKey(key: String, persist: Boolean) {
        cloud.saveKey(key, persist)
        _state.update {
            it.copy(
                cloud = cloud.status(),
                keyPresentMessage = if (persist) "Ключ сохранён на этом телефоне." else "Ключ хранится только до закрытия приложения.",
            )
        }
    }

    fun forgetKey() {
        cloud.forgetKey()
        _state.update { it.copy(cloud = cloud.status(), engine = EngineKind.RULES, keyPresentMessage = "Ключ забыт.") }
    }

    fun checkConnection(unsavedKeyInField: Boolean = false) {
        if (_state.value.connectionBusy) return
        if (unsavedKeyInField) {
            _state.update {
                it.copy(connectionMessage = "Сначала нажмите «Сохранить ключ», затем «Проверить подключение».")
            }
            return
        }
        if (!cloud.status().hasKey) {
            _state.update {
                it.copy(connectionMessage = "Ключ ещё не сохранён. Вставьте Authorization key и нажмите «Сохранить ключ».")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(connectionBusy = true, connectionMessage = "Проверяю подключение…") }
            val message = try {
                cloud.checkConnection()
            } catch (_: Exception) {
                "Проверка не выполнена. Повторите ещё раз."
            }
            _state.update { it.copy(connectionBusy = false, connectionMessage = message, cloud = cloud.status()) }
        }
    }

    fun selectModel(model: String) {
        cloud.selectModel(model)
        _state.update { it.copy(cloud = cloud.status()) }
    }

    fun setPlainJson(enabled: Boolean) {
        cloud.setPlainJsonMode(enabled)
        _state.update { it.copy(cloud = cloud.status()) }
    }

    fun openConsent() {
        val dialog = _state.value.current ?: catalog.first()
        _state.update {
            it.copy(screen = StandScreen.CONSENT, consentText = cloud.describeRequest(dialogueContext(dialog)))
        }
    }

    fun acceptConsent() {
        cloud.grantConsent()
        _state.update { it.copy(screen = StandScreen.HOME, engine = EngineKind.GIGACHAT, cloud = cloud.status()) }
    }

    fun declineConsent() {
        cloud.revokeConsent()
        _state.update { it.copy(screen = StandScreen.HOME, engine = EngineKind.RULES, cloud = cloud.status()) }
    }

    fun startUltraCheck() {
        cloud.selectModel("GigaChat-3-Ultra")
        contextVersion += 1
        val consented = cloud.status().consentGranted
        _state.update {
            it.copy(
                comparisonPass = false,
                hideModelName = false,
                engine = if (consented) EngineKind.GIGACHAT else it.engine,
                screen = if (consented) StandScreen.HOME else StandScreen.CONSENT,
                consentText = if (consented) it.consentText else cloud.describeRequest(dialogueContext(it.current ?: catalog.first())),
                cloud = cloud.status(),
            )
        }
    }

    fun startLiteComparison() {
        cloud.selectModel("GigaChat-2")
        contextVersion += 1
        _state.update {
            it.copy(
                comparisonPass = true,
                hideModelName = true,
                engine = EngineKind.GIGACHAT,
                dialogs = dialogsFor(it.approach, general = false, shuffle = true),
                screen = StandScreen.HOME,
                cloud = cloud.status(),
            )
        }
    }

    fun clearRatings() {
        ratingsStore.clear()
        attempts.clear()
        _state.update { it.copy(ratings = emptyList(), metrics = emptyList()) }
    }

    private fun currentEngine() = when (_state.value.engine) {
        EngineKind.RULES -> rules
        EngineKind.GIGACHAT -> cloud.engineOrNull()
    }

    private fun currentModelId(): String = when (_state.value.engine) {
        EngineKind.RULES -> rules.modelId
        EngineKind.GIGACHAT -> cloud.status().model
    }

    private fun dialogueContext(dialog: CheckDialog) = DialogueContext(
        meetingId = "stand",
        contextVersion = contextVersion,
        approach = if (dialog.general) _state.value.approach else dialog.approach,
        goalId = dialog.goalId,
        utterances = dialog.utterances.takeLast(12),
        previousCues = emptyList(),
        previousPhrases = emptyList(),
    )

    private fun record(
        dialog: CheckDialog,
        engine: ru.therapycopilot.hint.engine.HintEngine,
        primary: Boolean,
        outcome: AttemptOutcome,
        latency: Long,
    ) {
        attempts += AttemptRecord(
            engineId = engine.kind.id,
            modelId = engine.modelId,
            instructionVersion = InstructionText.VERSION,
            approach = dialog.approach,
            primary = primary,
            outcome = outcome,
            latencyMs = latency,
        )
    }

    private fun refreshMetrics() {
        _state.update { it.copy(metrics = HintMetrics.summarize(attempts)) }
    }

    private fun dialogsFor(approach: Approach, general: Boolean, shuffle: Boolean): List<CheckDialog> {
        val selected = if (general) {
            catalog.filter { it.general }
        } else {
            catalog.filter { !it.general && it.approach == approach }
        }
        return if (shuffle) selected.shuffled(Random(System.currentTimeMillis())) else selected
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return StandViewModel(RatingStore(context), FlavorCloud(context)) as T
            }
        }
    }
}

fun ratingSummary(ratings: List<RatingRecord>, approach: String, engineId: String, modelId: String): String {
    val slice = ratings.filter { it.approach == approach && it.engineId == engineId && it.modelId == modelId && !it.general }
    if (slice.isEmpty()) return "Оценок пока нет"
    val take = slice.count { it.rating == RatingChoice.TAKE.code }
    val hinders = slice.count { it.rating == RatingChoice.HINDERS.code }
    val total = slice.size
    val takePct = take * 100 / total
    val hindersPct = hinders * 100 / total
    return "Взял бы: $take из $total ($takePct%). Мешает: $hinders ($hindersPct%)."
}

fun goalTitle(id: String): String = TrainingGoals.titleOf(id)
