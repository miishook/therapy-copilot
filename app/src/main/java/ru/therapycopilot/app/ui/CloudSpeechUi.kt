package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.CloudSpeechRuntime
import ru.therapycopilot.app.hearing.ComparisonPhase
import ru.therapycopilot.app.hearing.ComparisonViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.LiveUtterance
import ru.therapycopilot.app.hearing.MicSource
import ru.therapycopilot.app.hearing.SpeechModule
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.ComparisonScript

@Composable
fun UtteranceNote(line: LiveUtterance) {
    if (!ru.therapycopilot.app.BuildConfig.LAB) return
    Text(
        SpeechModule.note(line.latencyMs, line.tokens, line.fallback),
        style = MaterialTheme.typography.bodySmall,
        color = if (line.fallback.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun CloudBanner() {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
        Text(CloudSpeechRuntime.BANNER, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(10.dp))
    }
}

/** Shows on screens that use sound: banner, model, queue and token use. */
@Composable
fun RecognitionStatus(hearing: HearingViewModel? = null) {
    val context = LocalContext.current
    val cloud = remember { CloudSpeechRuntime.get(context) }
    if (!cloud.available) return
    val usage by CloudSpeechRuntime.state.collectAsStateWithLifecycle()
    if (usage.hasKey) {
        CloudBanner()
        Text("Распознаёт ${usage.model}.", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("Нет ключа GigaChat, поэтому распознаёт телефон. Ключ вводится на стенде в настройках GigaChat.", color = MaterialTheme.colorScheme.error)
    }
    if (hearing != null) {
        val state by hearing.state.collectAsStateWithLifecycle()
        if (state.live.pendingSpeech > 1) Text("Распознавание отстаёт: в очереди ${state.live.pendingSpeech}", color = MaterialTheme.colorScheme.error)
    }
    Text("Токены за сессию: распознавание ${usage.speechTokens}, подсказки ${usage.hintTokens}.", style = MaterialTheme.typography.bodySmall)
}

@Composable
fun RecognitionModelPicker() {
    val context = LocalContext.current
    val cloud = remember { CloudSpeechRuntime.get(context) }
    if (!cloud.available) return
    val usage by CloudSpeechRuntime.state.collectAsStateWithLifecycle()
    Text("Модель распознавания")
    cloud.recognitionModels.forEach { model ->
        OutlinedButton(onClick = { CloudSpeechRuntime.selectModel(model) }) {
            Text(if (model == usage.model) "Выбрана $model" else model)
        }
    }
}

@Composable
fun ComparisonScreen(compare: ComparisonViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by compare.state.collectAsStateWithLifecycle()
    val hearingState by hearing.state.collectAsStateWithLifecycle()
    val idle = state.phase == ComparisonPhase.IDLE

    fun start() {
        val wanted = hearing.state.value.selectedInput
        hearing.refreshInputs()
        val now = hearing.state.value
        if (wanted != null && InputPolicy.external(wanted.type) && now.selectedInput?.id != wanted.id) {
            compare.showMessage("Внешний микрофон ${wanted.name} сейчас не найден. Проверьте выбор и нажмите ещё раз.")
            return
        }
        compare.start(now.source, now.selectedInput)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else compare.showMessage("Без разрешения на микрофон запись невозможна.")
    }
    BackHandler(onBack = onBack)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && compare.state.value.phase == ComparisonPhase.RECORDING) compare.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            compare.clear()
        }
    }
    DisposableEffect(idle) {
        view.keepScreenOn = !idle
        onDispose { view.keepScreenOn = false }
    }

    OutlinedButton(onClick = onBack) { Text("Назад") }
    Text("Тест качества распознавания", style = MaterialTheme.typography.headlineSmall)
    RecognitionStatus()
    when (state.phase) {
        ComparisonPhase.IDLE -> {
            Text("Прочитайте контрольный текст вслух с рабочего расстояния. На это есть одна минута. Одна и та же запись пройдёт через GigaChat и через телефон.")
            RecognitionModelPicker()
            Button(
                enabled = hearingState.modelsReady,
                onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        start()
                    } else {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
            ) { Text("Начать тест") }
            if (!hearingState.modelsReady) Text(hearingState.modelMessage)
        }
        ComparisonPhase.RECORDING -> {
            Button(onClick = compare::finishReading) { Text("Я дочитал") }
            OutlinedButton(onClick = compare::cancel) { Text("Отмена") }
        }
        ComparisonPhase.RUNNING -> OutlinedButton(onClick = compare::cancel) { Text("Отмена") }
    }
    if (state.status.isNotEmpty()) {
        Text(if (state.phase == ComparisonPhase.RECORDING) "${state.status} Осталось ${state.secondsLeft} с." else state.status)
    }
    if (state.summary.isNotEmpty()) Text(state.summary)
    state.runs.forEach { run ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(run.label, style = MaterialTheme.typography.titleMedium)
                val rate = run.errorRate
                if (rate == null) {
                    Text(run.error.orEmpty())
                } else {
                    Text("Ошибок по словам: ${"%.1f".format(rate * 100)}%")
                    Text("Время ответа: ${"%.1f".format(run.averageMs / 1000.0)} с на кусок, ${"%.1f".format(run.totalMs / 1000.0)} с всего")
                    Text(run.text.ifEmpty { "Пустой ответ." }, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (state.phase != ComparisonPhase.RUNNING) Text(ComparisonScript.text)
    if (idle) {
        if (hearingState.selectedInput?.let { InputPolicy.wirelessBluetooth(it.type) } != true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MicSource.entries.forEach { source ->
                    FilterChip(selected = hearingState.source == source, onClick = { hearing.setSource(source) }, label = { Text(source.titleRu) })
                }
            }
        }
        MicPicker(hearing, enabled = !hearingState.live.recording)
    }
}
