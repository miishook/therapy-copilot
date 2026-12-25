package ru.therapycopilot.app.hearing

import android.content.Context
import android.net.Uri
import ru.therapycopilot.speech.ModelPack
import ru.therapycopilot.speech.SafeArchive
import java.io.File

class ModelStore(private val context: Context) {
    private val installed = File(context.filesDir, "speech-models")

    fun readyRoot(): File? {
        val root = ModelPack.findRoot(installed) ?: return null
        return if (ModelPack.verify(root, checkHashes = true) == null) root else null
    }

    fun prepareBundled(): String? {
        readyRoot()?.let { return null }
        val staging = File(context.cacheDir, "speech-bundled")
        staging.deleteRecursively()
        staging.mkdirs()
        return try {
            for (file in ModelPack.required) {
                context.assets.open("speech/${file.relativePath}").use { input ->
                    File(staging, file.relativePath).outputStream().use { output -> input.copyTo(output) }
                }
            }
            installFrom(staging, checkHashes = true)
        } catch (_: Exception) {
            "Встроенные модели не найдены. Импортируйте архив модели."
        } finally {
            staging.deleteRecursively()
        }
    }

    fun importArchive(uri: Uri): String? {
        val staging = File(context.cacheDir, "speech-import")
        staging.deleteRecursively()
        staging.mkdirs()
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                SafeArchive.extractZip(input, staging)
            } ?: return "Не удалось открыть выбранный файл."
            installFrom(staging, checkHashes = true)
        } catch (error: IllegalArgumentException) {
            error.message ?: "Архив отклонён."
        } catch (_: Exception) {
            "Архив не разобран. Нужен ZIP с файлами модели."
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun installFrom(staging: File, checkHashes: Boolean): String? {
        val error = ModelPack.verify(staging, checkHashes)
        if (error != null) return error
        val root = ModelPack.findRoot(staging) ?: return "В архиве нет файлов модели распознавания."
        installed.deleteRecursively()
        installed.mkdirs()
        for (file in ModelPack.required) {
            File(root, file.relativePath).copyTo(File(installed, file.relativePath), overwrite = true)
        }
        return ModelPack.verify(installed, checkHashes = true)
    }
}
