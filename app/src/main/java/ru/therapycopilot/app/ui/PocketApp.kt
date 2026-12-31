package ru.therapycopilot.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.therapycopilot.app.hearing.GigaamViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.RecognitionEngine
import ru.therapycopilot.app.hearing.RecognitionSettings
import ru.therapycopilot.app.hearing.SessionViewModel
import ru.therapycopilot.speech.MeetingInfo
import ru.therapycopilot.speech.TranscriptView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class PocketPage { MEETINGS, SETTINGS, MEETING, LAB, GIGAAM, SOUND, COMPARE, CHECK, STAND }

@Composable
fun PocketApp(
    session: SessionViewModel,
    hearing: HearingViewModel,
    gigaam: GigaamViewModel,
    screenshotsAllowed: Boolean,
    onScreenshotsAllowed: (Boolean) -> Unit,
    themeMode: ThemeMode,
    onThemeMode: (ThemeMode) -> Unit,
    textSp: Int,
    onTextSp: (Int) -> Unit,
    onOpenSound: () -> Unit,
    onOpenCompare: () -> Unit,
    onOpenCheck: () -> Unit,
    labPage: String,
    onLabPage: (String) -> Unit,
) {
    val state by session.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(PocketPage.MEETINGS.name) }
    var meetingId by rememberSaveable { mutableStateOf("") }
    val current = PocketPage.entries.firstOrNull { it.name == page } ?: PocketPage.MEETINGS
    LaunchedEffect(Unit) { session.refresh() }
    LaunchedEffect(state.live.recording, state.meetingId) {
        if (state.live.recording) {
            meetingId = ru.therapycopilot.speech.MeetingScreenPolicy.shownMeetingId(true, meetingId, state.meetingId)
            page = PocketPage.MEETING.name
        }
    }
    fun openNewMeeting() {
        if (state.live.recording) {
            meetingId = state.meetingId
            page = PocketPage.MEETING.name
            return
        }
        session.cancelConsent()
        meetingId = ""
        page = PocketPage.MEETING.name
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth >= 700.dp
        when {
            labPage == "gigaam" || current == PocketPage.GIGAAM -> LabFrame({ onLabPage(""); page = PocketPage.LAB.name }) {
                GigaamScreen(gigaam, onBack = { onLabPage(""); page = PocketPage.LAB.name })
            }
            labPage == "stand" || current == PocketPage.STAND -> LabFrame({ onLabPage(""); page = PocketPage.LAB.name }) {
                HearingApp(hearing, screenshotsAllowed, onScreenshotsAllowed, onOpenSound, onOpenCompare, onOpenCheck, {}, { page = PocketPage.GIGAAM.name; onLabPage("gigaam") })
            }
            current == PocketPage.MEETING -> MeetingPane(
                session = session,
                hearing = hearing,
                meetingId = ru.therapycopilot.speech.MeetingScreenPolicy.shownMeetingId(state.live.recording, meetingId, state.meetingId),
                textSp = textSp,
                onBack = { page = PocketPage.MEETINGS.name },
            )
            wide && (current == PocketPage.MEETINGS || current == PocketPage.SETTINGS) -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(0.42f).fillMaxHeight()) {
                    MeetingsHome(session, state.meetings, onSettings = { page = PocketPage.SETTINGS.name }, onOpen = {
                        meetingId = it
                        session.openMeeting(it)
                        page = PocketPage.MEETING.name
                    }, onNew = { openNewMeeting() })
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                Box(Modifier.weight(0.58f).fillMaxHeight()) {
                    if (current == PocketPage.SETTINGS) SettingsPane(session, gigaam, themeMode, onThemeMode, textSp, onTextSp, screenshotsAllowed, onScreenshotsAllowed, onLab = { page = PocketPage.LAB.name }, onBack = { page = PocketPage.MEETINGS.name })
                    else Text("Выберите встречу", modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            current == PocketPage.SETTINGS -> SettingsPane(session, gigaam, themeMode, onThemeMode, textSp, onTextSp, screenshotsAllowed, onScreenshotsAllowed, onLab = { page = PocketPage.LAB.name }, onBack = { page = PocketPage.MEETINGS.name })
            current == PocketPage.LAB -> LabHome(
                onBack = { page = PocketPage.SETTINGS.name },
                onStand = { page = PocketPage.STAND.name },
                onGigaam = { page = PocketPage.GIGAAM.name },
                onSound = onOpenSound,
                onCompare = onOpenCompare,
                onCheck = onOpenCheck,
                report = state.transcript.report,
            )
            else -> MeetingsHome(session, state.meetings, onSettings = { page = PocketPage.SETTINGS.name }, onOpen = {
                meetingId = it
                if (!state.live.recording) session.openMeeting(it)
                page = PocketPage.MEETING.name
            }, onNew = { openNewMeeting() })
        }
    }
}

@Composable
private fun LabFrame(onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onBack) { Text("Назад") }
        content()
    }
}

@Composable
private fun MeetingsHome(
    session: SessionViewModel,
    meetings: List<MeetingInfo>,
    onSettings: () -> Unit,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
) {
    val date = remember { SimpleDateFormat("d MMMM", Locale("ru")).format(Date()) }
    var renameId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteId by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("Карманный супервизор", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                Text(date, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onSettings) { Text("Настройки") }
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onNew, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(18.dp)) {
            Text("Новая встреча")
        }
        Spacer(Modifier.height(20.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            items(meetings, key = { it.id }) { meeting ->
                MeetingRow(meeting, onOpen = { onOpen(meeting.id) }, onRename = {
                    renameId = meeting.id
                    renameText = meeting.title.ifBlank { "Встреча" }
                }, onDelete = { deleteId = meeting.id })
            }
        }
    }
    if (renameId != null) {
        AlertDialog(
            onDismissRequest = { renameId = null },
            title = { Text("Название встречи") },
            text = { OutlinedTextField(renameText, { renameText = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { session.renameMeeting(renameId!!, renameText); renameId = null }) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { renameId = null }) { Text("Отмена") } },
        )
    }
    if (deleteId != null) {
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Удалить встречу?") },
            text = { Text("Запись и стенограмма будут удалены с телефона.") },
            confirmButton = { TextButton(onClick = { session.deleteMeeting(deleteId!!); deleteId = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun MeetingRow(meeting: MeetingInfo, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val whenText = if (meeting.createdAt > 0) SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(meeting.createdAt)) else ""
    val minutes = meeting.samples / 16_000 / 60
    val seconds = (meeting.samples / 16_000 % 60).toInt()
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp)).clickable(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(meeting.title.ifBlank { "Встреча" }, style = MaterialTheme.typography.titleMedium)
            Text("$whenText · $minutes:${"%02d".format(seconds)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (meeting.open) "Не завершена" else "Сохранена", color = MaterialTheme.colorScheme.primary)
        }
        Box {
            TextButton(onClick = { menu = true }) { Text("Ещё") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Переименовать") }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("Удалить") }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeetingPane(session: SessionViewModel, hearing: HearingViewModel, meetingId: String, textSp: Int, onBack: () -> Unit) {
    val state by session.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val recording = state.live.recording
    val draft = ru.therapycopilot.speech.MeetingScreenPolicy.isDraft(meetingId, recording)
    val meeting = state.meetings.firstOrNull { it.id == meetingId }
    val visibleLines = ru.therapycopilot.speech.MeetingScreenPolicy.visibleLines(
        draft,
        recording,
        meetingId,
        state.meetingId,
        state.transcript.lines,
    )
    val blocks = TranscriptView.blocks(visibleLines)
    val listState = rememberLazyListState()
    var follow by rememberSaveable { mutableStateOf(true) }
    var confirmFinish by remember { mutableStateOf(false) }
    var confirmCopy by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) session.askConsent()
    }
    BackHandler(onBack = onBack)
    LaunchedEffect(meetingId, state.transcript.running) {
        if (ru.therapycopilot.speech.MeetingScreenPolicy.shouldOpen(meetingId, recording, state.transcript.running, state.meetingId)) {
            session.openMeeting(meetingId)
        }
    }
    LaunchedEffect(follow, blocks.size, blocks.lastOrNull()?.text) {
        if (follow && blocks.isNotEmpty()) listState.animateScrollToItem(blocks.lastIndex)
    }
    LaunchedEffect(listState.isScrollInProgress, listState.firstVisibleItemIndex) {
        val last = blocks.lastIndex
        if (last >= 0 && listState.firstVisibleItemIndex < last - 1) follow = false
        if (last >= 0 && listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == last) follow = true
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recording && state.live.paused) {
                    Button(onClick = session::continueRecording, modifier = Modifier.weight(1f)) { Text("Продолжить") }
                } else if (recording) {
                    OutlinedButton(onClick = session::pause, modifier = Modifier.weight(1f)) { Text("Пауза") }
                } else {
                    val canContinue = !draft && state.openSession && meetingId == state.meetingId
                    if (draft || canContinue) {
                        Button(onClick = {
                            val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            val notify = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                            if (mic && notify) session.askConsent() else permission.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                        }, modifier = Modifier.weight(1f)) { Text(if (canContinue) "Продолжить" else "Начать") }
                    }
                }
                if (!draft && (recording || (state.openSession && meetingId == state.meetingId))) {
                    Button(onClick = { confirmFinish = true }, modifier = Modifier.weight(1f)) { Text("Завершить") }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("Назад") }
                Column(Modifier.weight(1f)) {
                    Text(if (draft) "Новая встреча" else meeting?.title?.ifBlank { "Встреча" } ?: "Встреча", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(timer(if (draft) 0 else state.live.seconds), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (recording && !state.live.paused) Text("Запись", color = Color(0xFFD95454), fontWeight = FontWeight.Medium)
                if (!draft) {
                    Box {
                        TextButton(onClick = { menu = true }) { Text("Ещё") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Скопировать стенограмму") }, onClick = { menu = false; confirmCopy = true })
                        }
                    }
                }
            }
            val engine = RecognitionSettings(context).engine()
            if (draft) {
                Text(engineCaption(engine), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                if (engine == RecognitionEngine.YANDEX || engine == RecognitionEngine.GIGACHAT) {
                    Text("Звук этой встречи будет отправлен во внешний сервис.", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Text(liveStatus(state, recording), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            }
            if (recording) LevelWave(state.live.level)
            if (recording && visibleLines.none { it.text.isNotBlank() }) {
                Text(
                    "${state.transcript.engine.ifBlank { engineCaption(engine) }} · Черновики: ${state.transcript.partialCount} · Фразы: ${state.transcript.finalCount} · Ошибки: ${state.transcript.errors}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.consent) {
                Text("Запись сохранится на телефоне в зашифрованном виде. Только вымышленный разговор.")
                Text(engineCaption(engine))
                if (engine == RecognitionEngine.YANDEX || engine == RecognitionEngine.GIGACHAT) {
                    Text("Звук будет отправлен во внешний сервис.", color = MaterialTheme.colorScheme.error)
                }
                Button(onClick = { session.start(hearing, resume = !draft && state.openSession && meetingId == state.meetingId) }) { Text("Согласен, начать") }
                TextButton(onClick = session::cancelConsent) { Text("Отмена") }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(blocks, key = { it.lineIds.joinToString() + it.partial }) { block ->
                        val line = state.transcript.lines.firstOrNull { it.id == block.lineIds.first() }
                        TranscriptBlockView(block.text, block.atSamples, line?.role.orEmpty(), line?.speakerId.orEmpty(), block.partial, textSp) {
                            if (!block.partial) editingId = block.lineIds.first()
                        }
                    }
                }
                if (!follow && blocks.isNotEmpty()) {
                    TextButton(onClick = { follow = true }, modifier = Modifier.align(Alignment.BottomCenter)) { Text("К последней реплике") }
                }
            }
        }
    }
    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Завершить встречу?") },
            text = { Text("Последние слова будут распознаны и сохранены.") },
            confirmButton = { TextButton(onClick = { session.stop(); confirmFinish = false }) { Text("Завершить") } },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Отмена") } },
        )
    }
    if (confirmCopy) {
        AlertDialog(
            onDismissRequest = { confirmCopy = false },
            title = { Text("Скопировать стенограмму?") },
            text = { Text("Текст может содержать содержание разговора. Не передавайте его без необходимости.") },
            confirmButton = {
                TextButton(onClick = {
                    val text = state.transcript.lines.filter { !it.partial && it.text.isNotBlank() }.joinToString("\n\n") { it.text }
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("стенограмма", text))
                    confirmCopy = false
                }) { Text("Скопировать") }
            },
            dismissButton = { TextButton(onClick = { confirmCopy = false }) { Text("Отмена") } },
        )
    }
    val editing = state.transcript.lines.firstOrNull { it.id == editingId }
    if (editing != null) {
        ModalBottomSheet(onDismissRequest = { editingId = null }) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Кто говорит", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { session.correctRole(editing.id, "специалист"); editingId = null }, modifier = Modifier.fillMaxWidth()) { Text("Специалист") }
                OutlinedButton(onClick = { session.correctRole(editing.id, "клиент"); editingId = null }, modifier = Modifier.fillMaxWidth()) { Text("Клиент") }
                OutlinedButton(onClick = { session.correctRole(editing.id, "неясно"); editingId = null }, modifier = Modifier.fillMaxWidth()) { Text("Не определено") }
            }
        }
    }
}

@Composable
private fun TranscriptBlockView(text: String, at: Long, role: String, speaker: String, partial: Boolean, textSp: Int, onSpeaker: () -> Unit) {
    val seconds = (at / 16_000L).toInt()
    val label = when {
        partial -> "Сейчас"
        role == "специалист" -> "Специалист"
        role == "клиент" || role == "собеседник" -> "Клиент"
        speaker == "SPEAKER_1" -> "Спикер 1"
        speaker == "SPEAKER_2" -> "Спикер 2"
        else -> ""
    }
    val color = when (label) {
        "Специалист" -> Color(0xFF176B62)
        "Клиент" -> Color(0xFF2F5D8C)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label.ifBlank { " " }, color = color, modifier = Modifier.clickable(enabled = !partial, onClick = onSpeaker), fontWeight = FontWeight.Medium)
            Text("%02d:%02d".format(seconds / 60, seconds % 60), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        text.split(Regex("(?<=[.!?…])\\s+")).filter { it.isNotBlank() }.ifEmpty { listOf(text) }.forEach { paragraph ->
            Text(
                paragraph,
                fontSize = textSp.sp,
                lineHeight = (textSp * 1.4f).sp,
                color = if (partial) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f) else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun LevelWave(level: Float) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(28.dp).padding(vertical = 4.dp)) {
        val bars = 24
        val gap = size.width / bars
        for (i in 0 until bars) {
            val wave = (0.25f + level * (0.35f + (i % 5) * 0.12f)).coerceAtMost(1f)
            val h = size.height * wave
            drawRoundRect(color, Offset(i * gap + 2f, (size.height - h) / 2f), Size(gap - 4f, h), CornerRadius(4f, 4f))
        }
    }
}

@Composable
private fun SettingsPane(
    session: SessionViewModel,
    gigaam: GigaamViewModel,
    themeMode: ThemeMode,
    onThemeMode: (ThemeMode) -> Unit,
    textSp: Int,
    onTextSp: (Int) -> Unit,
    screenshotsAllowed: Boolean,
    onScreenshotsAllowed: (Boolean) -> Unit,
    onLab: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { RecognitionSettings(context) }
    var engine by remember { mutableStateOf(settings.engine()) }
    val giga by gigaam.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = onBack) { Text("Назад") }
        Text("Настройки", style = MaterialTheme.typography.headlineSmall)
        SettingsGroup("Распознавание речи") {
            RecognitionEngine.entries.forEach { item ->
                OutlinedButton(onClick = { settings.setEngine(item); engine = item }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (engine == item) "Выбрано: ${item.title}" else item.title)
                }
            }
            Text(if (giga.ready) "Модель GigaAM скачана." else "Модель GigaAM не скачана.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = gigaam::download, enabled = !giga.busy, modifier = Modifier.fillMaxWidth()) { Text("Скачать модель GigaAM") }
            OutlinedButton(onClick = gigaam::deleteModel, enabled = giga.ready && !giga.busy, modifier = Modifier.fillMaxWidth()) { Text("Удалить модель GigaAM") }
        }
        SettingsGroup("Искусственный интеллект") {
            Text("Ключ и модель GigaChat настраиваются в лаборатории, на техническом стенде.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsGroup("Конфиденциальность") {
            Text("GigaAM распознаёт речь на телефоне. Yandex SpeechKit и GigaChat получают звук только если выбран соответствующий движок.")
            Text("Записи встреч хранятся на телефоне в зашифрованном виде.")
            OutlinedButton(onClick = { onScreenshotsAllowed(!screenshotsAllowed) }) {
                Text(if (screenshotsAllowed) "Снимки экрана разрешены" else "Снимки экрана запрещены")
            }
        }
        SettingsGroup("Внешний вид") {
            ThemeMode.entries.forEach { mode ->
                OutlinedButton(onClick = { onThemeMode(mode) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (themeMode == mode) "Выбрано: ${mode.title}" else mode.title)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(17, 18, 19).forEach { size ->
                    OutlinedButton(onClick = { onTextSp(size) }) { Text(if (textSp == size) "Текст $size" else "$size") }
                }
            }
        }
        SettingsGroup("Лаборатория") {
            OutlinedButton(onClick = onLab, modifier = Modifier.fillMaxWidth()) { Text("Открыть лабораторию") }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun LabHome(onBack: () -> Unit, onStand: () -> Unit, onGigaam: () -> Unit, onSound: () -> Unit, onCompare: () -> Unit, onCheck: () -> Unit, report: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack) { Text("Назад") }
        Text("Лаборатория", style = MaterialTheme.typography.headlineSmall)
        OutlinedButton(onClick = onStand, modifier = Modifier.fillMaxWidth()) { Text("Технический стенд") }
        OutlinedButton(onClick = onGigaam, modifier = Modifier.fillMaxWidth()) { Text("Проверка файла GigaAM") }
        OutlinedButton(onClick = onSound, modifier = Modifier.fillMaxWidth()) { Text("Проверка звука") }
        OutlinedButton(onClick = onCompare, modifier = Modifier.fillMaxWidth()) { Text("Сравнение движков") }
        OutlinedButton(onClick = onCheck, modifier = Modifier.fillMaxWidth()) { Text("Проверка записи") }
        OutlinedButton(onClick = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("диагностика", report.ifBlank { "нет данных" }))
        }, modifier = Modifier.fillMaxWidth()) { Text("Скопировать диагностику") }
        if (report.isNotBlank()) Text(report, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun timer(seconds: Int): String = "%02d:%02d".format(seconds / 60, seconds % 60)

private fun engineCaption(engine: RecognitionEngine): String = when (engine) {
    RecognitionEngine.GIGAAM -> "GigaAM · Локальное распознавание"
    RecognitionEngine.YANDEX -> "Yandex SpeechKit · облако"
    RecognitionEngine.GIGACHAT -> "GigaChat · облако"
    RecognitionEngine.LOCAL -> "Телефон · локальное распознавание"
}

private fun liveStatus(state: ru.therapycopilot.app.hearing.SessionUiState, recording: Boolean): String {
    val status = state.transcript.status
    return when {
        status.isNotBlank() -> status
        recording && state.live.paused -> "Запись приостановлена."
        recording -> "Слушаю…"
        state.transcript.lines.isNotEmpty() -> "Встреча сохранена."
        else -> "Стенограмма появится во время разговора."
    }
}
