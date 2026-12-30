package ru.therapycopilot.app

import ru.therapycopilot.app.hearing.CloudSpeechRuntime
import ru.therapycopilot.gigachat.CloudLane
import ru.therapycopilot.gigachat.CloudSession
import java.util.concurrent.CopyOnWriteArrayList

/** One GigaChat key allows one request at a time, shared by recognition and hints. */
object LabGigaChat {
    val lane = CloudLane()
    val sessions = CopyOnWriteArrayList<CloudSession>()

    @Volatile
    var onKeyChanged: () -> Unit = {}

    fun keyChanged() {
        onKeyChanged()
        CloudSpeechRuntime.keyChanged()
    }
}
