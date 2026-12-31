package ru.therapycopilot.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.GigaamViewModel

@Composable
fun GigaamScreen(model: GigaamViewModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.recognize(uri)
    }
    OutlinedButton(onClick = onBack) { Text("Назад") }
    Text("GigaAM — локальное распознавание")
    Text("Эксперимент. Звук никуда не отправляется. Модель скачивается отдельно и в APK не входит.")
    Text(state.status)
    Text(if (state.status.startsWith("Распознаю") || state.status.startsWith("Распознавание") || state.status.startsWith("Обработка")) "Обработано: ${state.progress}%" else "Загрузка: ${state.progress}%")
    Button(onClick = model::download, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Скачать модель") }
    OutlinedButton(onClick = model::deleteModel, enabled = !state.busy && state.ready, modifier = Modifier.fillMaxWidth()) { Text("Удалить модель") }
    Button(
        onClick = { picker.launch(arrayOf("audio/wav", "audio/x-wav", "audio/*")) },
        enabled = state.ready && !state.busy,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Выбрать аудиофайл") }
    if (state.busy) OutlinedButton(onClick = model::cancel, modifier = Modifier.fillMaxWidth()) { Text("Отменить обработку") }
    if (state.text.isNotBlank()) {
        Text(state.text)
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("gigaam", state.text))
        }) { Text("Скопировать весь текст") }
    }
    OutlinedButton(onClick = {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("gigaam-диагностика", state.diagnostics.ifBlank { "нет данных" }))
    }) { Text("Скопировать диагностику") }
    if (state.diagnostics.isNotBlank()) Text(state.diagnostics)
}
