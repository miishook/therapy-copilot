package ru.therapycopilot.speech

/**
 * Bounded queue of microphone blocks.
 * Capture copies each block in and returns. Recognition drains from the other side.
 */
class PcmBlockQueue(private val maxSamples: Int = 180 * 16_000) {
    private val blocks = ArrayDeque<ShortArray>()
    private var queued = 0
    var skippedSamples: Long = 0
        private set
    var acceptedSamples: Long = 0
        private set

    @Synchronized
    fun offer(pcm: ShortArray): Boolean {
        if (pcm.isEmpty()) return true
        if (queued + pcm.size > maxSamples) {
            skippedSamples += pcm.size
            return false
        }
        blocks.addLast(pcm.copyOf())
        queued += pcm.size
        acceptedSamples += pcm.size
        return true
    }

    @Synchronized
    fun poll(): ShortArray? {
        val block = blocks.removeFirstOrNull() ?: return null
        queued -= block.size
        return block
    }

    @Synchronized
    fun queuedSamples(): Int = queued

    @Synchronized
    fun clear() {
        blocks.clear()
        queued = 0
    }
}
