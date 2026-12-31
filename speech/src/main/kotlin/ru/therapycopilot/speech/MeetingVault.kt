package ru.therapycopilot.speech

import java.io.File

interface VaultCrypto {
    fun seal(plain: ByteArray): ByteArray
    fun open(blob: ByteArray): ByteArray
}

data class MeetingInfo(
    val id: String,
    val open: Boolean,
    val samples: Long,
    val lines: Int,
    val title: String = "",
    val createdAt: Long = 0L,
)

/**
 * One folder per meeting. Starting a new meeting never deletes an older folder.
 * Journal and transcript are replaced only after the new encrypted file is fully written.
 */
class MeetingVault(
    private val root: File,
    private val crypto: VaultCrypto,
) {
    private val meetings = File(root, "meetings").also { it.mkdirs() }
    private val activeFile = File(root, "active-meeting")

    fun activeId(): String? = activeFile.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    fun folder(id: String): File = File(meetings, id)

    fun startNew(battery: Int?): String {
        val number = (meetings.listFiles()?.count { it.isDirectory } ?: 0) + 1
        val id = "m-" + System.currentTimeMillis().toString(16) + "-" + (number - 1)
        val dir = folder(id).also { it.mkdirs() }
        writeAtomic(File(dir, "journal.bin"), crypto.seal(SessionJournal.empty(battery).toByteArray()))
        rename(id, "Встреча $number")
        setActive(id)
        return id
    }

    fun rename(id: String, title: String) {
        val clean = title.replace('\n', ' ').replace('\r', ' ').trim().take(80)
        require(folder(id).isDirectory && clean.isNotEmpty()) { "meeting" }
        writeAtomic(File(folder(id), "title.bin"), crypto.seal(clean.toByteArray()))
    }

    fun title(id: String): String {
        val file = File(folder(id), "title.bin")
        if (!file.isFile) return ""
        return runCatching { crypto.open(file.readBytes()).toString(Charsets.UTF_8) }.getOrDefault("")
    }

    fun setActive(id: String) {
        require(folder(id).isDirectory) { "meeting" }
        writeAtomic(activeFile, id.toByteArray())
    }

    fun list(): List<MeetingInfo> = meetings.listFiles()?.filter { it.isDirectory }?.mapNotNull { dir ->
        val journal = File(dir, "journal.bin")
        if (!journal.isFile) return@mapNotNull null
        val snap = runCatching { SessionJournal.parse(crypto.open(journal.readBytes()).toString(Charsets.UTF_8)) }.getOrNull() ?: return@mapNotNull null
        val lines = runCatching {
            val file = File(dir, "transcript.bin")
            if (!file.isFile) 0 else TranscriptJournal.parse(crypto.open(file.readBytes()).toString(Charsets.UTF_8)).lines.count { it.text.isNotBlank() }
        }.getOrDefault(0)
        val created = dir.name.substringAfter("m-").substringBefore("-").toLongOrNull(16) ?: dir.lastModified()
        MeetingInfo(dir.name, snap.open, snap.samples, lines, title(dir.name), created)
    }?.sortedByDescending { it.createdAt }.orEmpty()

    fun readJournal(id: String): String? {
        val file = File(folder(id), "journal.bin")
        if (!file.isFile) return null
        return runCatching { crypto.open(file.readBytes()).toString(Charsets.UTF_8) }.getOrNull()
    }

    fun writeJournal(id: String, text: String) {
        writeAtomic(File(folder(id), "journal.bin"), crypto.seal(text.toByteArray()))
    }

    fun readTranscript(id: String): String {
        val file = File(folder(id), "transcript.bin")
        if (!file.isFile) return TranscriptJournal.empty()
        return crypto.open(file.readBytes()).toString(Charsets.UTF_8)
    }

    fun saveTranscript(id: String, lines: List<TranscriptLine>): List<TranscriptLine> = synchronized(lockFor(id)) {
        val stored = TranscriptJournal.parse(readTranscript(id)).lines
        val merged = TranscriptJournal.mergeKeeping(stored, lines)
        writeAtomic(File(folder(id), "transcript.bin"), crypto.seal(TranscriptJournal.writeAll(merged).toByteArray()))
        merged
    }

    fun writeChunk(id: String, name: String, pcm: ByteArray) {
        writeAtomic(File(folder(id), name), crypto.seal(pcm))
    }

    fun readChunk(id: String, name: String): ByteArray = crypto.open(File(folder(id), name).readBytes())

    fun delete(id: String) {
        folder(id).listFiles()?.forEach { it.delete() }
        folder(id).delete()
        if (activeId() == id) activeFile.delete()
    }

    /** Copies a legacy single folder only after the copy can be read back. The old folder stays. */
    fun migrateLegacy(legacy: File): String? {
        val journal = File(legacy, "journal.bin")
        if (!journal.isFile) return activeId()
        if (activeId() != null && folder(activeId()!!).isDirectory) return activeId()
        val plain = runCatching { crypto.open(journal.readBytes()).toString(Charsets.UTF_8) }.getOrNull() ?: return null
        val id = "migrated"
        val dir = folder(id).also { it.mkdirs() }
        legacy.listFiles()?.forEach { source ->
            if (source.isFile) source.copyTo(File(dir, source.name), overwrite = false)
        }
        val copied = File(dir, "journal.bin")
        val check = runCatching { crypto.open(copied.readBytes()).toString(Charsets.UTF_8) }.getOrNull()
        if (check != plain) {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
            return null
        }
        setActive(id)
        return id
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        val backup = File(target.parentFile, target.name + ".bak")
        temp.writeBytes(bytes)
        if (target.exists()) {
            if (backup.exists()) backup.delete()
            if (!target.renameTo(backup)) error("replace")
        }
        if (!temp.renameTo(target)) {
            if (backup.exists()) backup.renameTo(target)
            error("replace")
        }
        if (backup.exists()) backup.delete()
    }

    companion object {
        private val locks = HashMap<String, Any>()
        fun lockFor(id: String): Any = synchronized(locks) { locks.getOrPut(id) { Any() } }
    }
}
