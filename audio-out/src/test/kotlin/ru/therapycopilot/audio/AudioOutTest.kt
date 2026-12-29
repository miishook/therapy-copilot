package ru.therapycopilot.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutTest {
    @Test
    fun wirelessMicIsAllowedAndCueHeadsetMicIsNot() {
        assertTrue(InputPolicy.allowed(AndroidInputTypes.BUILTIN_MIC))
        assertTrue(InputPolicy.wirelessBluetooth(AndroidInputTypes.BLUETOOTH_SCO))
        assertTrue(InputPolicy.wirelessBluetooth(AndroidInputTypes.BLE_HEADSET))
        assertTrue(InputPolicy.allowed(AndroidInputTypes.BLUETOOTH_SCO))
        assertTrue(InputPolicy.earpieceMic("JBL VIBE BEAM", AndroidInputTypes.BLUETOOTH_SCO, listOf("JBL VIBE BEAM")))
        assertFalse(InputPolicy.earpieceMic("Hollyland Lark", AndroidInputTypes.BLUETOOTH_SCO, listOf("JBL VIBE BEAM")))
        assertEquals("Беспроводной микрофон: Hollyland Lark", InputPolicy.title("Hollyland Lark", AndroidInputTypes.BLUETOOTH_SCO))
        assertEquals("Микрофон наушника не используется: JBL", InputPolicy.rejectedLine("JBL", AndroidInputTypes.BLUETOOTH_SCO))
    }

    @Test
    fun headsetTypesAreAllowedAndSpeakerCarUnknownAreNot() {
        assertTrue(OutputPolicy.allowed(AndroidOutputTypes.WIRED_HEADSET))
        assertTrue(OutputPolicy.allowed(AndroidOutputTypes.WIRED_HEADPHONES))
        assertTrue(OutputPolicy.allowed(AndroidOutputTypes.BLUETOOTH_A2DP))
        assertTrue(OutputPolicy.allowed(AndroidOutputTypes.BLE_HEADSET))
        assertTrue(OutputPolicy.allowed(AndroidOutputTypes.USB_HEADSET))
        assertFalse(OutputPolicy.allowed(AndroidOutputTypes.BUILTIN_SPEAKER))
        assertFalse(OutputPolicy.allowed(AndroidOutputTypes.BUILTIN_EARPIECE))
        assertFalse(OutputPolicy.allowed(AndroidOutputTypes.BLE_SPEAKER))
        assertFalse(OutputPolicy.allowed(AndroidOutputTypes.BLUETOOTH_SCO))
        assertFalse(OutputPolicy.allowed(AndroidOutputTypes.USB_DEVICE))
        assertEquals(OutputKind.CAR, OutputPolicy.kindOf(AndroidOutputTypes.BUS))
        assertEquals(OutputKind.UNKNOWN, OutputPolicy.kindOf(999))
    }

    @Test
    fun routeMustMatchConfirmedHeadset() {
        assertTrue(OutputPolicy.routeMatches(4, AndroidOutputTypes.BLUETOOTH_A2DP, 4, AndroidOutputTypes.BLUETOOTH_A2DP))
        assertFalse(OutputPolicy.routeMatches(4, AndroidOutputTypes.BLUETOOTH_A2DP, 2, AndroidOutputTypes.BUILTIN_SPEAKER))
        assertFalse(OutputPolicy.routeMatches(4, AndroidOutputTypes.BLUETOOTH_A2DP, null, null))
        assertFalse(OutputPolicy.routeMatches(4, AndroidOutputTypes.BLUETOOTH_A2DP, 5, AndroidOutputTypes.BLUETOOTH_A2DP))
        assertFalse(OutputPolicy.routeMatches(2, AndroidOutputTypes.BUILTIN_SPEAKER, 2, AndroidOutputTypes.BUILTIN_SPEAKER))
        assertTrue(
            OutputPolicy.routeMatches(
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                9,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                "JBL VIBE BEAM",
                "JBL VIBE BEAM",
            ),
        )
        assertFalse(
            OutputPolicy.routeMatches(
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                9,
                AndroidOutputTypes.BLUETOOTH_SCO,
                "JBL VIBE BEAM",
                "JBL VIBE BEAM",
            ),
        )
    }

    @Test
    fun routeWaitsWhileBluetoothIsStillSettling() {
        assertEquals(
            RouteDecision.WAIT,
            OutputPolicy.observeRoute(4, AndroidOutputTypes.BLUETOOTH_A2DP, null, null, 200),
        )
        assertEquals(
            RouteDecision.WAIT,
            OutputPolicy.observeRoute(
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                2,
                AndroidOutputTypes.BUILTIN_SPEAKER,
                200,
            ),
        )
        assertEquals(
            RouteDecision.MATCH,
            OutputPolicy.observeRoute(
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                200,
            ),
        )
        assertEquals(
            RouteDecision.REJECT,
            OutputPolicy.observeRoute(
                4,
                AndroidOutputTypes.BLUETOOTH_A2DP,
                2,
                AndroidOutputTypes.BUILTIN_SPEAKER,
                OutputPolicy.ROUTE_WAIT_MS,
            ),
        )
        assertEquals(
            "Звук пошёл в динамик, поэтому голос выключен.",
            OutputPolicy.routeFailure(AndroidOutputTypes.BUILTIN_SPEAKER),
        )
        assertEquals(
            "Телефон ещё не подтвердил наушник. Голос выключен.",
            OutputPolicy.routeFailure(null),
        )
        assertEquals(
            "Телефонный профиль, не для подсказки: JBL",
            OutputPolicy.rejectedLine("JBL", AndroidOutputTypes.BLUETOOTH_SCO),
        )
    }

    @Test
    fun duckingDoesNotCountAsRouteLoss() {
        assertTrue(FocusPolicy.interruptsCue(FocusPolicy.LOSS))
        assertTrue(FocusPolicy.interruptsCue(FocusPolicy.LOSS_TRANSIENT))
        assertFalse(FocusPolicy.interruptsCue(FocusPolicy.LOSS_TRANSIENT_CAN_DUCK))
        assertFalse(FocusPolicy.interruptsCue(1))
    }

    @Test
    fun voiceStartsOffAndProbeEnablesIt() {
        val gate = CueGate()
        assertFalse(gate.voiceAllowed)
        gate.confirmProbe()
        assertTrue(gate.voiceAllowed)
    }

    @Test
    fun doublePressIsIgnoredWhileBusy() {
        val gate = CueGate()
        val first = gate.beginRequest()
        assertEquals(0, first)
        assertNull(gate.beginRequest())
        gate.finish(first!!)
        assertEquals(0, gate.beginRequest())
    }

    @Test
    fun cancelCurrentDropsMissedCueAndKeepsVoice() {
        val gate = CueGate()
        gate.confirmProbe()
        val token = gate.beginRequest()!!
        gate.cancelCurrent()
        assertTrue(gate.voiceAllowed)
        assertFalse(gate.stillCurrent(token))
        assertFalse(gate.busy)
    }

    @Test
    fun routeLossResetsVoiceAndDropsMissedCue() {
        val gate = CueGate()
        gate.confirmProbe()
        val token = gate.beginRequest()!!
        gate.onRouteLost()
        assertFalse(gate.voiceAllowed)
        assertFalse(gate.stillCurrent(token))
        assertFalse(gate.busy)
        val next = gate.beginRequest()!!
        assertTrue(gate.stillCurrent(next))
        gate.finish(token)
        assertTrue(gate.busy)
        gate.finish(next)
        assertFalse(gate.busy)
    }

    @Test
    fun pauseWaitSpeaksOnSilenceAndKeepsScreenIfNoPause() {
        assertEquals(PauseDecision.SPEAK, PauseGate.decide(0, speechActive = false, cancelled = false))
        assertNull(PauseGate.decide(1_000, speechActive = true, cancelled = false))
        assertEquals(PauseDecision.SCREEN_ONLY, PauseGate.decide(4_000, speechActive = true, cancelled = false))
        assertEquals(PauseDecision.CANCELLED, PauseGate.decide(10, speechActive = false, cancelled = true))
        assertTrue(PauseGate.speechResumedDuringPlayback(true))
        assertFalse(PauseGate.speechResumedDuringPlayback(false))
    }

    @Test
    fun medianLatencyUsesMeasuredSamples() {
        val stats = LatencyStats()
        assertNull(stats.median())
        stats.add(900)
        stats.add(1_400)
        stats.add(1_100)
        assertEquals(1_100L, stats.median())
        assertEquals(1_100L, stats.last())
        stats.add(2_000)
        assertEquals(1_250L, stats.median())
    }
}
