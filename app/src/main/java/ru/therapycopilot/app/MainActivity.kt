package ru.therapycopilot.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.therapycopilot.app.hearing.CheckViewModel
import ru.therapycopilot.app.hearing.ComparisonViewModel
import ru.therapycopilot.app.hearing.GigaamViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.SessionViewModel
import ru.therapycopilot.app.hearing.SoundCheckViewModel
import ru.therapycopilot.app.ui.CheckScreen
import ru.therapycopilot.app.ui.ComparisonScreen
import ru.therapycopilot.app.ui.PocketApp
import ru.therapycopilot.app.ui.SoundCheckScreen
import ru.therapycopilot.app.ui.ThemeMode
import ru.therapycopilot.app.ui.TherapyTheme

class MainActivity : ComponentActivity() {
    private val hearingViewModel: HearingViewModel by viewModels()
    private val comparisonViewModel: ComparisonViewModel by viewModels()
    private val soundCheckViewModel: SoundCheckViewModel by viewModels()
    private val checkViewModel: CheckViewModel by viewModels()
    private val sessionViewModel: SessionViewModel by viewModels()
    private val gigaamViewModel: GigaamViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenshots = ScreenshotStore(this)
        val prefs = getSharedPreferences("appearance", MODE_PRIVATE)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            var theme by remember { mutableStateOf(ThemeMode.entries.firstOrNull { it.name == prefs.getString("theme", ThemeMode.LIGHT.name) } ?: ThemeMode.LIGHT) }
            var textSp by remember { mutableIntStateOf(prefs.getInt("text", 18)) }
            TherapyTheme(theme) {
                var lab by remember { mutableStateOf("") }
                var screenshotsAllowed by remember { mutableStateOf(screenshots.allowed()) }
                LaunchedEffect(screenshotsAllowed) {
                    if (screenshotsAllowed) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                }
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (lab) {
                        "sound" -> LabScroll { SoundCheckScreen(soundCheckViewModel, hearingViewModel, onBack = { lab = "" }) }
                        "compare" -> LabScroll { ComparisonScreen(comparisonViewModel, hearingViewModel, onBack = { lab = "" }) }
                        "check" -> LabScroll { CheckScreen(checkViewModel, hearingViewModel, onBack = { lab = "" }) }
                        else -> PocketApp(
                            session = sessionViewModel,
                            hearing = hearingViewModel,
                            gigaam = gigaamViewModel,
                            screenshotsAllowed = screenshotsAllowed,
                            onScreenshotsAllowed = {
                                screenshots.setAllowed(it)
                                screenshotsAllowed = it
                            },
                            themeMode = theme,
                            onThemeMode = {
                                theme = it
                                prefs.edit().putString("theme", it.name).apply()
                            },
                            textSp = textSp,
                            onTextSp = {
                                textSp = it
                                prefs.edit().putInt("text", it).apply()
                            },
                            onOpenSound = { lab = "sound" },
                            onOpenCompare = { lab = "compare" },
                            onOpenCheck = { lab = "check" },
                            labPage = lab,
                            onLabPage = { lab = it },
                        )
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun LabScroll(content: @androidx.compose.runtime.Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}
