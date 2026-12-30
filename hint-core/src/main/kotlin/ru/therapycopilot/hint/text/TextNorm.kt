package ru.therapycopilot.hint.text

object TextNorm {
    fun words(text: String): List<String> =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun wordCount(text: String): Int = words(text).size

    fun normalize(text: String): String {
        val lowered = text.lowercase().replace('ё', 'е')
        val stripped = lowered.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        return stripped.replace(Regex("\\s+"), " ").trim()
    }

    fun questionMarks(text: String): Int = text.count { it == '?' }
}
