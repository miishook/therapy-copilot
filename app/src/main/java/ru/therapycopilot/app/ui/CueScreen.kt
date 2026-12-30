package ru.therapycopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.BuildConfig
import ru.therapycopilot.app.cue.CueViewModel
import ru.therapycopilot.app.hearing.CaptureMode
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.audio.AndroidOutputTypes
import ru.therapycopilot.audio.OutputPolicy
import ru.therapycopilot.hint.engine.EngineKind
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.TrainingGoals

@Composable
fun CueScreen(
    cueViewModel: CueViewModel,
    hearingViewModel: HearingViewModel,
    onStartListen: () -> Unit,
    onBack: () -> Unit,
) {
    val cue by cueViewModel.state.collectAsStateWithLifecycle()
    val hearing by hearingViewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cueViewModel.refreshDevices()
    }
    DisposableEffect(Unit) {
        CueViewModel.cueScreenOpen = true
        cueViewModel.refresh()
        onDispose { CueViewModel.cueScreenOpen = false }
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    LaunchedEffect(hearing.live.utterances.size) {
        cueViewModel.refreshDevices()
    }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2_000)
            cueViewModel.refreshDevices()
            hearingViewModel.refreshInputs()
        }
    }

    OutlinedButton(onClick = onBack) { Text("Назад") }
    Text("Наушник. Учебная тренировка. Подсказка всегда есть на экране.")
    Text(cue.ttsMessage)
    Text(if (hearing.printReady) "Отпечаток голоса есть." else "Сначала запишите голос специалиста на экране слуха.")
    RecognitionStatus(hearingViewModel)
    MicPicker(hearingViewModel, enabled = !hearing.live.recording)
    if (hearing.live.recording) {
        Button(onClick = hearingViewModel::stop) { Text("Остановить запись") }
    } else {
        Button(onClick = onStartListen, enabled = hearing.modelsReady && hearing.printReady) {
            Text("Начать слушать")
        }
    }
    Text(hearing.live.status)
    hearing.live.utterances.takeLast(4).forEach { line ->
        val score = line.similarity?.let { " · ${"%.2f".format(it)}" } ?: ""
        Text("${line.role.titleRu}: ${line.text}$score")
        UtteranceNote(line)
    }

    Text("Подход")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Approach.entries.forEach { approach ->
            OutlinedButton(onClick = { cueViewModel.setApproach(approach) }) {
                Text(if (cue.approach == approach) "Выбран ${approach.titleRu}" else approach.titleRu)
            }
        }
    }
    Text("Цель")
    TrainingGoals.all.filter { it.approach == null || it.approach == cue.approach }.forEach { goal ->
        OutlinedButton(onClick = { cueViewModel.setGoal(goal.id) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (cue.goalId == goal.id) "Выбрана: ${goal.title}" else goal.title)
        }
    }

    if (BuildConfig.LAB) {
        Text("Движок: ${cue.engine.titleRu}")
        if (cue.cloud.bannerVisible) {
            Text("Текст отправляется в GigaChat. Только вымышленные диалоги", color = MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = cueViewModel::useRules) { Text("Базовые правила") }
            OutlinedButton(onClick = cueViewModel::requestCloud) { Text("GigaChat") }
        }
        if (cue.showConsent) {
            Text(cue.consentText)
            Button(onClick = cueViewModel::acceptConsent) { Text("Согласен на эту тренировку") }
            OutlinedButton(onClick = cueViewModel::declineConsent) { Text("Отказаться") }
        }
        OutlinedButton(onClick = { cueViewModel.setPrecompute(!cue.precompute) }) {
            Text(if (cue.precompute) "Предварительный расчёт: да" else "Предварительный расчёт: нет")
        }
        if (cue.precompute) {
            Text("Текст уходит в GigaChat до нажатия, после реплики собеседника от 4 слов.")
            Text(if (cue.precomputeReady) "Подсказка готова. Можно нажимать." else "Дождитесь строки «Подсказка готова», затем нажимайте.")
        } else {
            Text("Предварительный расчёт по умолчанию выключен.")
        }
    }

    Text("Скорость речи: ${"%.1f".format(cue.speed)}")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { cueViewModel.setSpeed(cue.speed - 0.1f) }) { Text("Медленнее") }
        OutlinedButton(onClick = { cueViewModel.setSpeed(cue.speed + 0.1f) }) { Text("Быстрее") }
    }

    Text("Наушники")
    OutlinedButton(onClick = cueViewModel::refreshDevices) { Text("Обновить список наушников") }
    if (cue.devices.isEmpty()) {
        Text("Подходящий наушник не найден. Колонка, автомобиль и неизвестный выход не выбираются.")
        if (cue.rejected.any { it.type == AndroidOutputTypes.BLUETOOTH_SCO }) {
            Text("Наушник сейчас в телефонном режиме. Отключите его и подключите снова, затем повторите проверку звука.")
        }
    }
    cue.devices.forEach { device ->
        OutlinedButton(onClick = { cueViewModel.selectDevice(device) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (cue.selected?.id == device.id) "Выбран: ${device.name}" else device.name)
        }
    }
    cue.rejected.map { OutputPolicy.rejectedLine(it.name, it.type) }.distinct().forEach { line ->
        Text(line)
    }
    Button(onClick = cueViewModel::probe, enabled = cue.selected != null && cue.ttsReady && !cue.busy) {
        Text("Проверка звука")
    }
    Text(cue.probeMessage)
    if (!cue.voiceAllowed) {
        OutlinedButton(onClick = cueViewModel::confirmHeardInEarpiece, enabled = cue.selected != null) {
            Text("Слышу только в наушнике")
        }
        Text("Голос выключен, пока проверка не подтверждена.")
    } else {
        Text("Голос включён только для выбранного наушника.")
    }

    Button(
        onClick = cueViewModel::requestCue,
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp),
    ) {
        Text(if (cue.busy) "Подсказка готовится…" else "Подсказка")
    }
    Text("Запасной способ при открытом экране: клавиша громкости. Системная громкость при этом не меняется.")
    Text(cue.status, style = MaterialTheme.typography.titleMedium)
    if (cue.screenPhrase.isNotBlank()) {
        Text("На экране: ${cue.screenPhrase}", style = MaterialTheme.typography.titleMedium)
    }
    if (cue.screenCue.isNotBlank()) {
        Text("Короткая метка: ${cue.screenCue}")
    }
    val last = cue.lastLatencyMs?.let { "последняя задержка $it мс" } ?: "задержка ещё не измерена"
    val mode = if (cue.usedPrecompute) "с предварительным расчётом" else "без предварительного расчёта"
    Text("$last, $mode.")
    Text(medianLine("без предварительного расчёта", cue.medianPlainMs, cue.countPlain, 3_000))
    Text(medianLine("с предварительным расчётом", cue.medianReadyMs, cue.countReady, 1_500))
    if (cue.medianPlainMs == null && cue.medianReadyMs == null) {
        Text("Медиана считается только после метки, которая прозвучала в наушнике.")
    }
}

private fun medianLine(mode: String, medianMs: Long?, count: Int, limitMs: Int): String {
    if (medianMs == null) return "Медиана $mode: ещё нет. Порог $limitMs мс."
    return "Медиана $mode: $medianMs мс по $count меткам. Порог $limitMs мс."
}
