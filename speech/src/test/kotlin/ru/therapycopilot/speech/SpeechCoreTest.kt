package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SpeechCoreTest {
    @Test
    fun wordErrorRateIgnoresCaseYoAndPunctuation() {
        val rate = WordErrorRate.rate("Ёлка, стой!", "елка стой")
        assertEquals(0.0, rate, 0.0001)
    }

    @Test
    fun wordErrorRateCountsSubstitution() {
        val rate = WordErrorRate.rate("один два три", "один четыре три")
        assertEquals(1.0 / 3.0, rate, 0.0001)
    }

    @Test
    fun shortAndMiddleScoresStayUnclear() {
        assertEquals(HeardRole.UNCLEAR, RoleClassifier.classify(0.9f, 0.8f, overlap = false))
        assertEquals(HeardRole.SPECIALIST, RoleClassifier.classify(0.9f, 1.2f, overlap = false))
        assertEquals(HeardRole.UNCLEAR, RoleClassifier.classify(0.45f, 2.4f, overlap = false))
        assertEquals(HeardRole.UNCLEAR, RoleClassifier.classify(0.9f, 2.4f, overlap = true))
        assertEquals(HeardRole.SPECIALIST, RoleClassifier.classify(0.8f, 2.4f, overlap = false))
        assertEquals(HeardRole.INTERLOCUTOR, RoleClassifier.classify(0.1f, 2.4f, overlap = false))
    }

    @Test
    fun zipSlipIsRejected() {
        val bytes = zipOf("../escape.txt" to "nope")
        val dest = createTempDir()
        try {
            SafeArchive.extractZip(ByteArrayInputStream(bytes), dest)
            throw AssertionError("path escape must fail")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("вне каталога"))
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun safeZipExtractsInsideDestination() {
        val bytes = zipOf("pack/tokens.txt" to "а 1")
        val dest = createTempDir()
        try {
            SafeArchive.extractZip(ByteArrayInputStream(bytes), dest)
            assertEquals("а 1", File(dest, "pack/tokens.txt").readText())
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun incompleteModelPackIsRejected() {
        val dest = createTempDir()
        try {
            File(dest, "tokens.txt").writeText("а 1")
            val error = ModelPack.verify(dest, checkHashes = false)
            assertTrue(error!!.contains("encoder") || error.contains("Нет файла") || error.contains("нет файлов"))
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun calibrationScoreUsesLongSegmentsForRoles() {
        val reference = listOf(
            CalibrationTurn(HeardRole.SPECIALIST, "добрый день"),
            CalibrationTurn(HeardRole.INTERLOCUTOR, "я пришел"),
        )
        val heard = listOf(
            HeardSegment(HeardRole.SPECIALIST, "добрый день", 2.5f, 400),
            HeardSegment(HeardRole.INTERLOCUTOR, "я пришел", 2.2f, 800),
            HeardSegment(HeardRole.UNCLEAR, "", 0.8f, 200),
        )
        val result = CalibrationScore.score(reference, heard)
        assertEquals(0.0, result.wordErrorRate, 0.0001)
        assertEquals(1.0, result.roleAccuracy!!, 0.0001)
        assertEquals(400L, result.medianLatencyMs)
        assertEquals(800L, result.maxLatencyMs)
    }

    @Test
    fun calibrationScoreKeepsRolesWhenVadSplitsATurn() {
        val reference = listOf(
            CalibrationTurn(HeardRole.SPECIALIST, "добрый день давайте прочитаем разговор"),
            CalibrationTurn(HeardRole.INTERLOCUTOR, "хорошо я готов читать свою часть"),
        )
        val heard = listOf(
            HeardSegment(HeardRole.SPECIALIST, "добрый день", 2.4f, 300),
            HeardSegment(HeardRole.SPECIALIST, "давайте прочитаем разговор", 2.6f, 320),
            HeardSegment(HeardRole.INTERLOCUTOR, "хорошо я готов", 2.2f, 280),
            HeardSegment(HeardRole.INTERLOCUTOR, "читать свою часть", 2.1f, 290),
        )
        val result = CalibrationScore.score(reference, heard)
        assertEquals(1.0, result.roleAccuracy!!, 0.0001)
        assertEquals(4, result.scoredSegments)
        assertEquals(0, result.unclearSegments)
    }

    @Test
    fun calibrationScoreCountsUnclearLongSegments() {
        val reference = listOf(
            CalibrationTurn(HeardRole.SPECIALIST, "добрый день"),
            CalibrationTurn(HeardRole.INTERLOCUTOR, "я пришел"),
        )
        val heard = listOf(
            HeardSegment(HeardRole.UNCLEAR, "добрый день", 2.5f, 400),
            HeardSegment(HeardRole.UNCLEAR, "я пришел", 2.2f, 500),
        )
        val result = CalibrationScore.score(reference, heard)
        assertEquals(0.0, result.roleAccuracy!!, 0.0001)
        assertEquals(2, result.unclearSegments)
    }

    @Test
    fun thresholdSuggestionSeparatesTwoVoices() {
        val suggested = RoleClassifier.suggest(
            specialist = listOf(0.72f, 0.68f, 0.70f),
            interlocutor = listOf(0.18f, 0.22f, 0.15f),
        )
        assertTrue(suggested != null)
        assertTrue(suggested!!.specialistMin > suggested.interlocutorMax)
        assertEquals(HeardRole.SPECIALIST, RoleClassifier.classify(0.68f, 2.4f, overlap = false, suggested))
        assertEquals(HeardRole.INTERLOCUTOR, RoleClassifier.classify(0.22f, 2.4f, overlap = false, suggested))
    }

    @Test
    fun thresholdSuggestionRejectsOverlappingVoices() {
        val suggested = RoleClassifier.suggest(
            specialist = listOf(0.48f, 0.51f),
            interlocutor = listOf(0.46f, 0.50f),
        )
        assertNull(suggested)
    }

    @Test
    fun speakerTurnSplitCutsWhenTheSecondVoiceStarts() {
        val windows = listOf(
            SpeakerWindowScore(0, 1.0f),
            SpeakerWindowScore(8_000, 0.82f),
            SpeakerWindowScore(16_000, 0.74f),
            SpeakerWindowScore(24_000, 0.31f),
            SpeakerWindowScore(32_000, 0.28f),
            SpeakerWindowScore(40_000, 0.25f),
        )
        assertEquals(24_000, SpeakerTurnSplit.cutAfterAnchor(64_000, windows))
    }

    @Test
    fun speakerTurnSplitKeepsOneVoiceTogether() {
        val windows = listOf(
            SpeakerWindowScore(0, 1.0f),
            SpeakerWindowScore(8_000, 0.80f),
            SpeakerWindowScore(16_000, 0.77f),
            SpeakerWindowScore(24_000, 0.73f),
        )
        assertEquals(null, SpeakerTurnSplit.cutAfterAnchor(48_000, windows))
    }

    @Test
    fun emptyReferenceWithoutHypothesisHasZeroError() {
        assertEquals(0.0, WordErrorRate.rate("", ""), 0.0)
        assertNull(CalibrationScore.score(emptyList(), emptyList()).roleAccuracy)
    }

    private fun zipOf(vararg files: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, body) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
