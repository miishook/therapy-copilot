package ru.therapycopilot.hint.meeting

import ru.therapycopilot.hint.model.SpeakerRole

data class MeetingNumbers(
    val specialistSharePercent: Int,
    val specialistQuestions: Int,
    val specialistReflections: Int,
    val hintsRequested: Int,
)

object MeetingStats {
    fun fromLines(
        lines: List<Triple<SpeakerRole, String, Float>>,
        hintsRequested: Int,
    ): MeetingNumbers {
        val total = lines.sumOf { it.third.toDouble() }
        val specialistSeconds = lines.filter { it.first == SpeakerRole.SPECIALIST }.sumOf { it.third.toDouble() }
        val share = if (total <= 0.0) 0 else ((specialistSeconds / total) * 100.0).toInt()
        val specialist = lines.filter { it.first == SpeakerRole.SPECIALIST }
        val questions = specialist.count { it.second.contains('?') }
        return MeetingNumbers(
            specialistSharePercent = share,
            specialistQuestions = questions,
            specialistReflections = specialist.size - questions,
            hintsRequested = hintsRequested,
        )
    }

    fun holdApproach(auto: Boolean, current: String, proposed: String, hintsSinceSwitch: Int): Pair<String, Int> {
        if (!auto || proposed == current) return current to hintsSinceSwitch + 1
        if (hintsSinceSwitch < 3) return current to hintsSinceSwitch + 1
        return proposed to 0
    }
}
