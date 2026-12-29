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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ru.therapycopilot.app.hearing.CloudSpeechRuntime
import ru.therapycopilot.app.hearing.ComparisonPhase
import ru.therapycopilot.app.hearing.ComparisonViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.LiveUtterance
import ru.therapycopilot.app.hearing.MicSource
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.ComparisonScript

fun utteranceNote(line: LiveUtterance): String {
    if (!line.onPhone && line.tokens == null && line.reason.isEmpty()) return ""
    val delay = " · ${"%.1f".format(line.latencyMs / 1000.0)} с"
    val phone = if (line.onPhone) " · распознано на телефоне" + (if (line.reason.isNotEmpty()) ": ${line.reason}" else "") else ""
    val tokens = line.tokens?.let { " · $it ток." } ?: ""
    return delay + phone + tokens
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
    val live = hearing?.state?.collectAsStateWithLifecycle()?.value?.live
    var hintTokens by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            hintTokens = cloud.hintTokens()
            delay(1_000)
        }
    }
    CloudBanner()
    Text("Распознаёт ${cloud.recognitionModel()}.", style = MaterialTheme.typography.bodySmall)
    if (live != null) {
        if (live.pendingSpeech > 1) Text("Распознавание отстаёт: в очереди ${live.pendingSpeech}", color = MaterialTheme.colorScheme.error)
        Text(
            "Токены за запись: распознавание ${live.speechTokens}, подсказки $hintTokens.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
fun RecognitionModelPicker() {
    val context = LocalContext.current
    val cloud = remember { CloudSpeechRuntime.get(context) }
    if (!cloud.available) return
    var selected by remember { mutableStateOf(cloud.recognitionModel()) }
    Text("Модель распознавания")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cloud.recognitionModels.forEach { model ->
            FilterChip(
                selected = model == selected,
                onClick = {
                    cloud.selectRecognitionModel(model)
                    selected = model
                },
                label = { Text(model) },
            )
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
    CloudBanner()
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
