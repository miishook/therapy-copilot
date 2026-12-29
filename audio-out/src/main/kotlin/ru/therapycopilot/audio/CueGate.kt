package ru.therapycopilot.audio

class CueGate {
    var voiceAllowed: Boolean = false
        private set
    var busy: Boolean = false
        private set
    var generation: Int = 0
        private set

    fun confirmProbe() {
        voiceAllowed = true
    }

    fun onRouteLost() {
        voiceAllowed = false
        busy = false
        generation += 1
    }

    fun beginRequest(): Int? {
        if (busy) return null
        busy = true
        return generation
    }

    fun stillCurrent(token: Int): Boolean = token == generation

    fun finish(token: Int) {
        if (token == generation) busy = false
    }

    fun cancelCurrent() {
        generation += 1
        busy = false
    }
}
