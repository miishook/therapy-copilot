package ru.therapycopilot.app

import android.os.Bundle
import android.view.KeyEvent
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.therapycopilot.app.hearing.CheckViewModel
import ru.therapycopilot.app.hearing.SessionViewModel
import ru.therapycopilot.app.hearing.ComparisonViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.SoundCheckViewModel
import ru.therapycopilot.app.ui.CheckScreen
import ru.therapycopilot.app.ui.SessionScreen
import ru.therapycopilot.app.ui.ComparisonScreen
import ru.therapycopilot.app.ui.HearingApp
import ru.therapycopilot.app.ui.SoundCheckScreen
import ru.therapycopilot.app.ui.TherapyTheme

class MainActivity : ComponentActivity() {
    private val hearingViewModel: HearingViewModel by viewModels()
    private val comparisonViewModel: ComparisonViewModel by viewModels()
    private val soundCheckViewModel: SoundCheckViewModel by viewModels()
    private val checkViewModel: CheckViewModel by viewModels()
    private val sessionViewModel: SessionViewModel by viewModels()
    private val gigaamViewModel: ru.therapycopilot.app.hearing.GigaamViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenshots = ScreenshotStore(this)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            TherapyTheme {
                var comparison by remember { mutableStateOf(false) }
                var gigaam by remember { mutableStateOf(false) }
                var soundCheck by remember { mutableStateOf(false) }
                var fileCheck by remember { mutableStateOf(false) }
                var session by remember { mutableStateOf(false) }
                var screenshotsAllowed by remember { mutableStateOf(screenshots.allowed()) }
                LaunchedEffect(screenshotsAllowed) {
                    if (screenshotsAllowed) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
                val setScreenshots: (Boolean) -> Unit = { allowed ->
                    screenshots.setAllowed(allowed)
                    screenshotsAllowed = allowed
                }
                val sessionScroll = rememberScrollState()
                val sessionLines = sessionViewModel.state.collectAsStateWithLifecycle().value.transcript.lines.size
                LaunchedEffect(sessionLines, session) {
                    if (session && sessionScroll.maxValue - sessionScroll.value < 240) {
                        sessionScroll.animateScrollTo(sessionScroll.maxValue)
                    }
                }
                if (soundCheck || comparison || fileCheck || session || gigaam) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(if (session) sessionScroll else rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (comparison) {
                                ComparisonScreen(comparisonViewModel, hearingViewModel, onBack = { comparison = false })
                            } else if (fileCheck) {
                                CheckScreen(checkViewModel, hearingViewModel, onBack = { fileCheck = false })
                            } else if (session) {
                                SessionScreen(sessionViewModel, hearingViewModel, onBack = { session = false })
                            } else if (gigaam) {
                                ru.therapycopilot.app.ui.GigaamScreen(gigaamViewModel, onBack = { gigaam = false })
                            } else {
                                SoundCheckScreen(soundCheckViewModel, hearingViewModel, onBack = { soundCheck = false })
                            }
                        }
                    }
                } else {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HearingApp(
                                viewModel = hearingViewModel,
                                screenshotsAllowed = screenshotsAllowed,
                                onScreenshotsAllowed = setScreenshots,
                                onOpenSoundCheck = { soundCheck = true },
                                onOpenComparison = { comparison = true },
                                onOpenCheck = { fileCheck = true },
                                onOpenSession = { session = true },
                                onOpenGigaam = { gigaam = true },
                            )
                        }
                    }
                }
            }
        }
    }
}
