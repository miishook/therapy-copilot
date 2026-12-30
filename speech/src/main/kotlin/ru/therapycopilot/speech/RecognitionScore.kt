package ru.therapycopilot.speech

data class RecognitionScore(
    val wordErrorRate: Double,
    val insertedPhrases: Int,
    val rewrittenPhrases: Int,
)

/**
 * Counts inserted runs of at least two extra words, and reference sentences
 * whose words were mostly replaced rather than simply dropped.
 */
object RecognitionScorecard {
    fun score(reference: String, hypothesis: String): RecognitionScore {
        val ref = WordErrorRate.normalize(reference)
        val hyp = WordErrorRate.normalize(hypothesis)
        val steps = WordErrorRate.align(reference, hypothesis)
        var inserted = 0
        var run = 0
        for ((refIndex, hypIndex) in steps) {
            if (refIndex == null && hypIndex != null) {
                run++
            } else {
                if (run >= 2) inserted++
                run = 0
            }
        }
        if (run >= 2) inserted++

        val sentences = reference.split(Regex("[.!?]+")).map { WordErrorRate.normalize(it) }.filter { it.size >= 4 }
        var rewritten = 0
        var cursor = 0
        for (sentence in sentences) {
            val start = cursor
            val end = (cursor + sentence.size).coerceAtMost(ref.size)
            cursor = end
            val hypWords = ArrayList<String>()
            var substitutions = 0
            var deletions = 0
            for ((refIndex, hypIndex) in steps) {
                if (refIndex != null && refIndex in start until end) {
                    if (hypIndex == null) deletions++
                    else {
                        hypWords += hyp[hypIndex]
                        if (ref[refIndex] != hyp[hypIndex]) substitutions++
                    }
                }
            }
            val span = (end - start).coerceAtLeast(1)
            if (substitutions * 2 >= span && deletions * 2 < span && hypWords.isNotEmpty()) rewritten++
        }
        return RecognitionScore(WordErrorRate.rate(reference, hypothesis), inserted, rewritten)
    }
}
