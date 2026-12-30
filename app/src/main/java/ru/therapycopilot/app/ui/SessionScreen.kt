package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.SessionViewModel

@Composable
fun SessionScreen(session: SessionViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val engine = remember { ru.therapycopilot.app.hearing.RecognitionSettings(context).engine() }
    var showDiagnostics by remember { mutableStateOf(true) }
    var pendingSpeakerRole by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingSwap by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { session.refresh() }

    fun permitted(): Boolean {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notify = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return mic && notify
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) session.askConsent()
    }

    OutlinedButton(onClick = onBack, enabled = !state.live.recording) { Text("Назад") }
    Text("Запись сессии", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
    Text("Учебная запись. Только вымышленный разговор.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (state.consent) {
        Text("Запись сохранится на этом телефоне в зашифрованном виде, порциями. ${consentFor(engine)} Только вымышленный разговор. Запись может идти до 90 минут, в том числе при погашенном экране.")
        Button(onClick = { session.start(hearing, resume = state.openSession) }) { Text("Согласен, начать запись") }
        OutlinedButton(onClick = session::cancelConsent) { Text("Отмена") }
    } else {
        if (state.openSession && !state.live.recording) {
            Text("Есть незавершённая запись. Её можно продолжить или удалить.")
        }
        if (!state.live.recording && state.meetings.size > 1) {
            Text("Сохранённые встречи")
            state.meetings.forEach { meeting ->
                OutlinedButton(onClick = { session.openMeeting(meeting.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("${meeting.id}: ${meeting.samples / 16_000} с, реплик ${meeting.lines}")
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Записано: ${state.live.seconds / 60} мин ${state.live.seconds % 60} с.", style = MaterialTheme.typography.titleMedium)
                Text("Размер файлов: ${state.live.bytes / 1024} КБ.")
                state.live.battery?.let { Text("Батарея: $it%.") }
                if (state.live.gaps > 0) Text("Отметок разрыва: ${state.live.gaps}.")
                Text("Отставание расшифровки: ${lagText(state.transcript.lagSeconds)}")
                Text(engineLine(engine, state.speechTokens), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (state.transcript.status.isNotEmpty()) Text(state.transcript.status)
        OutlinedButton(onClick = { showDiagnostics = !showDiagnostics }) {
            Text(if (showDiagnostics) "Скрыть диагностику" else "Показать диагностику")
        }
        if (showDiagnostics) {
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Диагностика распознавания", style = MaterialTheme.typography.titleMedium)
                    Text("Движок: ${state.transcript.engine.ifBlank { engine.title }}")
                    Text(if (state.transcript.liveSession) "Показатели текущей записи" else "Показатели прошлой записи")
                    Text("Соединение: ${if (state.transcript.liveSession) state.transcript.connection.ifBlank { "нет данных" } else "нет данных"}")
                    Text("Задержка живого распознавания: ${lagText(state.transcript.lagSeconds)}")
                    Text("Задержка отправки: ${msText(state.transcript.sendLagMs)}")
                    Text("Задержка partial: ${msText(state.transcript.firstPartialMs)}")
                    Text("Задержка final: ${msText(state.transcript.finalLagMs)}")
                    Text("Задержка показа: ${msText(state.transcript.displayLagMs)}")
                    Text("Окончательных реплик: ${state.transcript.finalCount}")
                    Text("Сохранённых реплик: ${state.transcript.savedLines}")
                    Text("Восстановленных реплик: ${state.transcript.restoredLines}")
                    Text("Символов после загрузки: ${state.transcript.loadedChars}")
                    Text("Символов сохранено: ${state.transcript.savedChars}")
                    Text("Длительность аудио: ${state.transcript.audioSeconds} с")
                    Text("Последняя реплика: ${if (state.transcript.lastLineMs < 0) "нет данных" else "${state.transcript.lastLineMs} мс"}")
                    Text("Очередь: ${state.transcript.unsentSeconds} с")
                    Text("Поток: ${if (state.transcript.streamNumber == 0) "нет данных" else state.transcript.streamNumber}")
                    Text("Ошибок: ${state.transcript.errors}")
                    Text("Сходство с голосом специалиста: ${state.transcript.voiceSimilarity.ifBlank { "нет данных" }}")
                    Text("Голосовых групп: ${state.transcript.speakerGroups}")
                    Text("Текущий говорящий: ${state.transcript.currentSpeaker.ifBlank { "нет данных" }}")
                    Text("Анализ голоса: ${if (state.transcript.voiceBusy) "идёт" else "ожидание"}")
                    Text("Калибровка специалиста: ${if (state.transcript.calibrated) "есть" else "нет"}")
                    Text("Время отпечатка: ${state.transcript.embedMs} мс")
                    Text("Смен говорящего: ${state.transcript.speakerChanges}")
                    Text("Уточнение после паузы: ${state.transcript.refineStatus.ifBlank { "нет" }}")
                    Text("Неопределённых реплик: ${state.transcript.unknownLines}")
                    Text("Решение по голосу: ${state.transcript.voiceDecision.ifBlank { "нет данных" }}")
                    Text("Partial: ${state.transcript.partialCount}")
                    Text("Final: ${state.transcript.finalCount}")
                    Text("Final refinement получено: ${countText(state.transcript.refinementCount, state.transcript.liveSession)}")
                    Text("Final refinement применено: ${countText(state.transcript.refinementApplied, state.transcript.liveSession)}")
                    Text("Final refinement без реплики: ${countText(state.transcript.refinementMissed, state.transcript.liveSession)}")
                    Text("Сохранено нормализованных реплик: ${state.transcript.normalizedSaved}")
                    Text("Восстановлено нормализованных реплик: ${state.transcript.normalizedRestored}")
                    Text("Слов с временными метками: ${state.transcript.timedWords}")
                    Text("Голосовых отпечатков: ${state.transcript.embedCount}")
                    Text("Отображаемых реплик: ${state.transcript.shownLines}")
                    Text("Событий после декодирования: ${state.transcript.decodedEvents}")
                    Text("Реплик после обработки: ${state.transcript.processedLines}")
                    Text("События: ${state.transcript.eventTrace.ifBlank { "нет данных" }}")
                    Text("Самая длинная реплика: ${state.transcript.longestLineMs} мс")
                    Text(speechkitSettingsLine())
                    if (state.transcript.experiment.report.isNotBlank()) Text(state.transcript.experiment.report)
                    Text("Отчёт: ${state.transcript.report.ifBlank { "нет данных" }}")
                    OutlinedButton(onClick = {
                        val text = technicalReport(state.transcript)
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("диагностика", text))
                    }) { Text("Скопировать технический отчёт") }
                }
            }
        }
        if (state.transcript.experiment.lines.isNotEmpty()) {
            OutlinedButton(onClick = session::showLiveTranscript) { Text("Живая расшифровка") }
            OutlinedButton(onClick = session::showSpeakerTranscript) { Text("Расшифровка с разделением голосов") }
        }
        if (state.transcript.experiment.showSpeakers) {
            Text("Результат Yandex SpeechKit FULL_DATA. Роли специалиста и клиента здесь не назначаются.")
            state.transcript.experiment.lines.forEach { line ->
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${line.speaker} — ${line.time} · channel_tag ${line.channelTag}", style = MaterialTheme.typography.labelLarge)
                        Text(line.text)
                    }
                }
            }
        } else {
            var editingId by remember { mutableStateOf<String?>(null) }
            ru.therapycopilot.speech.TranscriptView.blocks(state.transcript.lines).forEach { block ->
                val line = state.transcript.lines.firstOrNull { it.id == block.lineIds.first() }
                val at = (block.atSamples / 16_000L).toInt()
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    val role = if (block.partial) "предварительно" else displaySpeaker(line?.speakerId.orEmpty(), line?.role.orEmpty(), line?.mixed == true)
                    Text(
                        "${at / 60}:${"%02d".format(at % 60)}  $role",
                        color = speakerColor(line?.speakerId.orEmpty(), line?.role.orEmpty(), block.partial),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !block.partial && block.lineIds.first().isNotBlank()) {
                            editingId = block.lineIds.first()
                        },
                    )
                    Text(
                        block.text.ifBlank { "…" },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (block.partial) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            val editing = state.transcript.lines.firstOrNull { it.id == editingId }
            if (editing != null) {
                SpeakerEditSheet(
                    line = editing,
                    onDismiss = { editingId = null },
                    onRole = { role -> session.correctRole(editing.id, role); editingId = null },
                    onSpeaker = { speaker -> session.correctSpeaker(editing.id, speaker); editingId = null },
                    onGroupRole = { speaker, role -> pendingSpeakerRole = speaker to role; editingId = null },
                    onSwap = { pendingSwap = true; editingId = null },
                )
            }
        }
        pendingSpeakerRole?.let { pending ->
            Text("Назначить эту роль всем репликам ${speakerTitle(pending.first)}?")
            Button(onClick = {
                session.assignSpeakerRole(pending.first, pending.second)
                pendingSpeakerRole = null
            }) { Text("Подтвердить") }
            OutlinedButton(onClick = { pendingSpeakerRole = null }) { Text("Отмена") }
        }
        if (pendingSwap) {
            Text("Поменять роли спикера 1 и спикера 2?")
            Button(onClick = {
                session.swapSpeakerRoles()
                pendingSwap = false
            }) { Text("Подтвердить") }
            OutlinedButton(onClick = { pendingSwap = false }) { Text("Отмена") }
        }
        if (state.transcript.experiment.confirm || state.transcript.experiment.confirmFixture) {
            Text("Аудиозапись будет повторно отправлена в Yandex SpeechKit. Возможна дополнительная оплата за распознавание.")
            Button(onClick = { if (state.transcript.experiment.confirmFixture) session.confirmFixture() else session.confirmFullData() }) { Text("Отправить фрагмент") }
            OutlinedButton(onClick = { if (state.transcript.experiment.confirmFixture) session.cancelFixture() else session.cancelFullData() }) { Text("Отмена") }
        }
        if (!state.transcript.experiment.running) {
            OutlinedButton(onClick = session::askFixture) { Text("Прогнать тестовый WAV") }
        }
        if (state.transcript.experiment.status.isNotEmpty()) Text(state.transcript.experiment.status)
        if (state.live.status.isNotEmpty()) Text(state.live.status)
        if (state.message.isNotEmpty()) Text(state.message)
        if (state.transcript.status.contains("согласие")) {
            Text("Текст реплик уйдёт в GigaChat только для определения ролей. Слова стенограммы не меняются.")
            Button(onClick = session::grantRoleConsent) { Text("Согласен на определение ролей") }
        }
        if (state.live.recording && state.live.paused) {
            Button(onClick = session::continueRecording) { Text("Продолжить запись") }
            OutlinedButton(onClick = session::stop) { Text("Завершить") }
            if (!state.transcript.experiment.running) {
                OutlinedButton(onClick = session::askFullData) { Text("Разделить голоса через Яндекс") }
            }
        } else if (state.live.recording) {
            Button(onClick = session::pause) { Text("Пауза") }
            OutlinedButton(onClick = session::stop) { Text("Завершить") }
        } else {
            Button(onClick = {
                if (permitted()) session.askConsent()
                else permission.launch(
                    buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.toTypedArray(),
                )
            }) { Text(if (state.openSession) "Продолжить запись" else "Начать запись") }
            if (state.openSession || state.live.seconds > 0) {
                OutlinedButton(onClick = session::delete) { Text("Удалить запись") }
            }
            if (state.live.seconds > 0 && !state.transcript.experiment.running) {
                OutlinedButton(onClick = session::askFullData) { Text("Разделить голоса через Яндекс") }
            }
        }
    }
}

private fun consentFor(engine: ru.therapycopilot.app.hearing.RecognitionEngine): String = when (engine) {
    ru.therapycopilot.app.hearing.RecognitionEngine.YANDEX -> "Звук для расшифровки отправляется в Yandex SpeechKit. Текст подсказки позже уйдёт в GigaChat только по кнопке."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGACHAT -> "Звук для расшифровки отправляется в GigaChat."
    ru.therapycopilot.app.hearing.RecognitionEngine.LOCAL -> "Звук расшифровывается на телефоне."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGAAM -> "Звук расшифровывается на телефоне через GigaAM и никуда не отправляется."
}

private fun countText(value: Int, live: Boolean): String = if (!live && value == 0) "нет данных" else value.toString()

private fun speechkitSettingsLine(): String {
    val numbers = if (ru.therapycopilot.speechkit.SpeechkitProto.LIVE_NORMALIZATION) "включена" else "выключена"
    val punctuation = if (ru.therapycopilot.speechkit.SpeechkitProto.LIVE_LITERATURE) "включена" else "выключена"
    return "Нормализация чисел: $numbers. Пунктуация literature_text: $punctuation. Конец фразы: ${ru.therapycopilot.speechkit.SpeechkitProto.LIVE_EOU}."
}

private fun technicalReport(state: ru.therapycopilot.app.hearing.TranscriptLiveState): String {
    fun n(value: Int) = if (value < 0) "нет данных" else value.toString()
    return listOf(
        "сессия=${if (state.liveSession) "текущая" else "прошлая"}",
        "движок=${state.engine.ifBlank { "нет данных" }}",
        "соединение=${if (state.liveSession) state.connection.ifBlank { "нет данных" } else "нет данных"}",
        "задержка=${n(state.lagSeconds)}",
        "отправка=${n(state.sendLagMs)}",
        "partial_мс=${n(state.firstPartialMs)}",
        "final_мс=${n(state.finalLagMs)}",
        "показ_мс=${n(state.displayLagMs)}",
        "сохранено=${state.savedLines}",
        "восстановлено=${state.restoredLines}",
        "символы_сохранены=${state.savedChars}",
        "символы_загружены=${state.loadedChars}",
        "refinement=${state.refinementCount}",
        "refinement_применено=${state.refinementApplied}",
        "refinement_нет_реплики=${state.refinementMissed}",
        "нормализовано_сохранено=${state.normalizedSaved}",
        "нормализовано_восстановлено=${state.normalizedRestored}",
        "событий=${state.decodedEvents}",
        "после_обработки=${state.processedLines}",
        "события=${state.eventTrace.ifBlank { "нет данных" }}",
        "аудио_с=${state.audioSeconds}",
        "загрузка_мс=${state.modelLoadMs}",
        "обработано_с=${state.processedSeconds}",
        "очередь_с=${state.unsentSeconds}",
        "partial_распознавание_мс=${state.partialMs}",
        "final_распознавание_мс=${state.finalMs}",
        "фрагменты=${state.finalCount}",
        "слова=${state.words}",
        "память_мб=${state.memoryMb}",
        "тепло=${state.thermal.ifBlank { "нет данных" }}",
        "пропуски=${state.skippedSamples}",
        "ошибки=${state.errors}",
        speechkitSettingsLine(),
        state.report,
        state.experiment.report,
    ).filter { it.isNotBlank() }.joinToString("; ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerEditSheet(
    line: ru.therapycopilot.speech.TranscriptLine,
    onDismiss: () -> Unit,
    onRole: (String) -> Unit,
    onSpeaker: (String) -> Unit,
    onGroupRole: (String, String) -> Unit,
    onSwap: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Эта реплика", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { onRole("специалист") }, modifier = Modifier.fillMaxWidth()) { Text("Специалист") }
            OutlinedButton(onClick = { onRole("клиент") }, modifier = Modifier.fillMaxWidth()) { Text("Клиент") }
            OutlinedButton(onClick = { onRole("неясно") }, modifier = Modifier.fillMaxWidth()) { Text("Не определено") }
            OutlinedButton(onClick = { onSpeaker("SPEAKER_1") }, modifier = Modifier.fillMaxWidth()) { Text("Это спикер 1") }
            OutlinedButton(onClick = { onSpeaker("SPEAKER_2") }, modifier = Modifier.fillMaxWidth()) { Text("Это спикер 2") }
            if (line.speakerId == "SPEAKER_1" || line.speakerId == "SPEAKER_2") {
                Text("Вся группа ${speakerTitle(line.speakerId)}")
                OutlinedButton(onClick = { onGroupRole(line.speakerId, "специалист") }, modifier = Modifier.fillMaxWidth()) { Text("Назначить специалистом") }
                OutlinedButton(onClick = { onGroupRole(line.speakerId, "клиент") }, modifier = Modifier.fillMaxWidth()) { Text("Назначить клиентом") }
                OutlinedButton(onClick = onSwap, modifier = Modifier.fillMaxWidth()) { Text("Поменять роли спикеров") }
            }
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) { Text("Закрыть") }
        }
    }
}

private fun lagText(seconds: Int): String = if (seconds < 0) "нет данных" else "$seconds с"

private fun msText(ms: Int): String = if (ms < 0) "нет данных" else "$ms мс"

private fun readableParagraphs(text: String): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return listOf("…")
    val parts = clean.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
    return parts.ifEmpty { listOf(clean) }
}

private fun speakerTitle(speakerId: String): String = when (speakerId) {
    "SPEAKER_1" -> "Спикер 1"
    "SPEAKER_2" -> "Спикер 2"
    else -> "Не определено"
}

private fun displaySpeaker(speakerId: String, role: String, mixed: Boolean): String {
    if (mixed) return "Смешанная реплика"
    if (role == "специалист") return "Специалист"
    if (role == "клиент" || role == "собеседник") return "Клиент"
    return speakerTitle(speakerId)
}

private fun displayRole(role: String): String = when (role) {
    "специалист" -> "Специалист"
    "собеседник", "клиент" -> "Клиент"
    else -> "Не определено"
}

@androidx.compose.runtime.Composable
private fun roleColor(role: String, partial: Boolean): androidx.compose.ui.graphics.Color = when {
    partial -> MaterialTheme.colorScheme.onSurfaceVariant
    role == "специалист" -> androidx.compose.ui.graphics.Color(0xFF1F4E79)
    role == "клиент" || role == "собеседник" -> androidx.compose.ui.graphics.Color(0xFF2E7D4F)
    else -> androidx.compose.ui.graphics.Color(0xFF6B6B6B)
}

@androidx.compose.runtime.Composable
private fun speakerColor(speakerId: String, role: String, partial: Boolean): androidx.compose.ui.graphics.Color = when {
    partial -> MaterialTheme.colorScheme.onSurfaceVariant
    role == "специалист" || role == "клиент" -> roleColor(role, false)
    speakerId == "SPEAKER_1" -> androidx.compose.ui.graphics.Color(0xFF1F4E79)
    speakerId == "SPEAKER_2" -> androidx.compose.ui.graphics.Color(0xFF2E7D4F)
    else -> androidx.compose.ui.graphics.Color(0xFF6B6B6B)
}

private fun engineLine(engine: ru.therapycopilot.app.hearing.RecognitionEngine, tokens: Int): String = when (engine) {
    ru.therapycopilot.app.hearing.RecognitionEngine.YANDEX -> "Расшифровка идёт через Yandex SpeechKit."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGACHAT -> "Токены за расшифровку: $tokens. Звук отправляется в GigaChat."
    ru.therapycopilot.app.hearing.RecognitionEngine.LOCAL -> "Расшифровка идёт на телефоне."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGAAM -> "Расшифровка идёт на телефоне через GigaAM."
}
