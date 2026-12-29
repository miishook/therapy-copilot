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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.BuildConfig
import ru.therapycopilot.app.cue.CueViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.meeting.MeetingPhase
import ru.therapycopilot.app.meeting.MeetingViewModel
import ru.therapycopilot.audio.InputPolicy
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.TrainingGoals

@Composable
fun MeetingScreen(
    meetingViewModel: MeetingViewModel,
    hearingViewModel: HearingViewModel,
    cueViewModel: CueViewModel,
    onBack: () -> Unit,
) {
    val meeting by meetingViewModel.state.collectAsStateWithLifecycle()
    val hearing by hearingViewModel.state.collectAsStateWithLifecycle()
    val cue by cueViewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) meetingViewModel.start()
    }
    DisposableEffect(meeting.phase) {
        CueViewModel.cueScreenOpen = meeting.phase == MeetingPhase.LIVE
        onDispose { CueViewModel.cueScreenOpen = false }
    }
    androidx.compose.runtime.SideEffect {
        meetingViewModel.bind(hearingViewModel, cueViewModel)
    }
    LaunchedEffect(Unit) {
        meetingViewModel.bind(hearingViewModel, cueViewModel)
        cueViewModel.refresh()
        hearingViewModel.refreshInputs()
        cueViewModel.refreshDevices()
    }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2_000)
            cueViewModel.refreshDevices()
            hearingViewModel.refreshInputs()
        }
    }

    OutlinedButton(
        onClick = onBack,
        modifier = Modifier.semantics { contentDescription = "Назад к стенду" },
    ) { Text("Назад") }
    Text("Ролевая встреча. Учебная тренировка. Только вымышленные диалоги.")
    Text("Экран не обязателен: запись и подсказка работают, пока встреча не на паузе.")

    when (meeting.phase) {
        MeetingPhase.SETUP -> {
            Text("До старта выберите подход, цель и подтвердите согласие.")
            Text("Подход")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Approach.entries.forEach { approach ->
                    OutlinedButton(
                        onClick = { meetingViewModel.setApproach(approach) },
                        modifier = Modifier.semantics { contentDescription = "Подход ${approach.titleRu}" },
                    ) {
                        Text(if (!meeting.autoApproach && meeting.approach == approach) "Выбран ${approach.titleRu}" else approach.titleRu)
                    }
                }
            }
            OutlinedButton(
                onClick = { meetingViewModel.setAuto(true) },
                modifier = Modifier.semantics { contentDescription = "Подход Авто" },
            ) {
                Text(if (meeting.autoApproach) "Выбран Авто" else "Авто")
            }
            Text("Цель из списка уходит в подсказку. Строка ниже остаётся только на этом экране.")
            TrainingGoals.all.filter { it.approach == null || meeting.autoApproach || it.approach == meeting.approach }.forEach { goal ->
                OutlinedButton(
                    onClick = { meetingViewModel.setGoal(goal.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (meeting.goalId == goal.id) "Выбрана: ${goal.title}" else goal.title)
                }
            }
            OutlinedTextField(
                value = meeting.goalLine,
                onValueChange = meetingViewModel::setGoalLine,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Цель одной строкой") },
            )
            Text("Длительность по умолчанию: ${meeting.plannedMinutes} минут. Таймер встречу сам не завершает.")
            OutlinedButton(
                onClick = { meetingViewModel.setConsent(!meeting.consent) },
                modifier = Modifier.semantics { contentDescription = "Согласие участников тренировки" },
            ) {
                Text(if (meeting.consent) "Согласие всех участников: да" else "Согласие всех участников: нет")
            }
            Text(if (hearing.printReady) "Отпечаток голоса есть." else "Сначала запишите голос специалиста на экране слуха.")
            RecognitionStatus(hearingViewModel)
            MicPicker(hearingViewModel, enabled = true)
            Button(
                onClick = {
                    val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    val notify = Build.VERSION.SDK_INT < 33 ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    if (mic && notify) {
                        meetingViewModel.start()
                    } else {
                        permissionLauncher.launch(
                            buildList {
                                add(Manifest.permission.RECORD_AUDIO)
                                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                                if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
                            }.toTypedArray(),
                        )
                    }
                },
                enabled = meeting.consent && hearing.modelsReady && hearing.printReady,
                modifier = Modifier.semantics { contentDescription = "Начать встречу" },
            ) { Text("Начать встречу") }
            if (meeting.message.isNotBlank()) Text(meeting.message)
            HistoryBlock(meeting.history)
        }
        MeetingPhase.LIVE, MeetingPhase.PAUSED -> {
            val minutes = meeting.elapsedMs / 60_000
            val seconds = (meeting.elapsedMs / 1_000) % 60
            Text("Таймер: ${"%02d:%02d".format(minutes, seconds)} из ${meeting.plannedMinutes}:00")
            Text(if (hearing.live.recording) "Микрофон включён." else "Микрофон свободен.")
            RecognitionStatus(hearingViewModel)
            val input = hearing.selectedInput?.let { InputPolicy.title(it.name, it.type) } ?: "вход не выбран"
            val output = cue.selected?.name ?: "наушник не выбран"
            Text("Вход: $input")
            Text("Выход: $output")
            if (meeting.goalLine.isNotBlank()) Text("Цель на экране: ${meeting.goalLine}")
            Text("Подход сейчас: ${if (meeting.autoApproach) "Авто, ${cue.approach.titleRu}" else cue.approach.titleRu}")
            val last = hearing.live.utterances.lastOrNull()
            if (last != null) {
                Text("Последняя реплика. ${last.role.titleRu}: ${last.text}")
                UtteranceNote(last)
            } else {
                Text("Реплик ещё нет.")
            }
            if (cue.screenPhrase.isNotBlank()) {
                Text("Подсказка: ${cue.screenPhrase}", style = MaterialTheme.typography.titleMedium)
            }
            Text(cue.status)
            Text(hearing.live.status)
            if (meeting.phase == MeetingPhase.PAUSED) {
                Text(meeting.pauseReason)
                Button(
                    onClick = meetingViewModel::resume,
                    modifier = Modifier.semantics { contentDescription = "Продолжить встречу" },
                ) { Text("Продолжить") }
            } else {
                Button(
                    onClick = { meetingViewModel.pause() },
                    modifier = Modifier.semantics { contentDescription = "Пауза" },
                ) { Text("Пауза") }
            }
            Button(
                onClick = cueViewModel::requestCue,
                enabled = meeting.phase == MeetingPhase.LIVE && !cue.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .semantics { contentDescription = "Подсказка" },
            ) { Text(if (cue.busy) "Подсказка готовится…" else "Подсказка") }
            if (BuildConfig.LAB) {
                Text("Движок: ${cue.engine.titleRu}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = cueViewModel::useRules) { Text("Базовые правила") }
                    OutlinedButton(onClick = cueViewModel::requestCloud) { Text("GigaChat") }
                }
                if (cue.showConsent) {
                    Text(cue.consentText)
                    Button(onClick = cueViewModel::acceptConsent) { Text("Согласен на эту тренировку") }
                    OutlinedButton(onClick = cueViewModel::declineConsent) { Text("Отказаться") }
                }
            }
            Text("Наушник для голоса")
            cue.devices.forEach { device ->
                OutlinedButton(onClick = { cueViewModel.selectDevice(device) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (cue.selected?.id == device.id) "Выбран: ${device.name}" else device.name)
                }
            }
            OutlinedButton(onClick = cueViewModel::probe, enabled = cue.selected != null && cue.ttsReady && !cue.busy) {
                Text("Проверка звука")
            }
            Text(cue.probeMessage)
            if (!cue.voiceAllowed) {
                OutlinedButton(onClick = cueViewModel::confirmHeardInEarpiece, enabled = cue.selected != null) {
                    Text("Слышу только в наушнике")
                }
            }
            Button(
                onClick = meetingViewModel::finish,
                modifier = Modifier.semantics { contentDescription = "Завершить встречу" },
            ) { Text("Завершить") }
        }
        MeetingPhase.DEBRIEF -> {
            val numbers = meeting.debrief
            Text("Разбор. Текст разбора не сохраняется.")
            if (numbers != null) {
                Text("Доля времени речи специалиста: ${numbers.specialistSharePercent}%")
                Text("Вопросы специалиста: ${numbers.specialistQuestions}")
                Text("Отражения специалиста: ${numbers.specialistReflections}")
                Text("Подсказок запрошено: ${numbers.hintsRequested}")
            }
            Text("Длительность: ${meeting.elapsedMs / 1000} с")
            Text("Батарея: ${meeting.batteryStart}% → ${meeting.batteryEnd}%")
            Text("Нагрев: ${thermalTitle(meeting.thermalStart)} → ${thermalTitle(meeting.thermalEnd)}")
            OutlinedButton(onClick = { meetingViewModel.setSaveHistory(!meeting.saveHistory) }) {
                Text(if (meeting.saveHistory) "Сохранить только числа: да" else "Сохранить только числа: нет")
            }
            Button(
                onClick = {
                    meetingViewModel.clearAndClose()
                    onBack()
                },
                modifier = Modifier.semantics { contentDescription = "Очистить встречу" },
            ) { Text("Очистить и выйти") }
        }
    }
}

@Composable
private fun HistoryBlock(history: List<ru.therapycopilot.app.meeting.MeetingHistoryRecord>) {
    if (history.isEmpty()) return
    Text("История чисел")
    history.takeLast(5).forEach { record ->
        Text(
            "Доля ${record.specialistSharePercent}%, вопросы ${record.specialistQuestions}, отражения ${record.specialistReflections}, подсказки ${record.hintsRequested}, ${record.durationSeconds} с, батарея ${record.batteryStart}→${record.batteryEnd}",
        )
    }
}

private fun thermalTitle(status: Int): String = when (status) {
    0 -> "нет"
    1 -> "лёгкий"
    2 -> "умеренный"
    3 -> "сильный"
    4 -> "критический"
    5 -> "аварийный"
    6 -> "выключение"
    else -> "неизвестно"
}
