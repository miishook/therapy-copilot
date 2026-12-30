package ru.therapycopilot.audio

data class InputDevice(
    val id: Int,
    val type: Int,
    val name: String,
)

object AndroidInputTypes {
    const val BUILTIN_MIC = 15
    const val BLUETOOTH_SCO = 7
    const val WIRED_HEADSET = 3
    const val USB_DEVICE = 11
    const val USB_HEADSET = 22
    const val BLE_HEADSET = 26
    const val TELEPHONY = 18
}

object InputPolicy {
    fun allowed(type: Int): Boolean = when (type) {
        AndroidInputTypes.BUILTIN_MIC,
        AndroidInputTypes.WIRED_HEADSET,
        AndroidInputTypes.USB_DEVICE,
        AndroidInputTypes.USB_HEADSET,
        AndroidInputTypes.BLUETOOTH_SCO,
        AndroidInputTypes.BLE_HEADSET,
        -> true
        else -> false
    }

    fun external(type: Int): Boolean = allowed(type) && type != AndroidInputTypes.BUILTIN_MIC

    fun wirelessBluetooth(type: Int): Boolean =
        type == AndroidInputTypes.BLUETOOTH_SCO || type == AndroidInputTypes.BLE_HEADSET

    fun sameName(left: String, right: String): Boolean {
        val a = left.trim()
        val b = right.trim()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.equals(b, ignoreCase = true)) return true
        return a.length >= 4 && b.length >= 4 &&
            (a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true))
    }

    fun earpieceMic(inputName: String, inputType: Int, headsetNames: Collection<String>): Boolean =
        wirelessBluetooth(inputType) && headsetNames.any { sameName(inputName, it) }

    fun rejectedLine(name: String, type: Int): String = when (type) {
        AndroidInputTypes.BLUETOOTH_SCO,
        AndroidInputTypes.BLE_HEADSET,
        -> "Микрофон наушника не используется: $name"
        else -> "Нельзя выбрать микрофон: $name"
    }

    fun title(name: String, type: Int): String = when (type) {
        AndroidInputTypes.BUILTIN_MIC -> "Микрофон телефона"
        AndroidInputTypes.BLUETOOTH_SCO,
        AndroidInputTypes.BLE_HEADSET,
        -> "Беспроводной микрофон: $name"
        AndroidInputTypes.USB_DEVICE,
        AndroidInputTypes.USB_HEADSET,
        -> "USB-микрофон: $name"
        AndroidInputTypes.WIRED_HEADSET -> "Проводной микрофон: $name"
        else -> name
    }
}
