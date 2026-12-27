package ru.therapycopilot.audio

enum class OutputKind {
    HEADSET,
    SPEAKER,
    CAR,
    UNKNOWN,
}

data class OutputDevice(
    val id: Int,
    val type: Int,
    val name: String,
    val kind: OutputKind,
)

object AndroidOutputTypes {
    const val BUILTIN_EARPIECE = 1
    const val BUILTIN_SPEAKER = 2
    const val WIRED_HEADSET = 3
    const val WIRED_HEADPHONES = 4
    const val LINE_ANALOG = 5
    const val LINE_DIGITAL = 6
    const val BLUETOOTH_SCO = 7
    const val BLUETOOTH_A2DP = 8
    const val HDMI = 9
    const val HDMI_ARC = 10
    const val USB_DEVICE = 11
    const val DOCK = 13
    const val FM = 14
    const val AUX_LINE = 19
    const val BUS = 21
    const val USB_HEADSET = 22
    const val HEARING_AID = 23
    const val BLE_HEADSET = 26
    const val BLE_SPEAKER = 27
    const val BLE_BROADCAST = 30
}

object OutputPolicy {
    fun kindOf(type: Int): OutputKind = when (type) {
        AndroidOutputTypes.WIRED_HEADSET,
        AndroidOutputTypes.WIRED_HEADPHONES,
        AndroidOutputTypes.BLUETOOTH_A2DP,
        AndroidOutputTypes.USB_HEADSET,
        AndroidOutputTypes.BLE_HEADSET,
        -> OutputKind.HEADSET
        AndroidOutputTypes.BUILTIN_SPEAKER,
        AndroidOutputTypes.BUILTIN_EARPIECE,
        AndroidOutputTypes.BLE_SPEAKER,
        AndroidOutputTypes.BLE_BROADCAST,
        AndroidOutputTypes.HDMI,
        AndroidOutputTypes.HDMI_ARC,
        AndroidOutputTypes.LINE_ANALOG,
        AndroidOutputTypes.LINE_DIGITAL,
        AndroidOutputTypes.AUX_LINE,
        AndroidOutputTypes.DOCK,
        -> OutputKind.SPEAKER
        AndroidOutputTypes.BUS -> OutputKind.CAR
        else -> OutputKind.UNKNOWN
    }

    fun allowed(type: Int): Boolean = kindOf(type) == OutputKind.HEADSET

    fun routeMatches(
        confirmedId: Int,
        confirmedType: Int,
        actualId: Int?,
        actualType: Int?,
    ): Boolean {
        if (actualId == null || actualType == null) return false
        if (!allowed(confirmedType) || !allowed(actualType)) return false
        return confirmedId == actualId && confirmedType == actualType
    }
}
