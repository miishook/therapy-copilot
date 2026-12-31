package ru.therapycopilot.app.hearing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import ru.therapycopilot.speech.MeetingInfo
import ru.therapycopilot.speech.MeetingVault
import ru.therapycopilot.speech.SessionJournal
import ru.therapycopilot.speech.SessionSnapshot
import ru.therapycopilot.speech.TranscriptJournal
import ru.therapycopilot.speech.TranscriptLine
import ru.therapycopilot.speech.VaultCrypto
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted meeting folders in no-backup storage. A new meeting does not delete the previous one. */
class SessionFiles(context: Context, private val pinnedId: String? = null) {
    private val vault = MeetingVault(context.noBackupFilesDir, AndroidVaultCrypto)

    init {
        vault.migrateLegacy(File(context.noBackupFilesDir, "session"))
    }

    fun id(): String = pinnedId ?: vault.activeId().orEmpty()

    private val meetingId: String get() = id()

    fun snapshot(): SessionSnapshot? {
        val journal = vault.readJournal(meetingId) ?: return null
        return runCatching { SessionJournal.parse(journal) }.getOrNull()
    }

    fun bytes(): Long = vault.folder(meetingId).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun start(battery: Int?): String = vault.startNew(battery)

    fun open(id: String) = vault.setActive(id)

    fun list(): List<MeetingInfo> = vault.list()

    fun appendChunk(pcm: ByteArray) {
        val current = journalText()
        val name = "chunk-%04d.bin".format(SessionJournal.parse(current).chunks.size + 1)
        vault.writeChunk(meetingId, name, pcm)
        vault.writeJournal(meetingId, SessionJournal.addChunk(current, name, pcm.size / 2))
    }

    fun addGap(reason: String) {
        val current = vault.readJournal(meetingId) ?: return
        vault.writeJournal(meetingId, SessionJournal.addGap(current, reason, SessionJournal.parse(current).samples))
    }

    fun finish(battery: Int?) {
        val current = vault.readJournal(meetingId) ?: return
        vault.writeJournal(meetingId, SessionJournal.close(current, battery))
    }

    fun reopen() {
        val current = vault.readJournal(meetingId) ?: return
        vault.writeJournal(meetingId, current.replace("open=0", "open=1"))
    }

    fun journalPlain(): String = vault.readJournal(meetingId).orEmpty()

    fun readChunk(name: String): ByteArray = vault.readChunk(meetingId, name)

    fun transcriptText(): String = vault.readTranscript(meetingId)

    fun writeTranscript(text: String) {
        vault.saveTranscript(meetingId, TranscriptJournal.parse(text).lines)
    }

    fun saveTranscript(lines: List<TranscriptLine>) = vault.saveTranscript(meetingId, lines)

    fun delete() {
        if (meetingId.isNotBlank()) vault.delete(meetingId)
    }

    fun delete(id: String) = vault.delete(id)

    fun rename(id: String, title: String) = vault.rename(id, title)

    private fun journalText(): String = vault.readJournal(meetingId) ?: SessionJournal.empty(null)
}

private object AndroidVaultCrypto : VaultCrypto {
    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(blob: ByteArray): ByteArray {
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

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "therapy_session"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
}
