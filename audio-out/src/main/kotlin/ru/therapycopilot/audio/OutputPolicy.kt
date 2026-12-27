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
        confirmedName: String = "",
        actualName: String? = null,
    ): Boolean {
        if (actualId == null || actualType == null) return false
        if (!allowed(confirmedType) || !allowed(actualType)) return false
        if (confirmedId == actualId && confirmedType == actualType) return true
        return confirmedType == actualType &&
            confirmedName.isNotBlank() &&
            confirmedName == actualName
    }

    fun observeRoute(
        confirmedId: Int,
        confirmedType: Int,
        actualId: Int?,
        actualType: Int?,
        elapsedMs: Long,
        timeoutMs: Long = ROUTE_WAIT_MS,
        confirmedName: String = "",
        actualName: String? = null,
    ): RouteDecision {
        if (routeMatches(confirmedId, confirmedType, actualId, actualType, confirmedName, actualName)) {
            return RouteDecision.MATCH
        }
        if (elapsedMs >= timeoutMs) return RouteDecision.REJECT
        return RouteDecision.WAIT
    }

    fun sameHeadset(left: OutputDevice, right: OutputDevice): Boolean =
        left.kind == OutputKind.HEADSET &&
            right.kind == OutputKind.HEADSET &&
            left.type == right.type &&
            (left.id == right.id || (left.name.isNotBlank() && left.name == right.name))

    fun routeFailure(actualType: Int?): String = when {
        actualType == null -> "Телефон ещё не подтвердил наушник. Голос выключен."
        actualType == AndroidOutputTypes.BLUETOOTH_SCO ->
            "Телефон открыл телефонный профиль наушника. Голос выключен."
        kindOf(actualType) == OutputKind.SPEAKER -> "Звук пошёл в динамик, поэтому голос выключен."
        kindOf(actualType) == OutputKind.CAR -> "Звук пошёл в автомобиль, поэтому голос выключен."
        kindOf(actualType) == OutputKind.HEADSET -> "Маршрут ушёл в другой наушник. Голос выключен."
        else -> "Маршрут не совпал с выбранным наушником. Голос выключен."
    }

    fun rejectedLine(name: String, type: Int): String = when {
        type == AndroidOutputTypes.BLUETOOTH_SCO -> "Телефонный профиль, не для подсказки: $name"
        kindOf(type) == OutputKind.SPEAKER -> "Не наушник: $name"
        kindOf(type) == OutputKind.CAR -> "Автомобиль: $name"
        else -> "Нельзя выбрать: $name"
    }

    const val ROUTE_WAIT_MS = 1_500L
}

object FocusPolicy {
    const val LOSS = -1
    const val LOSS_TRANSIENT = -2
    const val LOSS_TRANSIENT_CAN_DUCK = -3

    fun interruptsCue(change: Int): Boolean =
        change == LOSS || change == LOSS_TRANSIENT
}

enum class RouteDecision {
    MATCH,
    WAIT,
    REJECT,
}
