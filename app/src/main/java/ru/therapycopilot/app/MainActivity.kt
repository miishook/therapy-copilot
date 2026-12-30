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
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.therapycopilot.app.cue.CueViewModel
import ru.therapycopilot.app.hearing.ComparisonViewModel
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.hearing.SoundCheckViewModel
import ru.therapycopilot.app.meeting.MeetingViewModel
import ru.therapycopilot.app.ui.ComparisonScreen
import ru.therapycopilot.app.ui.HearingApp
import ru.therapycopilot.app.ui.MeetingScreen
import ru.therapycopilot.app.ui.SoundCheckScreen
import ru.therapycopilot.app.ui.StandApp
import ru.therapycopilot.app.ui.TherapyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StandViewModel by viewModels {
        StandViewModel.factory(applicationContext)
    }
    private val hearingViewModel: HearingViewModel by viewModels()
    private val cueViewModel: CueViewModel by viewModels()
    private val meetingViewModel: MeetingViewModel by viewModels()
    private val comparisonViewModel: ComparisonViewModel by viewModels()
    private val soundCheckViewModel: SoundCheckViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenshots = ScreenshotStore(this)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            TherapyTheme {
                var hearing by remember { mutableStateOf(false) }
                var meeting by remember { mutableStateOf(false) }
                var comparison by remember { mutableStateOf(false) }
                var soundCheck by remember { mutableStateOf(false) }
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
                if (soundCheck || comparison) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (comparison) {
                                ComparisonScreen(comparisonViewModel, hearingViewModel, onBack = { comparison = false })
                            } else {
                                SoundCheckScreen(soundCheckViewModel, hearingViewModel, onBack = { soundCheck = false })
                            }
                        }
                    }
                } else if (meeting) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MeetingScreen(
                                meetingViewModel = meetingViewModel,
                                hearingViewModel = hearingViewModel,
                                cueViewModel = cueViewModel,
                                onBack = { meeting = false },
                            )
                        }
                    }
                } else if (hearing) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HearingApp(
                                viewModel = hearingViewModel,
                                cueViewModel = cueViewModel,
                                screenshotsAllowed = screenshotsAllowed,
                                onScreenshotsAllowed = setScreenshots,
                                onBackToStand = { hearing = false },
                                onOpenSoundCheck = { soundCheck = true },
                                onOpenComparison = { comparison = true },
                                onOpenMeeting = {
                                    hearing = false
                                    meeting = true
                                },
                            )
                        }
                    }
                } else {
                    StandApp(
                        viewModel = viewModel,
                        screenshotsAllowed = screenshotsAllowed,
                        onScreenshotsAllowed = setScreenshots,
                        onOpenHearing = { hearing = true },
                        onOpenMeeting = { meeting = true },
                        onOpenSoundCheck = { soundCheck = true },
                        onOpenComparison = { comparison = true },
                    )
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (CueViewModel.cueScreenOpen &&
            event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            cueViewModel.requestCue()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
