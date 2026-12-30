package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
    Text("Запись сессии", style = MaterialTheme.typography.headlineSmall)
    Text("Учебная запись. Только вымышленный разговор.")
    if (state.consent) {
        Text("Запись сохранится на этом телефоне в зашифрованном виде, порциями. Звук для распознавания никуда не отправляется. Запись может идти до 90 минут, в том числе при погашенном экране.")
        Button(onClick = { session.start(hearing, resume = state.openSession) }) { Text("Согласен, начать запись") }
        OutlinedButton(onClick = session::cancelConsent) { Text("Отмена") }
    } else {
        if (state.openSession && !state.live.recording) {
            Text("Есть незавершённая запись. Её можно продолжить или удалить.")
        }
        Text("Записано: ${state.live.seconds / 60} мин ${state.live.seconds % 60} с.")
        Text("Размер файлов: ${state.live.bytes / 1024} КБ.")
        state.live.battery?.let { Text("Батарея: $it%.") }
        if (state.live.gaps > 0) Text("Отметок разрыва: ${state.live.gaps}.")
        Text("Отставание расшифровки: ${state.transcript.lagSeconds} с.")
        Text("Токены за расшифровку: 0. Звук распознаётся на телефоне.")
        if (state.transcript.status.isNotEmpty()) Text(state.transcript.status)
        state.transcript.lines.forEach { line ->
            val at = (line.atSamples / 16_000L).toInt()
            Text("${at / 60}:${"%02d".format(at % 60)} · ${line.role}: ${line.text.ifBlank { "…" }}")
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
