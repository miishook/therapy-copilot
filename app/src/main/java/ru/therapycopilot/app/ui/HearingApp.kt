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
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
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
    screenshotsAllowed: Boolean,
    onScreenshotsAllowed: (Boolean) -> Unit,
    onOpenSoundCheck: () -> Unit = {},
    onOpenComparison: () -> Unit = {},
    onOpenCheck: () -> Unit = {},
    onOpenSession: () -> Unit = {},
    onOpenGigaam: () -> Unit = {},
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

    Text("Therapy Copilot", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
    Text("Учебная запись. Только вымышленный разговор.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    when (state.screen) {
        HearingScreen.HOME -> {
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сессия", style = MaterialTheme.typography.titleMedium)
                    Text(state.modelMessage, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (state.printReady) "Отпечаток голоса есть." else "Отпечатка голоса ещё нет.")
                    Button(
                        onClick = onOpenSession,
                        enabled = !state.live.recording,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Запись сессии") }
                }
            }
            SberKeyCard()
            YandexSpeechKitCard()
            RecognitionEngineCard()
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Подготовка", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { viewModel.open(HearingScreen.ENROLL) }, enabled = state.modelsReady, modifier = Modifier.fillMaxWidth()) { Text("Записать голос специалиста") }
                    OutlinedButton(onClick = { viewModel.open(HearingScreen.CALIBRATE) }, enabled = state.modelsReady && state.printReady, modifier = Modifier.fillMaxWidth()) { Text("Калибровка") }
                    OutlinedButton(onClick = { viewModel.open(HearingScreen.LISTEN) }, enabled = state.modelsReady && state.printReady, modifier = Modifier.fillMaxWidth()) { Text("Слушать разговор") }
                }
            }
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Проверки", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = onOpenSoundCheck, enabled = !state.live.recording, modifier = Modifier.fillMaxWidth()) { Text("Проверка звука") }
                    OutlinedButton(onClick = onOpenComparison, enabled = !state.live.recording, modifier = Modifier.fillMaxWidth()) { Text("Тест качества распознавания") }
                    OutlinedButton(onClick = onOpenCheck, enabled = !state.live.recording, modifier = Modifier.fillMaxWidth()) { Text("Проверка записи") }
                    OutlinedButton(onClick = onOpenGigaam, enabled = !state.live.recording, modifier = Modifier.fillMaxWidth()) { Text("GigaAM — локальное распознавание") }
                    RecognitionStatus(viewModel)
                }
            }
            MicPicker(viewModel, enabled = !state.live.recording)
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/zip")) }, modifier = Modifier.fillMaxWidth()) { Text("Импортировать архив модели") }
            OutlinedButton(onClick = { onScreenshotsAllowed(!screenshotsAllowed) }) {
                Text(if (screenshotsAllowed) "Снимки экрана разрешены: да" else "Снимки экрана разрешены: нет")
            }
        }
        HearingScreen.ENROLL -> {
            OutlinedButton(onClick = { viewModel.open(HearingScreen.HOME) }) { Text("Назад") }
            Text("Прочитайте текст 20–30 секунд. Приложение запомнит голос специалиста.")
            RecognitionStatus(viewModel)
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
            RecognitionStatus(viewModel)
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
                Text(viewModel.calibrationSummary())
                OutlinedButton(onClick = viewModel::applySuggestedThresholds) { Text("Поставить предложенные пороги") }
            }
            UtteranceList(viewModel, state.live.utterances)
        }
        HearingScreen.LISTEN -> {
            OutlinedButton(onClick = { viewModel.open(HearingScreen.HOME) }) { Text("Назад") }
            Text("Нажмите «Начать» на открытом экране. Потом экран можно погасить: запись останется в уведомлении.")
            RecognitionStatus(viewModel)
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
    }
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
private fun SberKeyCard() {
    val context = LocalContext.current
    val store = remember { ru.therapycopilot.app.KeystoreSecretStore(context) }
    var key by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(store.readKey() != null) }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ключ GigaChat", style = MaterialTheme.typography.titleMedium)
            Text(
                if (saved) "Ключ сохранён. Расшифровка сессии идёт через GigaChat." else "Без ключа сессия расшифруется на телефоне.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.material3.OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Ключ авторизации") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            )
            Button(
                onClick = {
                    val trimmed = key.trim()
                    if (trimmed.isEmpty()) return@Button
                    store.writeKey(trimmed, persistEncrypted = true)
                    ru.therapycopilot.app.hearing.CloudSpeechRuntime.get(context)
                    ru.therapycopilot.app.LabGigaChat.keyChanged()
                    key = ""
                    saved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Сохранить ключ") }
        }
    }
}

@Composable
private fun YandexSpeechKitCard() {
    val context = LocalContext.current
    val settings = remember { ru.therapycopilot.app.hearing.RecognitionSettings(context) }
    var key by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(settings.yandexKeys.readKey() != null) }
    var status by remember { mutableStateOf(if (saved) "Ключ Yandex SpeechKit сохранён." else "Ключ Yandex SpeechKit ещё не сохранён.") }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Yandex SpeechKit", style = MaterialTheme.typography.titleMedium)
            Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Нужен API-ключ сервисного аккаунта с ролью ai.speechkit-stt.user. Это не ключ GigaChat и не IAM-токен.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API-ключ Yandex SpeechKit") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            )
            Button(
                onClick = {
                    val trimmed = key.trim()
                    if (trimmed.isEmpty()) return@Button
                    settings.yandexKeys.writeKey(trimmed, persistEncrypted = true)
                    key = ""
                    saved = true
                    status = "Ключ Yandex SpeechKit сохранён."
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (saved) "Заменить ключ" else "Сохранить ключ") }
            OutlinedButton(
                onClick = {
                    settings.yandexKeys.forget()
                    saved = false
                    status = "Ключ Yandex SpeechKit удалён."
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Удалить ключ") }
            Text("Проверка открывает короткое обращение к распознаванию и может дать минимальное списание. Микрофон при этом не включается.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(
                onClick = {
                    status = "Проверяю подключение…"
                    Thread {
                        val message = checkYandex(settings)
                        android.os.Handler(android.os.Looper.getMainLooper()).post { status = message }
                    }.start()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Проверить подключение") }
        }
    }
}

private fun checkYandex(settings: ru.therapycopilot.app.hearing.RecognitionSettings): String {
    val key = settings.yandexKeys.readKey() ?: return "Нет API-ключа Yandex SpeechKit."
    val grpc = ru.therapycopilot.speechkit.SpeechkitGrpc()
    val done = java.util.concurrent.CountDownLatch(1)
    var result = "Yandex SpeechKit не ответил вовремя."
    return try {
        val call = grpc.open(key, object : ru.therapycopilot.speechkit.SpeechkitListener {
            override fun onEvent(event: ru.therapycopilot.speechkit.SpeechkitEvent) {
                result = "Подключение к Yandex SpeechKit прошло."
                done.countDown()
            }
            override fun onClosed(status: io.grpc.Status) {
                if (status.code != io.grpc.Status.Code.OK) {
                    result = ru.therapycopilot.speechkit.speechkitStatusMessage(status.code, status.description).userMessage
                } else if (result.startsWith("Yandex")) {
                    result = "Подключение к Yandex SpeechKit прошло."
                }
                done.countDown()
            }
        })
        done.await(8, java.util.concurrent.TimeUnit.SECONDS)
        call.finish()
        result
    } catch (error: Exception) {
        (error as? ru.therapycopilot.speechkit.SpeechkitException)?.userMessage ?: "Проверка подключения не удалась. Нет защищённого соединения или сервис недоступен."
    } finally {
        grpc.shutdown()
    }
}

@Composable
private fun RecognitionEngineCard() {
    val context = LocalContext.current
    val settings = remember { ru.therapycopilot.app.hearing.RecognitionSettings(context) }
    var engine by remember { mutableStateOf(settings.engine()) }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Распознавание сессии", style = MaterialTheme.typography.titleMedium)
            Text("Одновременно работает один способ. Сейчас: ${engine.title}. После настройки ключа основной режим — Yandex SpeechKit.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            var rolesOn by remember { mutableStateOf(settings.roleAnalysis()) }
            OutlinedButton(onClick = {
                settings.setRoleAnalysis(!rolesOn)
                rolesOn = settings.roleAnalysis()
            }) { Text(if (rolesOn) "Определять роли через GigaChat: да" else "Определять роли через GigaChat: нет") }
            ru.therapycopilot.app.hearing.RecognitionEngine.entries.forEach { item ->
                OutlinedButton(
                    onClick = {
                        settings.setEngine(item)
                        engine = item
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (engine == item) "Выбрано: ${item.title}" else item.title) }
            }
        }
    }
}

@Composable
private fun UtteranceList(viewModel: HearingViewModel, utterances: List<ru.therapycopilot.app.hearing.LiveUtterance>) {
    utterances.forEach { line ->
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val score = line.similarity?.let { " · ${"%.2f".format(it)}" } ?: ""
            Text("${line.role.titleRu}: ${line.text}$score")
            UtteranceNote(line)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.SPECIALIST) }) { Text("Специалист") }
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.INTERLOCUTOR) }) { Text("Собеседник") }
                OutlinedButton(onClick = { viewModel.correctRole(line.id, HeardRole.UNCLEAR) }) { Text("Неясно") }
            }
        }
    }
}
