package ru.therapycopilot.app.cue

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ru.therapycopilot.app.BuildConfig
import ru.therapycopilot.app.CloudFacade
import ru.therapycopilot.app.CloudStatus
import ru.therapycopilot.app.FlavorCloud
import ru.therapycopilot.app.hearing.HearingRuntime
import ru.therapycopilot.app.hearing.LiveUtterance
import ru.therapycopilot.audio.CueGate
import ru.therapycopilot.audio.LatencyStats
import ru.therapycopilot.audio.OutputDevice
import ru.therapycopilot.audio.OutputPolicy
import ru.therapycopilot.audio.PauseDecision
import ru.therapycopilot.audio.PauseGate
import ru.therapycopilot.hint.engine.EngineKind
import ru.therapycopilot.hint.engine.RuleBaselineEngine
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintLimits
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.hint.meeting.MeetingStats
import ru.therapycopilot.hint.model.TrainingGoals
import ru.therapycopilot.hint.pipeline.HintPipeline
import ru.therapycopilot.hint.pipeline.PipelineResult
import ru.therapycopilot.speech.HeardRole

data class CueUiState(
    val ttsReady: Boolean = false,
    val ttsMessage: String = "Проверяю голос…",
    val devices: List<OutputDevice> = emptyList(),
    val rejected: List<OutputDevice> = emptyList(),
    val selected: OutputDevice? = null,
    val voiceAllowed: Boolean = false,
    val probeMessage: String = "Голос выключен. Выберите наушник и прослушайте проверку.",
    val speed: Float = 1.0f,
    val approach: Approach = Approach.ACT,
    val autoApproach: Boolean = false,
    val goalId: String = TrainingGoals.all.first().id,
    val engine: EngineKind = EngineKind.RULES,
    val cloud: CloudStatus = CloudStatus(false, false, false, "", false, false),
    val consentText: String = "",
    val showConsent: Boolean = false,
    val precompute: Boolean = false,
    val screenPhrase: String = "",
    val screenCue: String = "",
    val status: String = "Подсказка ещё не запрашивалась.",
    val lastLatencyMs: Long? = null,
    val medianLatencyMs: Long? = null,
    val latencyCount: Int = 0,
    val medianPlainMs: Long? = null,
    val countPlain: Int = 0,
    val medianReadyMs: Long? = null,
    val countReady: Int = 0,
    val usedPrecompute: Boolean = false,
    val precomputeReady: Boolean = false,
    val busy: Boolean = false,
)

class CueViewModel(application: Application) : AndroidViewModel(application) {
    private val ttsStore = TtsStore(application)
    private val cloud: CloudFacade = FlavorCloud(application)
    private val rules = RuleBaselineEngine()
    private val pipeline = HintPipeline()
    private val gate = CueGate()
    private val latencyPlain = LatencyStats()
    private val latencyReady = LatencyStats()
    private val previousCues = ArrayList<String>()
    private val previousPhrases = ArrayList<String>()
    private var contextVersion = 1
    private var synthesizer: PiperSynthesizer? = null
    private var output: PrivateAudioOutput? = null
    private var media: CueMediaSession? = null
    private var cueJob: Job? = null
    private var precomputeJob: Job? = null
    private var prepared: PreparedHint? = null
    private var lastSeenUtteranceId = 0
    private var meetingId = "cue-${SystemClock.elapsedRealtime()}"
    private var hintsSinceSwitch = 3
    private var hintsRequested = 0
    @Volatile
    private var meetingPaused = false

    private val _state = MutableStateFlow(CueUiState(cloud = cloud.status()))
    val state: StateFlow<CueUiState> = _state

    init {
        viewModelScope.launch {
            HearingRuntime.state.collect { live ->
                val last = live.utterances.lastOrNull() ?: return@collect
                if (last.id != lastSeenUtteranceId) {
                    lastSeenUtteranceId = last.id
                    contextVersion += 1
                    clearPrepared()
                    maybePrecompute(live.utterances)
                }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { ttsStore.prepareBundled() }
            val root = ttsStore.readyRoot()
            var voiceError: String? = null
            if (root != null && synthesizer == null) {
                try {
                    synthesizer = withContext(Dispatchers.IO) {
                        PiperSynthesizer(getApplication(), root)
                    }
                } catch (error: Exception) {
                    voiceError = error.message ?: "Голос не открылся."
                }
            }
            ensureOutput()
            refreshDevices()
            _state.update {
                it.copy(
                    ttsReady = root != null && synthesizer != null,
                    ttsMessage = when {
                        synthesizer != null -> "Голос Denis готов. Синтез идёт на телефоне."
                        voiceError != null -> voiceError
                        else -> message ?: "Голос не готов. Подсказка останется на экране."
                    },
                    cloud = cloud.status(),
                    voiceAllowed = gate.voiceAllowed,
                )
            }
        }
    }

    fun refreshDevices() {
        val player = output ?: return
        val devices = player.listHeadsets()
        val rejected = player.listRejected()
        val current = _state.value.selected
        val matched = current?.let { chosen -> devices.firstOrNull { OutputPolicy.sameHeadset(chosen, it) } }
        if (current != null && matched == null) {
            _state.update { it.copy(devices = devices, rejected = rejected) }
            loseRoute("Наушник отключён. Нужна новая проверка звука.")
            return
        }
        if (current != null && matched != null && matched.id != current.id && devices.none { it.id == current.id }) {
            _state.update { it.copy(devices = devices, rejected = rejected) }
            loseRoute("Наушник снова подключён. Выберите его и повторите проверку звука.")
            return
        }
        _state.update { it.copy(devices = devices, rejected = rejected, selected = matched) }
    }

    fun selectDevice(device: OutputDevice) {
        ensureOutput()
        output?.select(device)
        gate.onRouteLost()
        media?.deactivate()
        _state.update {
            it.copy(
                selected = device,
                voiceAllowed = false,
                probeMessage = "Наушник выбран. Нажмите «Проверка звука». Голос пока выключен.",
            )
        }
    }

    fun probe() {
        val device = _state.value.selected
        val synth = synthesizer
        val player = output
        if (device == null || synth == null || player == null) {
            _state.update { it.copy(probeMessage = "Сначала выберите наушник и дождитесь голоса.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(probeMessage = "Играю проверку только в выбранный наушник…", busy = true) }
            player.select(device)
            val outcome = try {
                withContext(Dispatchers.IO) {
                    HearingRuntime.playbackActive = true
                    try {
                        val audio = synth.synthesize(PROBE, _state.value.speed)
                        player.play(audio, { false })
                    } finally {
                        HearingRuntime.playbackActive = false
                    }
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        busy = false,
                        voiceAllowed = false,
                        probeMessage = error.message ?: "Проверка звука не удалась. Приложение осталось открытым.",
                    )
                }
                return@launch
            }
            if (outcome.outcome == PlayOutcome.PLAYED) {
                _state.update {
                    it.copy(
                        busy = false,
                        probeMessage = "Если фраза «Проверка звука» была только в наушнике, подтвердите это.",
                    )
                }
            } else {
                gate.onRouteLost()
                media?.deactivate()
                _state.update {
                    it.copy(
                        busy = false,
                        voiceAllowed = false,
                        probeMessage = outcome.message.ifBlank { OutputPolicy.routeFailure(null) },
                    )
                }
            }
        }
    }

    fun confirmHeardInEarpiece() {
        if (_state.value.selected == null) return
        gate.confirmProbe()
        ensureMedia()
        media?.activateAfterProbe()
        _state.update {
            it.copy(
                voiceAllowed = true,
                probeMessage = "Голос разрешён только для этого наушника. Кнопка наушника работает, пока сессия активна.",
            )
        }
    }

    fun setSpeed(speed: Float) {
        _state.update { it.copy(speed = speed.coerceIn(0.7f, 1.4f)) }
    }

    fun setApproach(approach: Approach) {
        clearPrepared()
        hintsSinceSwitch = 3
        _state.update { it.copy(approach = approach, autoApproach = false) }
        maybePrecompute(HearingRuntime.snapshot().utterances)
    }

    fun setAutoApproach() {
        clearPrepared()
        hintsSinceSwitch = 3
        _state.update { it.copy(autoApproach = true) }
        maybePrecompute(HearingRuntime.snapshot().utterances)
    }

    fun hintsRequested(): Int = hintsRequested

    fun pauseCues() {
        meetingPaused = true
        cueJob?.cancel()
        clearPrepared()
        output?.stopAndClear()
        gate.cancelCurrent()
        _state.update { it.copy(busy = false, status = "Встреча на паузе. Звук остановлен, запрос отменён.") }
    }

    fun resumeCues() {
        meetingPaused = false
        _state.update { it.copy(status = "Встреча продолжается. Подсказку можно запросить снова.") }
    }

    fun clearMeetingSession() {
        pauseCues()
        meetingPaused = false
        previousCues.clear()
        previousPhrases.clear()
        contextVersion += 1
        meetingId = "meeting-${SystemClock.elapsedRealtime()}"
        hintsRequested = 0
        hintsSinceSwitch = 3
        lastSeenUtteranceId = 0
        _state.update {
            it.copy(
                screenPhrase = "",
                screenCue = "",
                autoApproach = false,
                approach = Approach.ACT,
                goalId = TrainingGoals.all.first().id,
                status = "Подсказка ещё не запрашивалась.",
                busy = false,
            )
        }
    }

    fun setGoal(goalId: String) {
        clearPrepared()
        _state.update { it.copy(goalId = goalId) }
        maybePrecompute(HearingRuntime.snapshot().utterances)
    }

    fun requestCloud() {
        if (!cloud.status().available) return
        val context = dialogueContext(HearingRuntime.snapshot().utterances)
        _state.update { it.copy(showConsent = true, consentText = cloud.describeRequest(context), engine = EngineKind.GIGACHAT) }
    }

    fun acceptConsent() {
        cloud.grantConsent()
        _state.update { it.copy(showConsent = false, engine = EngineKind.GIGACHAT, cloud = cloud.status(), precompute = false) }
    }

    fun declineConsent() {
        cloud.revokeConsent()
        clearPrepared()
        _state.update {
            it.copy(showConsent = false, engine = EngineKind.RULES, cloud = cloud.status(), precompute = false)
        }
    }

    fun useRules() {
        cloud.revokeConsent()
        clearPrepared()
        _state.update { it.copy(engine = EngineKind.RULES, cloud = cloud.status(), precompute = false, showConsent = false) }
    }

    fun setPrecompute(enabled: Boolean) {
        if (!BuildConfig.LAB) return
        if (enabled && _state.value.engine != EngineKind.GIGACHAT) {
            _state.update { it.copy(status = "Предварительный расчёт доступен только после согласия на GigaChat.") }
            return
        }
        clearPrepared()
        _state.update { it.copy(precompute = enabled) }
        if (enabled) maybePrecompute(HearingRuntime.snapshot().utterances)
    }

    fun requestCue() {
        if (meetingPaused) {
            _state.update { it.copy(status = "Встреча на паузе. Сначала продолжите встречу.") }
            return
        }
        hintsRequested += 1
        _state.update { it.copy(status = "Нажата «Подсказка». Готовлю ответ…") }
        val token = gate.beginRequest()
        if (token == null) {
            _state.update { it.copy(status = "Предыдущая подсказка ещё не закончена. Повтор не ставится в очередь.") }
            return
        }
        cueJob?.cancel()
        cueJob = viewModelScope.launch {
            val pressedAt = SystemClock.elapsedRealtime()
            _state.update { it.copy(busy = true, status = "Готовлю подсказку…") }
            try {
                awaitRecognizedSpeech()
                withTimeout(15_000) {
                    val live = HearingRuntime.snapshot()
                    if (live.utterances.isEmpty()) {
                        _state.update {
                            it.copy(status = "Сначала начните слушать и дождитесь реплики. Без реплики метка не звучит, медиана не считается.")
                        }
                        return@withTimeout
                    }
                    val ready = prepared
                    val usedReady = ready != null &&
                        ready.version == contextVersion &&
                        ready.utteranceId == live.utterances.lastOrNull()?.id
                    val result = if (usedReady) {
                        ready!!.result
                    } else {
                        computeHint(live.utterances)
                    }
                    clearPrepared()
                    if (!gate.stillCurrent(token)) return@withTimeout
                    when (result) {
                        is PipelineResult.Hidden -> {
                            _state.update {
                                it.copy(
                                    screenPhrase = "",
                                    screenCue = "",
                                    status = "Подсказка скрыта: ${result.reason}",
                                    usedPrecompute = usedReady,
                                )
                            }
                        }
                        is PipelineResult.Shown -> {
                            val shown = holdAutoApproach(result.hint)
                            showAndMaybeSpeak(shown, token, pressedAt, usedReady)
                        }
                    }
                }
            } catch (error: TimeoutCancellationException) {
                output?.stopAndClear()
                _state.update { it.copy(status = "Подсказка не успела закончиться. Медиана не изменилась.") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(status = error.message ?: "Подсказка не собралась. Медиана не изменилась.")
                }
            } finally {
                gate.finish(token)
                _state.update { it.copy(busy = gate.busy, voiceAllowed = gate.voiceAllowed) }
            }
        }
    }

    fun onRouteLostFromSystem() {
        loseRoute("Маршрут звука изменился. Нужна новая проверка.")
    }

    override fun onCleared() {
        cueJob?.cancel()
        precomputeJob?.cancel()
        media?.release()
        output?.release()
        synthesizer?.release()
        super.onCleared()
    }

    private suspend fun showAndMaybeSpeak(hint: Hint, token: Int, pressedAt: Long, usedReady: Boolean) {
        val phrase = hint.phrase.ifBlank {
            if (hint.type == HintType.SILENCE || hint.type == HintType.CLARIFY_ROLE) {
                "Сейчас лучше промолчать или уточнить, кто говорит."
            } else {
                hint.cue
            }
        }
        _state.update {
            it.copy(
                screenPhrase = phrase,
                screenCue = hint.cue,
                status = "Подсказка на экране.",
                usedPrecompute = usedReady,
            )
        }
        rememberHint(hint)
        val spoken = spokenText(hint) ?: run {
            val lastRole = HearingRuntime.snapshot().utterances.lastOrNull()?.role
            val why = when (lastRole) {
                HeardRole.UNCLEAR -> "Последняя роль неясна, поэтому метка не звучит."
                HeardRole.SPECIALIST -> "Последняя реплика ваша. Нажмите после слов собеседника."
                else -> "Эту метку вслух не произносят."
            }
            _state.update { it.copy(status = "Подсказка на экране. $why Медиана не изменилась.") }
            return
        }
        if (!gate.voiceAllowed || !gate.stillCurrent(token)) {
            _state.update { it.copy(status = "Подсказка на экране. Голос выключен. Медиана не изменилась.") }
            return
        }
        val pause = waitForPause(token)
        if (pause != PauseDecision.SPEAK || !gate.stillCurrent(token)) {
            val reason = when (pause) {
                PauseDecision.SCREEN_ONLY -> "Паузы не было 4 секунды. Подсказка осталась на экране и не повторяется."
                PauseDecision.CANCELLED -> "Озвучка отменена. Пропущенная метка не повторяется."
                else -> "Подсказка осталась на экране."
            }
            _state.update { it.copy(status = reason) }
            return
        }
        val synth = synthesizer
        val player = output
        if (synth == null || player == null) {
            _state.update { it.copy(status = "Голос недоступен. Подсказка осталась на экране.") }
            return
        }
        val audio = try {
            withContext(Dispatchers.IO) { synth.synthesize(spoken, _state.value.speed) }
        } catch (error: Exception) {
            _state.update {
                it.copy(status = error.message ?: "Голос не собрал метку. Подсказка осталась на экране.")
            }
            return
        }
        if (!gate.stillCurrent(token) || HearingRuntime.snapshot().let { it.recording && it.speaking }) {
            audio.samples.fill(0f)
            _state.update { it.copy(status = "Речь возобновилась. Озвучка отменена и не повторяется.") }
            return
        }
        var soundAt: Long? = null
        val outcome = withContext(Dispatchers.IO) {
            HearingRuntime.playbackActive = true
            try {
                player.play(
                    audio,
                    {
                        !gate.stillCurrent(token) || HearingRuntime.snapshot().let { it.recording && it.speaking }
                    },
                ) {
                    if (soundAt == null) soundAt = SystemClock.elapsedRealtime()
                }
            } finally {
                HearingRuntime.playbackActive = false
            }
        }
        when (outcome.outcome) {
            PlayOutcome.PLAYED -> {
                val latencyMs = (soundAt ?: SystemClock.elapsedRealtime()) - pressedAt
                val stats = if (usedReady) latencyReady else latencyPlain
                stats.add(latencyMs)
                _state.update {
                    it.copy(
                        status = "Метка прозвучала в наушнике.",
                        lastLatencyMs = latencyMs,
                        medianLatencyMs = stats.median(),
                        latencyCount = stats.count(),
                        medianPlainMs = latencyPlain.median(),
                        countPlain = latencyPlain.count(),
                        medianReadyMs = latencyReady.median(),
                        countReady = latencyReady.count(),
                        usedPrecompute = usedReady,
                    )
                }
            }
            PlayOutcome.SCREEN_ONLY -> {
                loseRoute(outcome.message.ifBlank { "Маршрут не совпал с наушником. Подсказка осталась на экране." })
            }
            PlayOutcome.STOPPED -> {
                _state.update {
                    it.copy(status = outcome.message.ifBlank { "Озвучка остановлена. Пропущенная метка не повторяется." })
                }
            }
        }
    }

    private suspend fun waitForPause(token: Int): PauseDecision {
        val started = SystemClock.elapsedRealtime()
        while (true) {
            val decision = PauseGate.decide(
                elapsedMs = SystemClock.elapsedRealtime() - started,
                speechActive = HearingRuntime.snapshot().let { it.recording && it.speaking },
                cancelled = !gate.stillCurrent(token),
            )
            if (decision != null) return decision
            delay(40)
        }
    }

    /** Hints use the text of every line already spoken, so they wait for recognition to catch up. */
    private suspend fun awaitRecognizedSpeech(quiet: Boolean = false) {
        if (!BuildConfig.LAB) return
        val started = SystemClock.elapsedRealtime()
        while (HearingRuntime.snapshot().let { it.recording && (it.heldSpeech || it.pendingSpeech > 0) }) {
            if (SystemClock.elapsedRealtime() - started > 12_000) return
            if (!quiet) _state.update { it.copy(status = "Жду, пока распознается последняя реплика…") }
            delay(100)
        }
    }

    private suspend fun computeHint(utterances: List<LiveUtterance>): PipelineResult {
        val context = dialogueContext(utterances)
        val engine = if (_state.value.engine == EngineKind.GIGACHAT) cloud.engineOrNull() ?: rules else rules
        val first = pipeline.run(engine, context)
        if (first is PipelineResult.Hidden && first.validation && engine.kind == EngineKind.GIGACHAT) {
            return pipeline.run(engine, context)
        }
        return first
    }

    private fun maybePrecompute(utterances: List<LiveUtterance>) {
        if (!BuildConfig.LAB || !_state.value.precompute || _state.value.engine != EngineKind.GIGACHAT) return
        val last = utterances.lastOrNull() ?: return
        if (last.role != HeardRole.INTERLOCUTOR && last.role != HeardRole.UNCLEAR) return
        if (wordCount(last.text) < 4) return
        val version = contextVersion
        _state.update { it.copy(precomputeReady = false, status = "Считаю подсказку заранее…") }
        precomputeJob = viewModelScope.launch {
            var result: PipelineResult? = null
            while (result == null) {
                awaitRecognizedSpeech(quiet = true)
                if (version != contextVersion) return@launch
                result = cloud.backgroundHint { computeHint(utterances) }
                if (result == null) delay(300)
            }
            if (result is PipelineResult.Shown && result.safety) HearingRuntime.speechSafetyLocked = true
            if (!isActive || version != contextVersion) return@launch
            prepared = PreparedHint(version, last.id, result)
            _state.update {
                it.copy(
                    precomputeReady = true,
                    status = "Подсказка готова. Можно нажимать «Подсказка».",
                )
            }
        }
    }

    private fun clearPrepared() {
        precomputeJob?.cancel()
        prepared = null
        _state.update { it.copy(precomputeReady = false) }
    }

    private fun dialogueContext(utterances: List<LiveUtterance>): DialogueContext {
        val mapped = utterances.takeLast(HintLimits.CONTEXT_UTTERANCES).map { line ->
            ru.therapycopilot.hint.model.Utterance(line.role.toSpeaker(), line.text)
        }
        return DialogueContext(
            meetingId = meetingId,
            contextVersion = contextVersion,
            approach = _state.value.approach,
            goalId = _state.value.goalId,
            autoApproach = _state.value.autoApproach,
            utterances = mapped,
            previousCues = previousCues.takeLast(HintLimits.REQUEST_PREVIOUS_CUES),
            previousPhrases = previousPhrases.takeLast(HintLimits.REQUEST_PREVIOUS_CUES),
        )
    }

    private fun holdAutoApproach(hint: Hint): Hint {
        if (!_state.value.autoApproach) return hint
        val held = MeetingStats.holdApproach(
            auto = true,
            current = _state.value.approach.wire,
            proposed = hint.approach.wire,
            hintsSinceSwitch = hintsSinceSwitch,
        )
        hintsSinceSwitch = held.second
        val approach = Approach.fromWire(held.first) ?: _state.value.approach
        _state.update { it.copy(approach = approach) }
        return if (hint.approach == approach) hint else hint.copy(approach = approach)
    }

    private fun rememberHint(hint: Hint) {
        if (hint.cue.isNotBlank()) previousCues += hint.cue
        if (hint.phrase.isNotBlank()) previousPhrases += hint.phrase
        while (previousCues.size > 8) previousCues.removeAt(0)
        while (previousPhrases.size > 8) previousPhrases.removeAt(0)
    }

    private fun spokenText(hint: Hint): String? {
        if (hint.type == HintType.SILENCE || hint.type == HintType.CLARIFY_ROLE) return null
        val cue = hint.cue.trim()
        return cue.ifBlank { null }
    }

    private fun loseRoute(message: String) {
        cueJob?.cancel()
        clearPrepared()
        output?.stopAndClear()
        output?.clearConfirmation()
        gate.onRouteLost()
        media?.deactivate()
        _state.update {
            it.copy(
                voiceAllowed = false,
                selected = null,
                busy = false,
                probeMessage = message,
                status = message,
            )
        }
        refreshDevices()
    }

    private fun ensureOutput() {
        if (output != null) return
        output = PrivateAudioOutput(
            getApplication(),
            onRouteLost = { viewModelScope.launch { onRouteLostFromSystem() } },
            onDevicesChanged = { viewModelScope.launch { refreshDevices() } },
        )
    }

    private fun ensureMedia() {
        if (media != null) return
        media = CueMediaSession(getApplication()) { requestCue() }
    }

    private fun HeardRole.toSpeaker(): SpeakerRole = when (this) {
        HeardRole.SPECIALIST -> SpeakerRole.SPECIALIST
        HeardRole.INTERLOCUTOR -> SpeakerRole.INTERLOCUTOR
        HeardRole.UNCLEAR -> SpeakerRole.UNCLEAR
    }

    private fun wordCount(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    private data class PreparedHint(
        val version: Int,
        val utteranceId: Int,
        val result: PipelineResult,
    )

    companion object {
        const val PROBE = "Проверка звука"
        @Volatile
        var cueScreenOpen: Boolean = false
    }
}
