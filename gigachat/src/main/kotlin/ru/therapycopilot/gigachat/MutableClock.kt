package ru.therapycopilot.gigachat

fun interface EpochClock {
    fun nowMillis(): Long
}

class SystemEpochClock : EpochClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

class MutableClock(startMillis: Long) : EpochClock {
    @Volatile
    private var now: Long = startMillis

    override fun nowMillis(): Long = now

    fun set(millis: Long) {
        now = millis
    }

    fun advanceMinutes(minutes: Long) {
        now += minutes * 60_000
    }
}
