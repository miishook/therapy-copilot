package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Записано: ${state.live.seconds / 60} мин ${state.live.seconds % 60} с.", style = MaterialTheme.typography.titleMedium)
                Text("Размер файлов: ${state.live.bytes / 1024} КБ.")
                state.live.battery?.let { Text("Батарея: $it%.") }
                if (state.live.gaps > 0) Text("Отметок разрыва: ${state.live.gaps}.")
                Text("Отставание расшифровки: ${state.transcript.lagSeconds} с.")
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
                    Text("Соединение: ${state.transcript.connection.ifBlank { "нет данных" }}")
                    Text("Задержка живого распознавания: ${state.transcript.lagSeconds} с")
                    Text("Очередь: ${state.transcript.unsentSeconds} с")
                    Text("Поток: ${if (state.transcript.streamNumber == 0) "нет данных" else state.transcript.streamNumber}")
                    Text("Ошибок: ${state.transcript.errors}")
                    Text("Сходство с голосом специалиста: ${state.transcript.voiceSimilarity.ifBlank { "нет данных" }}")
                    Text("Отчёт: ${state.transcript.report.ifBlank { "нет данных" }}")
                    OutlinedButton(onClick = {
                        val text = "движок=${state.transcript.engine}; соединение=${state.transcript.connection}; задержка=${state.transcript.lagSeconds}; очередь=${state.transcript.unsentSeconds}; поток=${state.transcript.streamNumber}; смены=${state.transcript.plannedRotations}; переподключения=${state.transcript.reconnects}; ошибки=${state.transcript.errors}; пропуски=${state.transcript.gaps}; ${state.transcript.report}"
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("диагностика", text))
                    }) { Text("Скопировать технический отчёт") }
                }
            }
        }
        state.transcript.lines.forEach { line ->
            val at = (line.atSamples / 16_000L).toInt()
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val role = if (line.partial) "предварительно" else displayRole(line.role)
                    Text("${at / 60}:${"%02d".format(at % 60)} · $role", color = roleColor(line.role, line.partial), style = MaterialTheme.typography.labelLarge)
                    if (!line.partial && line.id.isNotBlank()) {
                        androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { session.correctRole(line.id, "специалист") }) { Text("Специалист") }
                            OutlinedButton(onClick = { session.correctRole(line.id, "клиент") }) { Text("Клиент") }
                            OutlinedButton(onClick = { session.correctRole(line.id, "неясно") }) { Text("Не определено") }
                        }
                    }
                    Text(
                        line.text.ifBlank { "…" },
                        color = if (line.partial) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    if (line.note.isNotBlank()) Text(line.note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (state.live.status.isNotEmpty()) Text(state.live.status)
        if (state.message.isNotEmpty()) Text(state.message)
        if (state.transcript.status.contains("согласие")) {
            Text("Текст реплик уйдёт в GigaChat только для определения ролей. Слова стенограммы не меняются.")
            Button(onClick = session::grantRoleConsent) { Text("Согласен на определение ролей") }
        }
        if (state.live.recording && state.live.paused) {
            Button(onClick = session::continueRecording) { Text("Продолжить запись") }
            OutlinedButton(onClick = session::stop) { Text("Завершить") }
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
        }
    }
}

private fun consentFor(engine: ru.therapycopilot.app.hearing.RecognitionEngine): String = when (engine) {
    ru.therapycopilot.app.hearing.RecognitionEngine.YANDEX -> "Звук для расшифровки отправляется в Yandex SpeechKit. Текст подсказки позже уйдёт в GigaChat только по кнопке."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGACHAT -> "Звук для расшифровки отправляется в GigaChat."
    ru.therapycopilot.app.hearing.RecognitionEngine.LOCAL -> "Звук расшифровывается на телефоне."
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

private fun engineLine(engine: ru.therapycopilot.app.hearing.RecognitionEngine, tokens: Int): String = when (engine) {
    ru.therapycopilot.app.hearing.RecognitionEngine.YANDEX -> "Расшифровка идёт через Yandex SpeechKit."
    ru.therapycopilot.app.hearing.RecognitionEngine.GIGACHAT -> "Токены за расшифровку: $tokens. Звук отправляется в GigaChat."
    ru.therapycopilot.app.hearing.RecognitionEngine.LOCAL -> "Расшифровка идёт на телефоне."
}
