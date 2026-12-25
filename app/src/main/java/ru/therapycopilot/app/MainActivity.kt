package ru.therapycopilot.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import ru.therapycopilot.app.ui.StandApp
import ru.therapycopilot.app.ui.TherapyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: StandViewModel by viewModels {
        StandViewModel.factory(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            TherapyTheme {
                StandApp(viewModel)
            }
        }
    }
}
