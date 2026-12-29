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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import ru.therapycopilot.app.hearing.MicSource
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.CloudSpeechRouter
import ru.therapycopilot.speech.ComparisonScript
import ru.therapycopilot.speech.RecognitionMode

@Composable
private fun CloudBanner() {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
        Text(CloudSpeechRuntime.BANNER, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(10.dp))
    }
}

@Composable
private fun GigaModelPicker(models: List<String>, selected: String, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        models.forEach { model ->
            FilterChip(selected = model == selected, enabled = enabled, onClick = { CloudSpeechRuntime.selectModel(model) }, label = { Text(model) })
        }
    }
}

@Composable
fun RecognitionPicker() {
    val context = LocalContext.current
    val cloud = remember { CloudSpeechRuntime.get(context) }
    if (!cloud.available) return
    val state by CloudSpeechRuntime.state.collectAsStateWithLifecycle()
    var missing by remember { mutableStateOf("") }
    Text("Распознавание: ${state.mode.titleRu}", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RecognitionMode.entries.forEach { mode ->
            FilterChip(
                selected = state.mode == mode,
                onClick = {
                    if (cloud.hasKey(mode)) {
                        missing = ""
                        CloudSpeechRuntime.select(mode)
                    } else {
                        missing = "Сначала введите ключ ${mode.titleRu} в настройках на стенде."
                    }
                },
                label = { Text(mode.titleRu) },
            )
        }
    }
    if (missing.isNotEmpty()) Text(missing)
    if (state.mode != RecognitionMode.PHONE) {
        CloudBanner()
        if (state.mode == RecognitionMode.GIGACHAT) GigaModelPicker(cloud.gigaModels, state.gigaModel, enabled = true)
        if (state.lagging) Text(CloudSpeechRouter.LAG_NOTE, color = MaterialTheme.colorScheme.error)
        if (state.note.isNotEmpty()) Text(state.note)
    }
}

@Composable
fun DeepSeekSettings() {
    val context = LocalContext.current
    val cloud = remember { CloudSpeechRuntime.get(context) }
    if (!cloud.available) return
    var key by remember { mutableStateOf("") }
    var persist by remember { mutableStateOf(false) }
    var message by remember {
        mutableStateOf(if (cloud.hasKey(RecognitionMode.DEEPSEEK)) "Ключ DeepSeek есть." else "Ключа DeepSeek нет.")
    }
    Text("Ключ DeepSeek", style = MaterialTheme.typography.headlineSmall)
    Text("Нужен только для распознавания речи. Подсказки по-прежнему делает GigaChat.")
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("API-ключ DeepSeek") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    TextButton(onClick = { persist = !persist }) {
        Text(if (persist) "Сохранить зашифрованным: да" else "Сохранить зашифрованным: нет")
    }
    Button(
        enabled = key.isNotBlank(),
        onClick = {
            cloud.saveDeepSeekKey(key, persist)
            key = ""
            message = if (persist) "Ключ DeepSeek сохранён на этом телефоне." else "Ключ DeepSeek хранится только до закрытия приложения."
        },
    ) { Text("Сохранить ключ DeepSeek") }
    Text(message)
    OutlinedButton(onClick = {
        cloud.forgetDeepSeekKey()
        message = "Ключ DeepSeek забыт."
    }) { Text("Забыть ключ DeepSeek") }
}

@Composable
fun ComparisonScreen(compare: ComparisonViewModel, hearing: HearingViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val cloud = remember { CloudSpeechRuntime.get(context) }
    val state by compare.state.collectAsStateWithLifecycle()
    val choice by CloudSpeechRuntime.state.collectAsStateWithLifecycle()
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
    Text("Сравнение распознавания", style = MaterialTheme.typography.headlineSmall)
    CloudBanner()
    when (state.phase) {
        ComparisonPhase.IDLE -> {
            Text("Прочитайте контрольный текст вслух с рабочего расстояния. На это есть одна минута. Одна и та же запись пройдёт через телефон, GigaChat и DeepSeek.")
            val absent = listOf(RecognitionMode.GIGACHAT, RecognitionMode.DEEPSEEK).filter { !cloud.hasKey(it) }
            if (absent.isNotEmpty()) Text("Нет ключа: ${absent.joinToString { it.titleRu }}. Этот вариант будет пропущен.")
            GigaModelPicker(cloud.gigaModels, choice.gigaModel, enabled = true)
            Button(
                enabled = hearingState.modelsReady,
                onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        start()
                    } else {
                        permission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
            ) { Text("Начать сравнение") }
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
                val title = when (run.mode) {
                    RecognitionMode.PHONE -> "На телефоне"
                    RecognitionMode.GIGACHAT -> choice.gigaModel
                    RecognitionMode.DEEPSEEK -> "DeepSeek"
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
                val rate = run.errorRate
                if (rate == null) {
                    Text(run.error.orEmpty())
                } else {
                    Text("Ошибок по словам: ${"%.1f".format(rate * 100)}%")
                    Text("Время ответа: ${seconds(run.averageMs)} на кусок, ${seconds(run.totalMs)} всего")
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

private fun seconds(ms: Long): String = "%.1f с".format(ms / 1000.0)
