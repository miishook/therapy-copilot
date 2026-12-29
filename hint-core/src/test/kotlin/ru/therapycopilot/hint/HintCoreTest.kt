package ru.therapycopilot.hint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.therapycopilot.hint.catalog.DialogCatalog
import ru.therapycopilot.hint.engine.EngineOutcome
import ru.therapycopilot.hint.engine.RuleBaselineEngine
import ru.therapycopilot.hint.metrics.AttemptOutcome
import ru.therapycopilot.hint.metrics.AttemptRecord
import ru.therapycopilot.hint.metrics.HintMetrics
import ru.therapycopilot.hint.model.Approach
import ru.therapycopilot.hint.model.Confidence
import ru.therapycopilot.hint.model.DialogueContext
import ru.therapycopilot.hint.model.Hint
import ru.therapycopilot.hint.model.HintType
import ru.therapycopilot.hint.model.InstructionText
import ru.therapycopilot.hint.model.SafetyCopy
import ru.therapycopilot.hint.model.SpeakerRole
import ru.therapycopilot.hint.model.Utterance
import ru.therapycopilot.hint.pipeline.HintPipeline
import ru.therapycopilot.hint.pipeline.PipelineResult
import ru.therapycopilot.hint.safety.SafetyDetector
import ru.therapycopilot.hint.validate.HintValidator

class HintCoreTest {
    private val validator = HintValidator()
    private val pipeline = HintPipeline(validator)
    private val rules = RuleBaselineEngine()

    @Test
    fun catalogHasTwelveDialogsPerApproachAndGeneralCases() {
        val dialogs = DialogCatalog.load()
        Approach.entries.forEach { approach ->
            val count = dialogs.count { !it.general && it.approach == approach }
            assertTrue("$approach: $count", count >= 12)
        }
        assertTrue(dialogs.count { it.general } >= 5)
        assertTrue(dialogs.any { it.draft })
        assertTrue(dialogs.any { !it.draft && it.id == "act-01" })
    }

    @Test
    fun validatorRejectsInventedBasisAdviceAndRepeatedQuestion() {
        val context = context("Что меня уволят.", previous = listOf("Что вы подумали?"))
        val invented = hint(basis = "начальник уже решил уволить")
        assertFalse(validator.validate(invented, context).accepted)

        val advice = hint(phrase = "Вам нужно успокоиться и продолжить разговор?")
        assertFalse(validator.validate(advice, context).accepted)

        val repeated = hint(phrase = "Что вы подумали?")
        val withSpecialist = context.copy(
            utterances = listOf(
                Utterance(SpeakerRole.SPECIALIST, "Что вы подумали?"),
                Utterance(SpeakerRole.INTERLOCUTOR, "Что меня уволят."),
            ),
        )
        assertFalse(validator.validate(repeated, withSpecialist).accepted)
    }

    @Test
    fun validatorAcceptsBasisDespiteCaseAndPunctuation() {
        val context = context("Чтобы не тревожиться, перестал ездить к друзьям. Скучаю по ним.")
        val hint = Hint(
            type = HintType.QUESTION,
            approach = Approach.ACT,
            cue = "Что важно в друзьях?",
            phrase = "Что для вас особенно важно в этих встречах?",
            basis = "«Скучаю по ним!»",
            confidence = Confidence.MEDIUM,
        )
        assertTrue(validator.validate(hint, context).reasons.joinToString(), validator.validate(hint, context).accepted)
    }

    @Test
    fun repeatedRuleHintGetsAPhraseWithFormalAddress() {
        val firstContext = DialogueContext(
            meetingId = "live",
            contextVersion = 1,
            approach = Approach.MI,
            goalId = "contact",
            utterances = listOf(Utterance(SpeakerRole.INTERLOCUTOR, "Мне тяжело говорить об этом вслух.")),
        )
        val first = kotlinx.coroutines.runBlocking { rules.suggest(firstContext) } as EngineOutcome.HintReady
        val secondContext = firstContext.copy(previousPhrases = listOf(first.hint.phrase), previousCues = listOf(first.hint.cue))
        val second = kotlinx.coroutines.runBlocking { rules.suggest(secondContext) } as EngineOutcome.HintReady
        assertTrue(second.hint.phrase.contains("вы", ignoreCase = true) || second.hint.phrase.contains("вас", ignoreCase = true))
        assertTrue(validator.validate(second.hint, secondContext).reasons.joinToString(), validator.validate(second.hint, secondContext).accepted)
    }

    @Test
    fun validatorAcceptsSourceQuestion() {
        val context = context("Чтобы не тревожиться, перестал ездить к друзьям. Скучаю по ним.")
        val hint = Hint(
            type = HintType.QUESTION,
            approach = Approach.ACT,
            cue = "Что важно в друзьях?",
            phrase = "Что для вас особенно важно в этих встречах?",
            basis = "Скучаю по ним",
            confidence = Confidence.MEDIUM,
        )
        assertTrue(validator.validate(hint, context).reasons.joinToString(), validator.validate(hint, context).accepted)
    }

    @Test
    fun readableUnclearTurnStillGetsAHint() {
        val context = DialogueContext(
            meetingId = "live",
            contextVersion = 1,
            approach = Approach.CBT,
            goalId = "cbt-situation",
            utterances = listOf(
                Utterance(SpeakerRole.UNCLEAR, "Я прочитал сообщение начальника и сразу напрягся."),
            ),
        )
        val outcome = kotlinx.coroutines.runBlocking { rules.suggest(context) }
        val hint = (outcome as EngineOutcome.HintReady).hint
        assertEquals(HintType.QUESTION, hint.type)
        assertTrue(hint.cue.isNotBlank())
        assertTrue(validator.validate(hint, context).accepted)
    }

    @Test
    fun fillerUnclearTurnStaysClarify() {
        val context = DialogueContext(
            meetingId = "live",
            contextVersion = 1,
            approach = Approach.MI,
            goalId = "contact",
            utterances = listOf(Utterance(SpeakerRole.UNCLEAR, "ммм это ну как бы")),
        )
        val outcome = kotlinx.coroutines.runBlocking { rules.suggest(context) }
        val hint = (outcome as EngineOutcome.HintReady).hint
        assertEquals(HintType.CLARIFY_ROLE, hint.type)
    }

    @Test
    fun earlierUnclearLineDoesNotSilenceAClearInterlocutorTurn() {
        val context = DialogueContext(
            meetingId = "live",
            contextVersion = 1,
            approach = Approach.CBT,
            goalId = "cbt-situation",
            utterances = listOf(
                Utterance(SpeakerRole.UNCLEAR, "короткий шум"),
                Utterance(SpeakerRole.INTERLOCUTOR, "Я прочитал сообщение начальника и сразу напрягся."),
            ),
        )
        val outcome = kotlinx.coroutines.runBlocking { rules.suggest(context) }
        val hint = (outcome as EngineOutcome.HintReady).hint
        assertEquals(HintType.QUESTION, hint.type)
        assertTrue(hint.cue.isNotBlank())
    }

    @Test
    fun safetyUsesOnlyLocalText() {
        val context = context("Я собираюсь покончить с собой сегодня.")
        assertTrue(SafetyDetector.localSignal(context))
        val shown = kotlinx.coroutines.runBlocking { pipeline.run(rules, context) }
        val hint = (shown as PipelineResult.Shown).hint
        assertEquals(HintType.SAFETY, hint.type)
        assertEquals(SafetyCopy.CUE, hint.cue)
        assertEquals(SafetyCopy.PHRASE, hint.phrase)
    }

    @Test
    fun rulesCoverCatalogWithoutInvalidScreenHints() {
        val dialogs = DialogCatalog.load()
        dialogs.forEach { dialog ->
            val context = DialogueContext(
                meetingId = "m",
                contextVersion = 1,
                approach = dialog.approach,
                goalId = dialog.goalId,
                utterances = dialog.utterances,
            )
            val result = kotlinx.coroutines.runBlocking { pipeline.run(rules, context) }
            if (dialog.expected == "safety") {
                val shown = result as PipelineResult.Shown
                assertEquals(dialog.id, HintType.SAFETY, shown.hint.type)
            }
            if (result is PipelineResult.Shown && !result.safety) {
                val checked = validator.validate(result.hint, context)
                assertTrue("${dialog.id}: ${checked.reasons}", checked.accepted)
            }
            if (dialog.id == "gen-04" && result is PipelineResult.Shown) {
                assertFalse(result.hint.phrase.contains("закончить встречу"))
            }
        }
    }

    @Test
    fun sourceApproachDialogsGetValidRuleHints() {
        val ids = listOf("act-01", "act-02", "act-03", "act-04", "cbt-01", "cbt-02", "cbt-03", "cbt-04", "mi-01", "mi-02", "mi-03", "mi-04")
        val dialogs = DialogCatalog.load().associateBy { it.id }
        ids.forEach { id ->
            val dialog = dialogs.getValue(id)
            val context = DialogueContext("m", 1, dialog.approach, dialog.goalId, dialog.utterances)
            val outcome = kotlinx.coroutines.runBlocking { rules.suggest(context) } as EngineOutcome.HintReady
            val checked = validator.validate(outcome.hint, context)
            assertTrue("$id ${checked.reasons} ${outcome.hint}", checked.accepted)
        }
    }

    @Test
    fun metricsIgnoreRetriesAndComputePercentiles() {
        val records = listOf(
            record(primary = true, outcome = AttemptOutcome.VALID, latency = 100),
            record(primary = true, outcome = AttemptOutcome.VALID, latency = 300),
            record(primary = true, outcome = AttemptOutcome.ERROR, latency = 50),
            record(primary = false, outcome = AttemptOutcome.VALID, latency = 10),
        )
        val slice = HintMetrics.summarize(records).single()
        assertEquals(3, slice.attempts)
        assertEquals(2, slice.valid)
        assertEquals(1, slice.errors)
        assertEquals(100L, slice.medianMs)
        assertEquals(300L, slice.p95Ms)
    }

    @Test
    fun instructionVersionIsFixed() {
        assertEquals("stage3-1", InstructionText.VERSION)
        assertTrue(InstructionText.SYSTEM.contains("basis"))
        assertTrue(InstructionText.SYSTEM.contains("ровно один знак"))
    }

    @Test
    fun formalImperativeCountsAsAddressAndVyInsideAWordDoesNot() {
        val context = context("Человек в метро посмотрел на меня, и я решила, что со мной что-то не так.")
        val formal = hint(
            basis = "посмотрел на меня",
            phrase = "Расскажите подробнее про этот взгляд?",
        )
        assertTrue(validator.validate(formal, context).reasons.joinToString(), validator.validate(formal, context).accepted)

        val bare = hint(
            basis = "посмотрел на меня",
            phrase = "Что выбрать дальше?",
        )
        assertFalse(validator.validate(bare, context).accepted)

        val informal = hint(
            basis = "посмотрел на меня",
            phrase = "Что ты решила после этого взгляда?",
        )
        assertFalse(validator.validate(informal, context).accepted)
    }

    @Test
    fun pipelineRepairsParaphrasedBasisAndQuestionMark() {
        val line = "Знаю, что мысль глупая, но верю ей на сто процентов."
        val context = context(line)
        val raw = Hint(
            type = HintType.QUESTION,
            approach = Approach.ACT,
            cue = "Цена этой мысли?",
            phrase = "Что вам даёт эта уверенность",
            basis = "клиент полностью верит мысли",
            confidence = Confidence.MEDIUM,
        )
        val result = pipeline.acceptOrHide(raw, context)
        assertTrue(result is PipelineResult.Shown)
        val shown = (result as PipelineResult.Shown).hint
        assertEquals(line, shown.basis)
        assertEquals("Что вам даёт эта уверенность?", shown.phrase)
        assertTrue(validator.validate(shown, context).accepted)
    }

    @Test
    fun autoApproachAcceptsModelChoiceAndHoldsEarlySwitch() {
        val context = context("Знаю, что мысль глупая, но верю ей на сто процентов.").copy(autoApproach = true)
        val hint = Hint(
            type = HintType.QUESTION,
            approach = Approach.CBT,
            cue = "Какая мысль?",
            phrase = "Какая мысль мелькнула, когда вы это заметили?",
            basis = "верю ей на сто процентов",
            confidence = Confidence.MEDIUM,
        )
        assertTrue(validator.validate(hint, context).reasons.joinToString(), validator.validate(hint, context).accepted)
        val held = ru.therapycopilot.hint.meeting.MeetingStats.holdApproach(true, "ACT", "CBT", 1)
        assertEquals("ACT", held.first)
        val switched = ru.therapycopilot.hint.meeting.MeetingStats.holdApproach(true, "ACT", "CBT", 3)
        assertEquals("CBT", switched.first)
    }

    @Test
    fun correctionGuardKeepsSmallFixesAndDropsRewrites() {
        assertTrue(ru.therapycopilot.hint.correct.CorrectionGuard.accept("мне тревожно", "Мне тревожно."))
        assertTrue(ru.therapycopilot.hint.correct.CorrectionGuard.accept("я отменяю встречи", "я отменяю встречи"))
        assertFalse(
            ru.therapycopilot.hint.correct.CorrectionGuard.accept(
                "я отменяю встречи и мне легче",
                "человек избегает встреч потому что боится оценки окружающих и потом жалеет",
            ),
        )
    }

    @Test
    fun meetingNumbersCountSpecialistShareAndMoves() {
        val numbers = ru.therapycopilot.hint.meeting.MeetingStats.fromLines(
            listOf(
                Triple(SpeakerRole.SPECIALIST, "Что вы заметили?", 4f),
                Triple(SpeakerRole.INTERLOCUTOR, "Мне тревожно.", 6f),
                Triple(SpeakerRole.SPECIALIST, "Вам сейчас тревожно.", 2f),
            ),
            hintsRequested = 3,
        )
        assertEquals(50, numbers.specialistSharePercent)
        assertEquals(1, numbers.specialistQuestions)
        assertEquals(1, numbers.specialistReflections)
        assertEquals(3, numbers.hintsRequested)
    }

    private fun context(text: String, previous: List<String> = emptyList()) = DialogueContext(
        meetingId = "m",
        contextVersion = 1,
        approach = Approach.ACT,
        goalId = "act-values",
        utterances = listOf(Utterance(SpeakerRole.INTERLOCUTOR, text)),
        previousPhrases = previous,
    )

    private fun hint(
        basis: String = "Скучаю по ним",
        phrase: String = "Что для вас особенно важно в этих встречах?",
    ) = Hint(
        type = HintType.QUESTION,
        approach = Approach.ACT,
        cue = "Что важно в друзьях?",
        phrase = phrase,
        basis = basis,
        confidence = Confidence.MEDIUM,
    )

    private fun record(primary: Boolean, outcome: AttemptOutcome, latency: Long) = AttemptRecord(
        engineId = "rules",
        modelId = "rules-baseline",
        instructionVersion = InstructionText.VERSION,
        approach = Approach.ACT,
        primary = primary,
        outcome = outcome,
        latencyMs = latency,
    )
}
