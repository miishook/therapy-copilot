package ru.therapycopilot.app.hearing

import android.media.AudioManager
import android.os.Build

object MediaRouteKeeper {
    fun keepMediaPlayback(manager: AudioManager) {
        if (HearingRuntime.bluetoothMicCapture) return
        manager.mode = AudioManager.MODE_NORMAL
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching { manager.clearCommunicationDevice() }
        }
        @Suppress("DEPRECATION")
        if (manager.isBluetoothScoOn) {
            @Suppress("DEPRECATION")
            manager.isBluetoothScoOn = false
            @Suppress("DEPRECATION")
            manager.stopBluetoothSco()
        }
    }
}
