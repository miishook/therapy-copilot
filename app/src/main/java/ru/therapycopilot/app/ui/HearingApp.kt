package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.cue.CueViewModel
import ru.therapycopilot.app.hearing.CaptureMode
import ru.therapycopilot.app.hearing.HearingScreen
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.MicSource
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.speech.CalibrationScript
import ru.therapycopilot.speech.HeardRole

@Composable
fun HearingApp(
    viewModel: HearingViewModel,
    cueViewModel: CueViewModel,
    screenshotsAllowed: Boolean,
    onScreenshotsAllowed: (Boolean) -> Unit,
    onBackToStand: () -> Unit,
    onOpenMeeting: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingMode by remember { mutableStateOf<CaptureMode?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val mic = granted[Manifest.permission.RECORD_AUDIO] == true
        val mode = pendingMode
        pendingMode = null
        viewModel.refreshInputs()
        if (mic && mode != null) viewModel.start(mode)
    }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshInputs()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            viewModel.refreshInputs()
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importArchive(uri)
    }

    fun startWithPermission(mode: CaptureMode) {
        val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notifyGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (micGranted && notifyGranted) {
            viewModel.start(mode)
        } else {
            pendingMode = mode
            val needed = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    Text("Слух. Учебная запись. Звук не сохраняется.")
    when (state.screen) {
        HearingScreen.HOME -> {
            OutlinedButton(onClick = onBackToStand) { Text("К стенду") }
            OutlinedButton(onClick = { onScreenshotsAllowed(!screenshotsAllowed) }) {
                Text(if (screenshotsAllowed) "Снимки экрана разрешены: да" else "Снимки экрана разрешены: нет")
            }
            Text(state.modelMessage)
            Text(if (state.printReady) "Отпечаток голоса есть." else "Отпечатка голоса ещё нет.")
            CorrectionToggle(viewModel)
            MicPicker(viewModel, enabled = !state.live.recording)
            Button(onClick = { importLauncher.launch(arrayOf("application/zip")) }) { Text("Импортировать архив модели") }
            Button(onClick = { viewModel.open(HearingScreen.ENROLL) }, enabled = state.modelsReady) { Text("Записать голос специалиста") }
            Button(onClick = { viewModel.open(HearingScreen.CALIBRATE) }, enabled = state.modelsReady && state.printReady) { Text("Калибровка") }
            Button(onClick = { viewModel.open(HearingScreen.LISTEN) }, enabled = state.modelsReady && state.printReady) { Text("Слушать разговор") }
            Button(onClick = { viewModel.open(HearingScreen.CUE) }, enabled = state.modelsReady && state.printReady) { Text("Наушник") }
            Button(onClick = onOpenMeeting, enabled = state.modelsReady && state.printReady) { Text("Ролевая встреча") }
        }
        HearingScreen.ENROLL -> {
            OutlinedButton(onClick = { viewModel.open(HearingScreen.HOME) }) { Text("Назад") }
            Text("Прочитайте текст 20–30 секунд. Приложение запомнит голос специалиста.")
            MicPicker(viewModel, enabled = !state.live.recording)
            Text(CalibrationScript.enrollmentText)
            OutlinedButton(onClick = { viewModel.setPersistPrint(!state.persistPrint) }) {
                Text(if (state.persistPrint) "Сохранить отпечаток зашифрованным: да" else "Сохранить отпечаток зашифрованным: нет")
            }
            if (state.live.recording) {
                Text(state.live.status)
                Text("Набрано речи: ${(state.live.enrollmentProgress * 100).toInt()}%")
                Button(onClick = viewModel::stop) { Text("Остановить") }
            } else {
                Button(onClick = { startWithPermission(CaptureMode.ENROLL) }) { Text("Начать") }
                Text(state.live.status)
            }
        }
        HearingScreen.CALIBRATE -> {
            OutlinedButton(onClick = { viewModel.open(HearingScreen.HOME) }) { Text("Назад") }
            Text("Двое читают текст на рабочем расстоянии от телефона. Между репликами делайте короткую паузу. Сначала выберите микрофон и источник.")
            MicPicker(viewModel, enabled = !state.live.recording)
            Text(if (state.printReady) "Отпечаток голоса есть." else "Сначала запишите голос специалиста.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MicSource.entries.forEach { source ->
                    OutlinedButton(onClick = { viewModel.setSource(source) }) {
                        Text(if (state.source == source) "Выбран ${source.titleRu}" else source.titleRu)
                    }
                }
            }
            Text(state.calibrationText)
            Text("Порог специалиста: ${"%.2f".format(state.specialistMin)}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.setThresholds(state.specialistMin - 0.05f, state.interlocutorMax) }) { Text("Ниже") }
                OutlinedButton(onClick = { viewModel.setThresholds(state.specialistMin + 0.05f, state.interlocutorMax) }) { Text("Выше") }
            }
            Text("Порог собеседника: ${"%.2f".format(state.interlocutorMax)}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.setThresholds(state.specialistMin, state.interlocutorMax - 0.05f) }) { Text("Ниже") }
                OutlinedButton(onClick = { viewModel.setThresholds(state.specialistMin, state.interlocutorMax + 0.05f) }) { Text("Выше") }
            }
            if (state.live.recording) {
                Button(onClick = viewModel::stop) { Text("Остановить") }
            } else {
                Button(onClick = { startWithPermission(CaptureMode.CALIBRATE) }) { Text("Начать") }
            }
            Text(state.live.status)
            if (!state.printReady) Text(state.modelMessage)
            if (!state.live.recording && state.live.segments.isNotEmpty()) {
                LaunchedEffect(state.live.segments.size, state.correctionEnabled) {
                    viewModel.correctCalibration()
                }
                Text(viewModel.calibrationSummary())
                CorrectionToggle(viewModel)
                CorrectionCalibrationReport(state)
                OutlinedButton(onClick = viewModel::applySuggestedThresholds) { Text("Поставить предложенные пороги") }
            }
            UtteranceList(viewModel, state.live.utterances)
        }
        HearingScreen.LISTEN -> {
            OutlinedButton(onClick = { viewModel.open(HearingScreen.HOME) }) { Text("Назад") }
            Text("Нажмите «Начать» на открытом экране. Потом экран можно погасить: запись останется в уведомлении.")
            CorrectionToggle(viewModel)
            MicPicker(viewModel, enabled = !state.live.recording)
            if (state.live.recording) {
                Button(onClick = viewModel::stop) { Text("Остановить") }
            } else {
                Button(onClick = { startWithPermission(CaptureMode.LISTEN) }) { Text("Начать") }
            }
            Text(state.live.status)
            state.live.error?.let { Text(it) }
            UtteranceList(viewModel, state.live.utterances)
        }
        HearingScreen.CUE -> {
            CueScreen(
                cueViewModel = cueViewModel,
                hearingViewModel = viewModel,
                onStartListen = { startWithPermission(CaptureMode.LISTEN) },
                onBack = { viewModel.open(HearingScreen.HOME) },
            )
        }
    }
}

@Composable
fun CorrectionToggle(viewModel: HearingViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (!state.correctionAvailable) {
        Text("Правка текста ИИ доступна только в сборке Lab.")
        return
    }
    OutlinedButton(onClick = { viewModel.setCorrectionEnabled(!state.correctionEnabled) }) {
        Text(if (state.correctionEnabled) "Правка текста ИИ: да" else "Правка текста ИИ: нет")
    }
    Text("Сырой текст появляется сразу. Правка идёт отдельно и не задерживает экран. Нужны ключ и согласие на GigaChat.")
}

@Composable
private fun CorrectionCalibrationReport(state: ru.therapycopilot.app.hearing.HearingUiState) {
    val rawWer = state.rawWordError?.let { "ошибок по словам до правки: ${"%.1f".format(it * 100)}%" }
    val afterWer = state.correctedWordError?.let { "после правки: ${"%.1f".format(it * 100)}%" }
    val rawRoles = state.rawRoleAccuracy?.let { "роли до правки: ${"%.1f".format(it * 100)}%" }
    val afterRoles = state.correctedRoleAccuracy?.let { "после правки: ${"%.1f".format(it * 100)}%" }
    val latency = state.correctionLatencyMs?.let { "время ответа правки: $it мс" }
    if (rawWer != null) Text(listOfNotNull(rawWer, afterWer).joinToString(". "))
    if (rawRoles != null) Text(listOfNotNull(rawRoles, afterRoles).joinToString(". "))
    if (latency != null) Text(latency)
    if (state.correctionBusy) Text("Идёт правка калибровки…")
    if (state.correctionNote.isNotBlank()) Text(state.correctionNote)
}

@Composable
fun MicPicker(viewModel: HearingViewModel, enabled: Boolean) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshInputs() }
    Text("Микрофон")
    Text("По умолчанию запись идёт с микрофона телефона. Подключите беспроводной микрофон в настройках Bluetooth телефона и выберите его здесь. Микрофон наушника для подсказок не выбирается.")
    OutlinedButton(onClick = viewModel::refreshInputs, enabled = enabled) { Text("Обновить список микрофонов") }
    if (state.inputs.none { InputPolicy.wirelessBluetooth(it.type) }) {
        Text("Беспроводной микрофон пока не найден. Подключите его по Bluetooth и обновите список.")
    }
    state.inputs.forEach { device ->
        OutlinedButton(
            onClick = { viewModel.selectInput(device) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val title = InputPolicy.title(device.name, device.type)
            Text(if (state.selectedInput?.id == device.id) "Выбран: $title" else title)
        }
    }
    state.rejectedInputs.map { InputPolicy.rejectedLine(it.name, it.type) }.distinct().forEach { line ->
        Text(line)
    }
    state.selectedInput?.let { selected ->
        Text("Сейчас выбран: ${InputPolicy.title(selected.name, selected.type)}")
    }
}

@Composable
private fun UtteranceList(viewModel: HearingViewModel, utterances: List<ru.therapycopilot.app.hearing.LiveUtterance>) {
    utterances.forEach { line ->
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val score = line.similarity?.let { " · ${"%.2f".format(it)}" } ?: ""
            Text("${line.role.titleRu}: ${line.text}$score")
            if (line.rawText != line.text || line.rawRole != line.role) {
                Text("Сырой текст: ${line.rawRole.titleRu}: ${line.rawText}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.SPECIALIST) }) { Text("Специалист") }
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.INTERLOCUTOR) }) { Text("Собеседник") }
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.UNCLEAR) }) { Text("Неясно") }
            }
        }
    }
}
