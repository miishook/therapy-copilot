package ru.therapycopilot.speech

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

object SafeArchive {
    fun extractZip(input: InputStream, destination: File) {
        destination.mkdirs()
        val root = destination.canonicalFile
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = File(destination, entry.name).canonicalFile
                if (!target.path.startsWith(root.path + File.separator) && target != root) {
                    throw IllegalArgumentException("Архив содержит путь вне каталога модели")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { output -> zip.copyTo(output) }
                }
                zip.closeEntry()
            }
        }
    }
}
