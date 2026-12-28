package ru.therapycopilot.app.hearing

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import ru.therapycopilot.audio.InputPolicy

object WirelessMicRoute {
    fun activate(manager: AudioManager, name: String, type: Int): Boolean {
        val target = manager.availableCommunicationDevices.firstOrNull { device ->
            device.type == type && InputPolicy.sameName(deviceName(device), name)
        } ?: manager.availableCommunicationDevices.firstOrNull { device ->
            device.type == type && !InputPolicy.earpieceMic(deviceName(device), device.type, headsetNames(manager))
        } ?: return false
        if (InputPolicy.earpieceMic(deviceName(target), target.type, headsetNames(manager))) {
            return false
        }
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (manager.communicationDevice?.id != target.id && !manager.setCommunicationDevice(target)) {
            release(manager)
            return false
        }
        val started = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - started < 3_000) {
            if (manager.communicationDevice?.id == target.id) {
                Thread.sleep(500)
                HearingRuntime.bluetoothMicCapture = true
                return true
            }
            Thread.sleep(100)
        }
        release(manager)
        return false
    }

    fun release(manager: AudioManager) {
        HearingRuntime.bluetoothMicCapture = false
        runCatching { manager.clearCommunicationDevice() }
        manager.mode = AudioManager.MODE_NORMAL
        MediaRouteKeeper.keepMediaPlayback(manager)
    }

    fun headsetNames(manager: AudioManager): List<String> =
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { device ->
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            .map { deviceName(it) }

    private fun deviceName(device: AudioDeviceInfo): String =
        device.productName?.toString()?.ifBlank { null } ?: InputPolicy.title("", device.type)
}
