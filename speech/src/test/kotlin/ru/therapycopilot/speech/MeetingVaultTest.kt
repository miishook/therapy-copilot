package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MeetingVaultTest {
    private val crypto = object : VaultCrypto {
        override fun seal(plain: ByteArray) = plain
        override fun open(blob: ByteArray) = blob
    }

    @Test
    fun finishedMeetingSurvivesNextMeetingAndRestart() {
        val root = temp()
        val vault = MeetingVault(root, crypto)
        val first = vault.startNew(null)
        vault.writeJournal(first, SessionJournal.close(checkNotNull(vault.readJournal(first)), null))
        vault.saveTranscript(first, listOf(TranscriptLine("live", 0, "неясно", "метка альфа", id = "a1")))
        val second = vault.startNew(null)
        vault.saveTranscript(second, listOf(TranscriptLine("live", 0, "неясно", "метка бета", id = "b1")))
        val reopened = MeetingVault(root, crypto)
        reopened.setActive(first)
        assertEquals("метка альфа", TranscriptJournal.parse(reopened.readTranscript(first)).lines.single().text)
        assertEquals("метка бета", TranscriptJournal.parse(reopened.readTranscript(second)).lines.single().text)
        assertNotEquals(first, second)
        assertEquals(2, reopened.list().size)
    }

    @Test
    fun rawFragmentsSurviveRestart() {
        val root = temp()
        val vault = MeetingVault(root, crypto)
        val id = vault.startNew(null)
        vault.saveTranscript(
            id,
            listOf(
                TranscriptLine("live", 0, "неясно", "первая фраза", id = "gigaam-1", endSamples = 16_000),
                TranscriptLine("live", 16_000, "неясно", "вторая фраза", id = "gigaam-2", endSamples = 32_000),
            ),
        )
        val reopened = MeetingVault(root, crypto)
        val lines = TranscriptJournal.parse(reopened.readTranscript(id)).lines
        assertEquals(listOf("первая фраза", "вторая фраза"), lines.map { it.text })
        assertEquals(16_000L, lines[1].atSamples)
    }

    @Test
    fun twoWritersKeepBothMeetingsAndLateRoleEditStaysOnFirst() {
        val root = temp()
        val firstVault = MeetingVault(root, crypto)
        val first = firstVault.startNew(null)
        firstVault.saveTranscript(first, listOf(TranscriptLine("live", 0, "неясно", "альфа", id = "a1")))
        val second = firstVault.startNew(null)
        val secondVault = MeetingVault(root, crypto)
        val workers = listOf(
            Thread { firstVault.saveTranscript(first, listOf(TranscriptLine("live", 0, "неясно", "альфа", id = "a1"), TranscriptLine("live", 16_000, "неясно", "ещё альфа", id = "a2"))) },
            Thread { secondVault.saveTranscript(second, listOf(TranscriptLine("live", 0, "неясно", "бета", id = "b1"))) },
        )
        workers.forEach { it.start() }
        workers.forEach { it.join() }
        val edited = TranscriptJournal.parse(firstVault.readTranscript(first)).lines.map {
            if (it.id == "a1") it.copy(role = "специалист", manual = true, roleSource = "вручную") else it
        }
        firstVault.saveTranscript(first, edited)
        val firstLines = TranscriptJournal.parse(firstVault.readTranscript(first)).lines
        val secondLines = TranscriptJournal.parse(secondVault.readTranscript(second)).lines
        assertEquals(listOf("альфа", "ещё альфа"), firstLines.map { it.text })
        assertEquals("специалист", firstLines.first { it.id == "a1" }.role)
        assertEquals(listOf("бета"), secondLines.map { it.text })
    }

    @Test
    fun failedReplaceLeavesPreviousTranscript() {
        val root = temp()
        val vault = MeetingVault(root, crypto)
        val id = vault.startNew(null)
        vault.saveTranscript(id, listOf(TranscriptLine("live", 0, "неясно", "сохранено", id = "a1")))
        val target = File(vault.folder(id), "transcript.bin")
        val before = target.readBytes()
        val broken = File(vault.folder(id), "transcript.bin.tmp")
        broken.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(target.readBytes().contentEquals(before))
        assertEquals("сохранено", TranscriptJournal.parse(vault.readTranscript(id)).lines.single().text)
    }

    @Test
    fun unsafeLegacyCopyDoesNotRemoveOriginal() {
        val root = temp()
        val legacy = File(root, "session").also { it.mkdirs() }
        File(legacy, "journal.bin").writeBytes("open=1\n".toByteArray())
        val vault = MeetingVault(root, crypto)
        assertEquals("migrated", vault.migrateLegacy(legacy))
        assertTrue(File(legacy, "journal.bin").isFile)
        assertEquals("open=1\n", vault.readJournal("migrated"))
    }

    private fun temp(): File = File.createTempFile("meetings", "").also {
        it.delete()
        it.mkdirs()
    }
}
