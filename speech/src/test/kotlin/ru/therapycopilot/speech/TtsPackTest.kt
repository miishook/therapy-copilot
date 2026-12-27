package ru.therapycopilot.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TtsPackTest {
    @Test
    fun denisVoicePinsCc0Hashes() {
        assertEquals(5, TtsPack.required.size)
        assertTrue(TtsPack.required.all { it.sha256.length == 64 })
        assertEquals("ru_RU-denis-medium.onnx", TtsPack.MODEL)
    }

    @Test
    fun missingVoiceFilesAreRejected() {
        val empty = File.createTempFile("tts", "dir").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val error = TtsPack.verify(empty, checkHashes = false)
        assertTrue(error!!.contains("голоса") || error.contains("Нет файла"))
        empty.deleteRecursively()
    }

    @Test
    fun licenseLineMustBeCc0() {
        val root = File.createTempFile("tts-card", "dir").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        File(root, TtsPack.ESPEAK_DIR).mkdirs()
        for (file in TtsPack.required) {
            val target = File(root, file.relativePath)
            target.parentFile?.mkdirs()
            target.writeText(if (file.relativePath == TtsPack.MODEL_CARD) "License: Unknown\n" else "x")
        }
        assertEquals("Лицензия голоса не подтверждена.", TtsPack.verify(root, checkHashes = false))
        File(root, TtsPack.MODEL_CARD).writeText("License: CC0\n")
        assertNull(TtsPack.verify(root, checkHashes = false))
        root.deleteRecursively()
    }
}
