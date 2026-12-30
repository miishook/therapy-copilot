package ru.therapycopilot.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.CheckPhase
import ru.therapycopilot.app.hearing.CheckViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.speech.ComparisonScript

@Composable
fun CheckScreen(check: CheckViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val state by check.state.collectAsStateWithLifecycle()
    val hearingState by hearing.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) check.load(uri)
    }
    BackHandler(onBack = onBack)
    DisposableEffect(Unit) {
        onDispose { check.clear() }
    }

    OutlinedButton(onClick = onBack) { Text("Назад") }
    Text("Проверка записи", style = MaterialTheme.typography.headlineSmall)
    Text("Можно загрузить аудиофайл или вставить текст диалога. Звук остаётся в памяти и никуда не отправляется. Распознаёт телефон.")
    OutlinedTextField(
        value = state.pasted,
        onValueChange = check::setPasted,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Текст диалога или текст записи") },
        minLines = 4,
    )
    OutlinedButton(onClick = check::showPasted, enabled = state.phase == CheckPhase.IDLE) { Text("Показать вставленный текст") }
    OutlinedButton(
        onClick = { check.setPasted(ComparisonScript.text) },
        enabled = state.phase == CheckPhase.IDLE,
    ) { Text("Подставить контрольный текст") }
    Button(
        onClick = { picker.launch(arrayOf("audio/*")) },
        enabled = state.phase == CheckPhase.IDLE && hearingState.modelsReady,
    ) { Text("Загрузить аудиофайл") }
    if (!hearingState.modelsReady) Text(hearingState.modelMessage)
    if (state.phase == CheckPhase.WORKING) {
        OutlinedButton(onClick = check::cancel) { Text("Остановить") }
    }
    if (state.status.isNotEmpty()) Text(state.status)
    if (state.report.isNotEmpty()) Text(state.report)
    if (state.transcript.isNotEmpty()) Text(state.transcript)
}
