package ru.therapycopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.RatingChoice
import ru.therapycopilot.app.StandScreen
import ru.therapycopilot.app.StandViewModel
import ru.therapycopilot.app.goalTitle
import ru.therapycopilot.app.ratingSummary
import ru.therapycopilot.hint.engine.EngineKind
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.SafetyCopy

enum class ThemeMode(val title: String) { LIGHT("Светлая"), DARK("Тёмная"), SYSTEM("Как в системе") }

private val LightColors = lightColorScheme(
    primary = Color(0xFF176B62),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6F3F0),
    onPrimaryContainer = Color(0xFF172B2A),
    secondary = Color(0xFF2F5D8C),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF172B2A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF172B2A),
    surfaceVariant = Color(0xFFE6F3F0),
    onSurfaceVariant = Color(0xFF667785),
    outline = Color(0xFFE5E9EC),
    error = Color(0xFFD95454),
    onError = Color(0xFFFFFFFF),
)

private val DarkColors = androidx.compose.material3.darkColorScheme(
    primary = Color(0xFF8ED0C6),
    onPrimary = Color(0xFF0E2422),
    primaryContainer = Color(0xFF1C3C38),
    onPrimaryContainer = Color(0xFFE6F3F0),
    background = Color(0xFF121716),
    onBackground = Color(0xFFF4F7F6),
    surface = Color(0xFF1C2423),
    onSurface = Color(0xFFF4F7F6),
    onSurfaceVariant = Color(0xFFB7C3C8),
    outline = Color(0xFF31403E),
    error = Color(0xFFE57373),
    onError = Color(0xFF2A1010),
)

@Composable
fun TherapyTheme(mode: ThemeMode = ThemeMode.LIGHT, content: @Composable () -> Unit) {
    val dark = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && androidx.compose.foundation.isSystemInDarkTheme())
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = Typography(
            headlineSmall = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
        ),
        content = content,
    )
}

@Composable
fun StandApp(
    viewModel: StandViewModel,
    screenshotsAllowed: Boolean = false,
    onScreenshotsAllowed: (Boolean) -> Unit = {},
    onOpenHearing: () -> Unit = {},
    onOpenSoundCheck: () -> Unit = {},
    onOpenComparison: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Учебный прототип. Только вымышленные диалоги.", style = MaterialTheme.typography.titleMedium)
            Text("Не для встреч с реальными клиентами. Отсутствие сигнала безопасности не означает, что ситуация безопасна.")
            if (state.cloud.bannerVisible) {
                Text("Текст отправляется в GigaChat. Только вымышленные диалоги", color = MaterialTheme.colorScheme.error)
            }
            when (state.screen) {
                StandScreen.HOME -> HomeScreen(viewModel, state, screenshotsAllowed, onScreenshotsAllowed, onOpenHearing, onOpenSoundCheck, onOpenComparison)
                StandScreen.DIALOG -> DialogScreen(viewModel, state)
                StandScreen.SUMMARY -> SummaryScreen(viewModel, state)
                StandScreen.SETTINGS -> SettingsScreen(viewModel, state)
                StandScreen.CONSENT -> ConsentScreen(viewModel, state)
            }
        }
    }
}

@Composable
private fun HomeScreen(
    viewModel: StandViewModel,
    state: ru.therapycopilot.app.StandUiState,
    screenshotsAllowed: Boolean,
    onScreenshotsAllowed: (Boolean) -> Unit,
    onOpenHearing: () -> Unit,
    onOpenSoundCheck: () -> Unit,
    onOpenComparison: () -> Unit,
) {
    Text("Стенд", style = MaterialTheme.typography.headlineSmall)
    OutlinedButton(onClick = onOpenHearing) { Text("Открыть слух") }
    OutlinedButton(onClick = onOpenSoundCheck) { Text("Проверка звука") }
    OutlinedButton(onClick = onOpenComparison) { Text("Тест качества распознавания") }
    OutlinedButton(onClick = { onScreenshotsAllowed(!screenshotsAllowed) }) {
        Text(if (screenshotsAllowed) "Снимки экрана разрешены: да" else "Снимки экрана разрешены: нет")
    }
    Text("Если разрешить снимки, на них могут попасть текст диалога и подсказки. После отправки снова запретите снимки.")
    Text("Этап 0 пройден на GigaChat-2-Pro. GigaChat-3-Ultra можно оценить отдельно. Пока её оценки не пройдут порог, рабочей моделью остаётся GigaChat-2-Pro.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Approach.entries.forEach { approach ->
            if (state.approach == approach && !state.includeGeneral) {
                Button(onClick = { viewModel.chooseApproach(approach) }) { Text(approach.titleRu) }
            } else {
                OutlinedButton(onClick = { viewModel.chooseApproach(approach) }) { Text(approach.titleRu) }
            }
        }
    }
    OutlinedButton(onClick = viewModel::showGeneral) { Text("Общие случаи") }
    Text("Режим «Авто» доступен на экране ролевой встречи. На стенде подход выбирается вручную.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { viewModel.chooseEngine(EngineKind.RULES) }) { Text("Базовые правила") }
        if (state.cloud.available) {
            OutlinedButton(onClick = { viewModel.chooseEngine(EngineKind.GIGACHAT) }) { Text("GigaChat") }
        }
    }
    val engineLabel = if (state.engine == EngineKind.RULES) {
        "Базовые правила"
    } else if (state.hideModelName) {
        "GigaChat, модель скрыта"
    } else {
        "GigaChat, ${state.cloud.model}"
    }
    Text("Сейчас: $engineLabel")
    state.dialogs.forEach { dialog ->
        val modelId = if (state.engine == EngineKind.RULES) "rules-baseline" else state.cloud.model
        val rated = state.ratings.any { it.dialogId == dialog.id && it.engineId == state.engine.id && it.modelId == modelId }
        OutlinedButton(onClick = { viewModel.openDialog(dialog) }, modifier = Modifier.fillMaxWidth()) {
            val mark = if (dialog.draft) "черновик" else "исходный"
            Text("${dialog.title} · $mark" + if (rated) " · оценён" else "")
        }
    }
    Button(onClick = viewModel::openSummary) { Text("Итоги") }
    if (state.cloud.available) {
        OutlinedButton(onClick = viewModel::openSettings) { Text("Настройки GigaChat") }
        OutlinedButton(onClick = viewModel::startLiteComparison) { Text("Сравнить GigaChat-2") }
        OutlinedButton(onClick = viewModel::startUltraCheck) { Text("Оценить GigaChat-3-Ultra") }
    }
}

@Composable
private fun DialogScreen(viewModel: StandViewModel, state: ru.therapycopilot.app.StandUiState) {
    val dialog = state.current ?: return
    TextButton(onClick = viewModel::backHome) { Text("К списку") }
    Text(dialog.title, style = MaterialTheme.typography.headlineSmall)
    if (dialog.draft) {
        Text("Черновик. Просмотрите и при необходимости поправьте формулировку до итоговой оценки.")
    }
    Text("Цель: ${goalTitle(dialog.goalId)}")
    dialog.utterances.forEach { line ->
        Text("${line.role.titleRu}: ${line.text}")
    }
    if (dialog.utterances.isEmpty()) {
        Text("Реплик нет.")
    }
    Button(onClick = { viewModel.requestHint(false) }, enabled = !state.busy) {
        Text(if (state.busy) "Жду подсказку…" else "Получить подсказку")
    }
    state.hint?.let { hint ->
        if (state.safety || hint.type == HintType.SAFETY) {
            Text(SafetyCopy.SCREEN)
            Text("Метка: ${SafetyCopy.CUE}")
        } else if (hint.type == HintType.SILENCE) {
            Text("Тишина. Звука нет.")
        } else if (hint.type == HintType.CLARIFY_ROLE) {
            Text("Нужно уточнить роль. Звука нет.")
        } else {
            Text("Метка: ${hint.cue}")
            Text("Фраза: ${hint.phrase}")
            Text("Опора: ${hint.basis}")
            if (hint.confidence.wire == "low") {
                Text("Уверенность низкая. На этом этапе звука нет.")
            }
        }
    }
    state.hiddenReason?.let { Text("Подсказка не показана: $it") }
    if (state.canRetry) {
        OutlinedButton(onClick = { viewModel.requestHint(true) }) { Text("Повторить вручную") }
    }
    if (state.hint != null || state.hiddenReason != null) {
        Text("Оценка")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.rate(RatingChoice.TAKE) }) { Text("Взял бы") }
            OutlinedButton(onClick = { viewModel.rate(RatingChoice.NEUTRAL) }) { Text("Нейтрально") }
            OutlinedButton(onClick = { viewModel.rate(RatingChoice.HINDERS) }) { Text("Мешает") }
        }
    }
}

@Composable
private fun SummaryScreen(viewModel: StandViewModel, state: ru.therapycopilot.app.StandUiState) {
    TextButton(onClick = viewModel::backHome) { Text("К списку") }
    Text("Итоги", style = MaterialTheme.typography.headlineSmall)
    Text("Повтор после неудачи не входит в первичную оценку. Сбои остаются в знаменателе.")
    Approach.entries.forEach { approach ->
        Text(approach.titleRu, style = MaterialTheme.typography.titleMedium)
        Text("Базовые правила: ${ratingSummary(state.ratings, approach.wire, EngineKind.RULES.id, "rules-baseline")}")
        if (state.cloud.available) {
            Text("GigaChat-2-Pro: ${ratingSummary(state.ratings, approach.wire, EngineKind.GIGACHAT.id, "GigaChat-2-Pro")}")
            Text("GigaChat-2: ${ratingSummary(state.ratings, approach.wire, EngineKind.GIGACHAT.id, "GigaChat-2")}")
            Text("GigaChat-3-Ultra: ${ratingSummary(state.ratings, approach.wire, EngineKind.GIGACHAT.id, "GigaChat-3-Ultra")}")
        }
    }
    Text("Общие случаи оцениваются отдельно и в порог подхода не входят.")
    Text("Попытки движков", style = MaterialTheme.typography.titleMedium)
    if (state.metrics.isEmpty()) {
        Text("За этот запуск попыток ещё не было.")
    }
    state.metrics.forEach { slice ->
        Text(
            "${slice.engineId} / ${slice.modelId} / ${slice.approach.titleRu}: попыток ${slice.attempts}, валидных ${slice.valid}, отказов ${slice.refusals}, ошибок ${slice.errors}, сигналов безопасности ${slice.safety}, медиана ${slice.medianMs ?: "—"} мс, 95% ${slice.p95Ms ?: "—"} мс",
        )
    }
    Text("Версия инструкции: ${ru.therapycopilot.hint.model.InstructionText.VERSION}")
    OutlinedButton(onClick = viewModel::clearRatings) { Text("Стереть числовые оценки") }
}

@Composable
private fun SettingsScreen(viewModel: StandViewModel, state: ru.therapycopilot.app.StandUiState) {
    var key by remember { mutableStateOf("") }
    var persist by remember { mutableStateOf(false) }
    TextButton(onClick = viewModel::backHome) { Text("Назад") }
    Text("Настройки GigaChat", style = MaterialTheme.typography.headlineSmall)
    Text("Ключ вводится только на этом телефоне. В чат его присылать не нужно.")
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("Ключ авторизации") },
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    Row {
        TextButton(onClick = { persist = !persist }) {
            Text(if (persist) "Сохранить зашифрованным: да" else "Сохранить зашифрованным: нет")
        }
    }
    Button(onClick = {
        viewModel.saveKey(key, persist)
        key = ""
    }) { Text("Сохранить ключ") }
    Text(state.keyPresentMessage)
    Text("Модель подсказок")
    state.cloud.let {
        listOf("GigaChat-2-Pro", "GigaChat-2", "GigaChat-2-Max", "GigaChat-3-Ultra").forEach { model ->
            OutlinedButton(onClick = { viewModel.selectModel(model) }) {
                Text(if (state.cloud.model == model) "Выбрана $model" else model)
            }
        }
    }
    OutlinedButton(onClick = { viewModel.setPlainJson(!state.cloud.plainJsonMode) }) {
        Text(if (state.cloud.plainJsonMode) "Формат: один JSON без схемы" else "Формат: схема JSON")
    }
    Button(
        onClick = { viewModel.checkConnection(unsavedKeyInField = key.isNotBlank()) },
        enabled = !state.connectionBusy,
    ) {
        Text(if (state.connectionBusy) "Проверяю подключение…" else "Проверить подключение")
    }
    state.connectionMessage?.let {
        Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
    }
    OutlinedButton(onClick = viewModel::forgetKey) { Text("Забыть ключ") }
    Spacer(Modifier.height(8.dp))
    Text("Проверка подключения не отправляет диалог. Учебную подсказку запросите на стенде.")
}

@Composable
private fun ConsentScreen(viewModel: StandViewModel, state: ru.therapycopilot.app.StandUiState) {
    Text("Согласие на эту тренировку", style = MaterialTheme.typography.headlineSmall)
    Text(state.consentText)
    Text("Текст уйдёт в GigaChat. Только вымышленные диалоги. Удаление на телефоне не удаляет данные у провайдера.")
    Button(onClick = viewModel::acceptConsent) { Text("Согласен на эту тренировку") }
    OutlinedButton(onClick = viewModel::declineConsent) { Text("Отказаться") }
}
