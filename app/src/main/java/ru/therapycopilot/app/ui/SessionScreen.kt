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
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.SessionViewModel

@Composable
fun SessionScreen(session: SessionViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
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
        Text("Запись сохранится на этом телефоне в зашифрованном виде, порциями. Звук для расшифровки отправляется в GigaChat. Только вымышленный разговор. Запись может идти до 90 минут, в том числе при погашенном экране.")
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
                Text("Токены за расшифровку: ${state.speechTokens}. Звук отправляется в GigaChat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (state.transcript.status.isNotEmpty()) Text(state.transcript.status)
        state.transcript.lines.forEach { line ->
            val at = (line.atSamples / 16_000L).toInt()
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${at / 60}:${"%02d".format(at % 60)} · ${line.role}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(line.text.ifBlank { "…" })
                    if (line.note.isNotBlank()) Text(line.note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (state.live.status.isNotEmpty()) Text(state.live.status)
        if (state.message.isNotEmpty()) Text(state.message)
        if (state.live.recording) {
            Button(onClick = session::stop) { Text("Остановить") }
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
