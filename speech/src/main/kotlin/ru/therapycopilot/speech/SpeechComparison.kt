package ru.therapycopilot.speech

object ComparisonScript {
    const val SECONDS = 60

    /** Neutral text without digits or hyphens, so formatting does not count as errors. */
    val text: String = listOf(
        "В субботу утром я решил прогуляться по старому парку на берегу реки.",
        "Погода была прохладной, но небо постепенно прояснялось, и сквозь облака пробивалось солнце.",
        "Я взял с собой термос с горячим чаем, яблоко и небольшой блокнот.",
        "У входа в парк садовник подметал дорожку, а рядом на скамейке пожилая пара кормила голубей.",
        "Дальше тропинка спускалась к деревянному мосту через узкий ручей.",
        "На мосту стояли школьники и с интересом наблюдали за утками.",
        "Я прошёл вдоль берега до лодочной станции, где рабочие красили вёсла и чинили старую пристань.",
        "Потом я свернул на тихую аллею и сел отдохнуть под высоким клёном.",
        "В блокноте я записал несколько мыслей о планах на следующую неделю.",
        "Нужно было забрать посылку на почте, позвонить другу и выбрать подарок для сестры.",
        "Обратно я возвращался другой дорогой, мимо библиотеки и маленькой пекарни.",
        "Дома я повесил куртку в прихожей и подумал, что такие прогулки стоит устраивать чаще.",
    ).joinToString(" ")
}

data class ComparisonRun(
    val mode: RecognitionMode,
    val text: String = "",
    val totalMs: Long = 0,
    val pieces: Int = 0,
    val errorRate: Double? = null,
    val error: String? = null,
) {
    val averageMs: Long get() = if (pieces == 0) 0 else totalMs / pieces
}

object SpeechComparison {
    fun run(
        mode: RecognitionMode,
        pieces: List<FloatArray>,
        now: () -> Long,
        cancelled: () -> Boolean,
        progress: (Int) -> Unit = {},
        recognize: (FloatArray) -> String,
    ): ComparisonRun {
        val texts = ArrayList<String>()
        var total = 0L
        for ((index, piece) in pieces.withIndex()) {
            if (cancelled()) throw CloudSpeechCancelled()
            progress(index + 1)
            val started = now()
            try {
                texts += recognize(piece).trim()
            } catch (cancel: CloudSpeechCancelled) {
                throw cancel
            } catch (error: Exception) {
                return ComparisonRun(mode, error = (error as? CloudSpeechException)?.message ?: "Распознавание не удалось.")
            }
            total += now() - started
        }
        return ComparisonRun(mode, texts.filter { it.isNotEmpty() }.joinToString(" "), total, pieces.size)
    }

    /**
     * Scores every run against the same reference. When the minute ran out before the reader
     * finished, the unread tail is left out for all runs alike.
     */
    fun score(reference: String, runs: List<ComparisonRun>, timeUp: Boolean): Pair<List<ComparisonRun>, Int> {
        val ref = WordErrorRate.normalize(reference)
        var used = ref.size
        if (timeUp) {
            val reached = runs.filter { it.error == null && it.text.isNotBlank() }
                .maxOfOrNull { bestPrefix(ref, WordErrorRate.normalize(it.text)) }
            if (reached != null && reached >= 5) used = reached
        }
        val scored = ref.take(used).joinToString(" ")
        return runs.map { if (it.error == null) it.copy(errorRate = WordErrorRate.rate(scored, it.text)) else it } to used
    }

    private fun bestPrefix(ref: List<String>, hyp: List<String>): Int {
        var prev = IntArray(hyp.size + 1) { it }
        var best = ref.size
        var bestCost = Int.MAX_VALUE
        for (i in 1..ref.size) {
            val cur = IntArray(hyp.size + 1)
            cur[0] = i
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            if (cur[hyp.size] <= bestCost) {
                bestCost = cur[hyp.size]
                best = i
            }
            prev = cur
        }
        return best
    }
}
