package ru.therapycopilot.speechkit

data class SpeakerPhrase(
    val channelTag: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val normalized: Boolean,
    val wordTimes: Boolean,
)

object FullDataSpeakers {
    fun speakerTitle(channelTag: String, order: List<String>): String {
        val index = order.indexOf(channelTag)
        return when (index) {
            0 -> "Спикер 1"
            1 -> "Спикер 2"
            else -> "Не определено"
        }
    }

    fun uniqueTags(phrases: List<SpeakerPhrase>): List<String> =
        phrases.map { it.channelTag }.filter { it.isNotBlank() }.distinct()

    /** Visual paragraphs only. speaker identity stays the channel tag. */
    fun paragraphs(text: String, limit: Int = 280): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= limit) return listOf(clean)
        val parts = ArrayList<String>()
        val sentences = clean.split(Regex("(?<=[.!?…])\\s+"))
        var current = StringBuilder()
        for (sentence in sentences) {
            if (current.isNotEmpty() && current.length + sentence.length + 1 > limit) {
                parts += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }
}

object PcmWav {
    fun wrap(pcm: ByteArray, sampleRate: Int = SpeechkitProto.SAMPLE_RATE): ByteArray {
        require(pcm.size % 2 == 0)
        val header = ByteArray(44)
        fun ascii(at: Int, text: String) = text.forEachIndexed { index, char -> header[at + index] = char.code.toByte() }
        fun le16(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
        }
        fun le32(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
            header[at + 2] = ((value shr 16) and 0xff).toByte()
            header[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        ascii(0, "RIFF")
        le32(4, 36 + pcm.size)
        ascii(8, "WAVE")
        ascii(12, "fmt ")
        le32(16, 16)
        le16(20, 1)
        le16(22, 1)
        le32(24, sampleRate)
        le32(28, sampleRate * 2)
        le16(32, 2)
        le16(34, 16)
        ascii(36, "data")
        le32(40, pcm.size)
        return header + pcm
    }

    fun inspect(wav: ByteArray): WavInfo {
        require(wav.size >= 44) { "wav header" }
        fun ascii(at: Int, size: Int) = wav.copyOfRange(at, at + size).toString(Charsets.US_ASCII)
        fun le16(at: Int) = (wav[at].toInt() and 0xff) or ((wav[at + 1].toInt() and 0xff) shl 8)
        fun le32(at: Int) = (wav[at].toInt() and 0xff) or
            ((wav[at + 1].toInt() and 0xff) shl 8) or
            ((wav[at + 2].toInt() and 0xff) shl 16) or
            ((wav[at + 3].toInt() and 0xff) shl 24)
        val dataBytes = le32(40)
        return WavInfo(
            riff = ascii(0, 4) == "RIFF" && ascii(8, 4) == "WAVE",
            pcm = le16(20) == 1,
            channels = le16(22),
            sampleRate = le32(24),
            bits = le16(34),
            dataBytes = dataBytes,
            durationMs = if (le32(24) == 0) 0 else dataBytes * 1000L / (le32(24) * 2),
        )
    }
}

data class WavInfo(
    val riff: Boolean,
    val pcm: Boolean,
    val channels: Int,
    val sampleRate: Int,
    val bits: Int,
    val dataBytes: Int,
    val durationMs: Long,
)
