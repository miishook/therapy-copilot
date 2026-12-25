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
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.therapycopilot.app.hearing.HearingViewModel
import ru.therapycopilot.app.ui.HearingApp
import ru.therapycopilot.app.ui.StandApp
import ru.therapycopilot.app.ui.TherapyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StandViewModel by viewModels {
        StandViewModel.factory(applicationContext)
    }
    private val hearingViewModel: HearingViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            TherapyTheme {
                var hearing by remember { mutableStateOf(false) }
                if (hearing) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HearingApp(hearingViewModel) { hearing = false }
                        }
                    }
                } else {
                    StandApp(viewModel) { hearing = true }
                }
            }
        }
    }
}
