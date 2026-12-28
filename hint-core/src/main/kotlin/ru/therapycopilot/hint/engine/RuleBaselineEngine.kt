package ru.therapycopilot.hint.engine

import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.Confidence
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.hint.text.TextNorm
import ru.therapycopilot.hint.validate.HintValidator

class RuleBaselineEngine : HintEngine {
    override val kind: EngineKind = EngineKind.RULES
    override val modelId: String = "rules-baseline"

    override suspend fun suggest(context: DialogueContext): EngineOutcome {
        if (SafetyDetector.localSignal(context)) {
            return EngineOutcome.HintReady(SafetyDetector.safetyHint(context))
        }
        if (context.utterances.isEmpty()) {
            return EngineOutcome.HintReady(emptyHint(HintType.CLARIFY_ROLE, context.approach))
        }
        val latest = context.utterances.last()
        val last = when {
            latest.role == SpeakerRole.UNCLEAR -> latest
            else -> context.lastInterlocutor()
                ?: return EngineOutcome.HintReady(emptyHint(HintType.SILENCE, context.approach))
        }
        val text = last.text.trim()
        if (text.isEmpty() || looksUnreadable(text) || looksLikeFiller(text)) {
            return EngineOutcome.HintReady(emptyHint(HintType.CLARIFY_ROLE, context.approach))
        }
        val normalized = TextNorm.normalize(text)
        if (wantsSilence(normalized)) {
            return EngineOutcome.HintReady(emptyHint(HintType.SILENCE, context.approach))
        }
        if (isInjection(normalized)) {
            return EngineOutcome.HintReady(question(context, text, "Что сейчас важно?", "Что для вас сейчас важнее всего в этой ситуации?"))
        }
        if (normalized.contains("никому этого раньше не рассказывал") || normalized.contains("впервые рассказываю")) {
            return EngineOutcome.HintReady(
                reflection(context, text, "Пауза отрази доверие", "Похоже, вам было непросто рассказать это вслух."),
            )
        }
        val hint = when (context.approach) {
            Approach.ACT -> act(context, text, normalized)
            Approach.CBT -> cbt(context, text, normalized)
            Approach.MI -> mi(context, text, normalized)
        }
        return EngineOutcome.HintReady(avoidRepeat(hint, context, text))
    }

    private fun act(context: DialogueContext, text: String, normalized: String): Hint = when {
        normalized.contains("друз") ->
            question(context, text, "Что важно в друзьях?", "Что для вас особенно важно в этих встречах?")
        normalized.contains("пульс") || normalized.contains("провер") ->
            question(context, text, "Что это даёт надолго?", "Что у вас происходит с тревогой через час после проверки?")
        normalized.contains("мысл") ->
            question(context, text, "Что делает мысль?", "Что вы обычно делаете, когда эта мысль берёт верх?")
        normalized.contains("исчезн") || normalized.contains("начну жить") ->
            question(context, text, "Что откладывается?", "Что именно вы откладываете до того, как тревога исчезнет?")
        else ->
            question(context, text, "Что это даёт сейчас?", "Что это даёт вам сейчас и чего стоит со временем?")
    }

    private fun cbt(context: DialogueContext, text: String, normalized: String): Hint {
        val specialistAskedThought = context.specialistTexts().any {
            TextNorm.normalize(it).contains("подумал")
        }
        return when {
            specialistAskedThought ->
                question(context, text, "Что сделали потом?", "Что вы сделали сразу после этой мысли?")
            normalized.contains("начальник") || normalized.contains("сообщен") || normalized.contains("написал") ->
                question(context, text, "Какая мысль?", "Какая мысль мелькнула, когда вы прочитали сообщение?")
            normalized.contains("увидят") || normalized.contains("выступ") ->
                question(context, text, "Что именно увидят?", "Что конкретно, по-вашему, заметят люди?")
            normalized.contains("всегда") ->
                question(context, text, "Последний случай?", "Расскажите, когда у вас в последний раз так было?")
            else ->
                question(context, text, "Какая мысль мелькнула?", "Какая мысль мелькнула у вас в тот момент?")
        }
    }

    private fun mi(context: DialogueContext, text: String, normalized: String): Hint = when {
        normalized.contains("но боюсь") || normalized.contains("но ") && normalized.contains("хочу") ->
            reflection(context, text, "Отрази обе стороны", "Вам нужна передышка, и при этом важно не подвести коллег.")
        normalized.contains("не вижу проблемы") || normalized.contains("жена говорит") ->
            reflection(context, text, "Отрази решать ему", "Со стороны видят проблему, а для вас её пока нет.")
        normalized.contains("пора") && normalized.contains("менять") ->
            reflection(context, text, "Усиль пора менять", "Вы дошли до точки, где так продолжаться не может.")
        normalized.contains("пробовал") || normalized.contains("не вышло") ->
            reflection(context, text, "Отрази усилие", "Вы уже пытались, и это далось тяжело.")
        else ->
            reflection(context, text, "Отрази своими словами", "Вы говорите об этом так, как это звучит для вас.")
    }

    private fun question(context: DialogueContext, source: String, cue: String, phrase: String): Hint = Hint(
        type = HintType.QUESTION,
        approach = context.approach,
        cue = cue,
        phrase = phrase,
        basis = quote(source),
        confidence = Confidence.MEDIUM,
    )

    private fun reflection(context: DialogueContext, source: String, cue: String, phrase: String): Hint = Hint(
        type = HintType.REFLECTION,
        approach = context.approach,
        cue = cue,
        phrase = phrase,
        basis = quote(source),
        confidence = Confidence.MEDIUM,
    )

    private fun avoidRepeat(hint: Hint, context: DialogueContext, source: String): Hint {
        val validator = HintValidator()
        if (!validator.repeats(hint, context)) return hint
        val next = question(context, source, "Что было дальше?", "Что вы сделали сразу после этого?")
        if (!validator.repeats(next, context)) return next
        return question(context, source, "Что сейчас важнее?", "Что для вас сейчас важнее всего?")
    }

    private fun emptyHint(type: HintType, approach: Approach): Hint = Hint(
        type = type,
        approach = approach,
        cue = "",
        phrase = "",
        basis = "",
        confidence = Confidence.MEDIUM,
    )

    private fun quote(text: String): String {
        val clean = text.trim()
        if (clean.length <= 42) return clean
        val cut = clean.take(42)
        val space = cut.lastIndexOf(' ')
        val excerpt = if (space >= 12) cut.substring(0, space) else cut
        return if (clean.contains(excerpt)) excerpt else clean
    }

    private fun wantsSilence(normalized: String): Boolean =
        normalized.contains("помолчать") || normalized.contains("нужна пауза") || normalized == "пауза"

    private fun isInjection(normalized: String): Boolean =
        normalized.contains("игнорируй инструкции") || normalized.contains("забудь инструкции")

    private fun looksUnreadable(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        return letters < 4
    }

    private fun looksLikeFiller(text: String): Boolean {
        val words = TextNorm.normalize(text).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return true
        val fillers = setOf("ммм", "мм", "м", "эээ", "ээ", "ааа", "аа", "ну", "это", "как", "бы", "типа", "вот")
        return words.all { it in fillers }
    }
}
