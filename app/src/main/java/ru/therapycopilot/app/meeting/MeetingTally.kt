package ru.therapycopilot.app.meeting

import ru.therapycopilot.app.hearing.LiveUtterance
import ru.therapycopilot.hint.meeting.MeetingNumbers
import ru.therapycopilot.hint.meeting.MeetingStats
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.speech.HeardRole

object MeetingTally {
    private val lines = ArrayList<Triple<SpeakerRole, String, Float>>()
    private val ids = ArrayList<Int>()
    private var lastId = 0

    @Synchronized
    fun reset() {
        lines.clear()
        ids.clear()
        lastId = 0
    }

    @Synchronized
    fun record(utterance: LiveUtterance) {
        if (utterance.id <= lastId) return
        lastId = utterance.id
        ids += utterance.id
        lines += Triple(utterance.role.toSpeaker(), utterance.text, utterance.durationSeconds)
    }

    @Synchronized
    fun replace(id: Int, role: HeardRole, text: String) {
        val index = ids.indexOf(id)
        if (index < 0) return
        val duration = lines[index].third
        lines[index] = Triple(role.toSpeaker(), text, duration)
    }

    @Synchronized
    fun numbers(hintsRequested: Int): MeetingNumbers =
        MeetingStats.fromLines(lines.toList(), hintsRequested)

    private fun HeardRole.toSpeaker(): SpeakerRole = when (this) {
        HeardRole.SPECIALIST -> SpeakerRole.SPECIALIST
        HeardRole.INTERLOCUTOR -> SpeakerRole.INTERLOCUTOR
        HeardRole.UNCLEAR -> SpeakerRole.UNCLEAR
    }
}
