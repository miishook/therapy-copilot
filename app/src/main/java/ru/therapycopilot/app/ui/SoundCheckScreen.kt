package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.MicSource
import ru.therapycopilot.app.hearing.SoundCheckPhase
import ru.therapycopilot.app.hearing.SoundCheckViewModel
import ru.therapycopilot.audio.InputPolicy

@Composable
fun SoundCheckScreen(check: SoundCheckViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val state by check.state.collectAsStateWithLifecycle()
    val hearingState by hearing.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val busy = state.phase != SoundCheckPhase.IDLE

    fun start() {
        val wanted = hearing.state.value.selectedInput
        hearing.refreshInputs()
        val now = hearing.state.value
        if (wanted != null && InputPolicy.external(wanted.type) && now.selectedInput?.id != wanted.id) {
            check.showMessage("Внешний микрофон ${wanted.name} сейчас не найден. Проверьте выбор и нажмите ещё раз.")
            return
        }
        check.record(now.source, now.selectedInput)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else check.showMessage("Без разрешения на микрофон запись невозможна.")
    }

    BackHandler(onBack = onBack)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) check.stop() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            check.clear()
        }
    }
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    OutlinedButton(onClick = onBack) { Text("Назад") }
    Text("Проверка звука", style = MaterialTheme.typography.headlineSmall)
    Text("Приложение запишет 20 секунд так же, как для распознавания, и сразу проиграет запись. Звук хранится только в памяти и стирается при выходе с экрана.")
    if (ru.therapycopilot.app.BuildConfig.LAB) {
        Text("После воспроизведения GigaChat распознает запись.")
        RecognitionStatus()
    }
    if (busy) {
        Button(onClick = check::stop) { Text("Остановить") }
        Text(if (state.phase == SoundCheckPhase.RECOGNIZING) state.status else "${state.status} Осталось ${state.secondsLeft} с.")
    } else {
        Button(onClick = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                start()
            } else {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }) { Text("Записать 20 секунд") }
        if (state.hasAudio) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = check::play) { Text("Проиграть") }
                OutlinedButton(onClick = check::clear) { Text("Стереть") }
            }
        }
        Text(state.status)
    }
    if (state.details.isNotBlank()) Text(state.details)
    if (state.transcript.isNotBlank()) Text(state.transcript)
    Text("Звук идёт в подключённые наушники, а без них — в динамик телефона.")

    Text("Источник звука")
    val wireless = hearingState.selectedInput?.let { InputPolicy.wirelessBluetooth(it.type) } == true
    if (wireless) {
        Text("Для беспроводного микрофона всегда используется VOICE_COMMUNICATION.")
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MicSource.entries.forEach { source ->
                OutlinedButton(onClick = { hearing.setSource(source) }, enabled = !busy) {
                    Text(if (hearingState.source == source) "Выбран ${source.titleRu}" else source.titleRu)
                }
            }
        }
    }
    MicPicker(hearing, enabled = !busy && !hearingState.live.recording)
}
