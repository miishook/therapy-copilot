package ru.therapycopilot.app.hearing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import ru.therapycopilot.speech.SessionJournal
import ru.therapycopilot.speech.SessionSnapshot
import ru.therapycopilot.speech.TranscriptJournal
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted session portions in no-backup storage. Plain audio is not written. */
class SessionFiles(context: Context) {
    private val root = File(context.noBackupFilesDir, "session").also { it.mkdirs() }
    private val journalFile = File(root, "journal.bin")
    private val transcriptLock = Any()

    fun snapshot(): SessionSnapshot? {
        if (!journalFile.exists()) return null
        return runCatching { SessionJournal.parse(journalText()) }.getOrNull()
    }

    fun bytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun start(battery: Int?) {
        delete()
        root.mkdirs()
        writeJournal(SessionJournal.empty(battery))
    }

    fun appendChunk(pcm: ByteArray) {
        val current = journalText()
        val name = "chunk-%04d.bin".format(SessionJournal.parse(current).chunks.size + 1)
        File(root, name).writeBytes(encrypt(pcm))
        writeJournal(SessionJournal.addChunk(current, name, pcm.size / 2))
    }

    fun addGap(reason: String) {
        if (!journalFile.exists()) return
        val current = journalText()
        writeJournal(SessionJournal.addGap(current, reason, SessionJournal.parse(current).samples))
    }

    fun finish(battery: Int?) {
        if (!journalFile.exists()) return
        writeJournal(SessionJournal.close(journalText(), battery))
    }

    fun reopen() {
        if (!journalFile.exists()) return
        writeJournal(journalText().replace("open=0", "open=1"))
    }

    fun journalPlain(): String = if (journalFile.exists()) journalText() else ""

    fun readChunk(name: String): ByteArray = decrypt(File(root, name).readBytes())

    fun transcriptText(): String = synchronized(transcriptLock) {
        val file = File(root, "transcript.bin")
        if (!file.exists()) return TranscriptJournal.empty()
        return decrypt(file.readBytes()).toString(Charsets.UTF_8)
    }

    fun writeTranscript(text: String) = synchronized(transcriptLock) {
        File(root, "transcript.bin").writeBytes(encrypt(text.toByteArray(Charsets.UTF_8)))
    }

    /** Writes the union of the stored transcript and the new lines. A shorter copy cannot erase history. */
    fun saveTranscript(lines: List<ru.therapycopilot.speech.TranscriptLine>) = synchronized(transcriptLock) {
        val stored = TranscriptJournal.parse(transcriptTextUnlocked()).lines
        val merged = TranscriptJournal.mergeKeeping(stored, lines)
        File(root, "transcript.bin").writeBytes(encrypt(TranscriptJournal.writeAll(merged).toByteArray(Charsets.UTF_8)))
        merged
    }

    private fun transcriptTextUnlocked(): String {
        val file = File(root, "transcript.bin")
        if (!file.exists()) return TranscriptJournal.empty()
        return decrypt(file.readBytes()).toString(Charsets.UTF_8)
    }

    fun delete() {
        root.listFiles()?.forEach { it.delete() }
    }

    private fun journalText(): String = decrypt(journalFile.readBytes()).toString(Charsets.UTF_8)

    private fun writeJournal(text: String) {
        journalFile.writeBytes(encrypt(text.toByteArray(Charsets.UTF_8)))
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        return cipher.doFinal(blob.copyOfRange(12, blob.size))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "therapy_session"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
