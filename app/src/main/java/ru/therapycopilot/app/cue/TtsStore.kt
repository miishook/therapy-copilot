package ru.therapycopilot.app.cue

import android.content.Context
import ru.therapycopilot.speech.TtsPack
import java.io.File

class TtsStore(private val context: Context) {
    private val installed = File(context.filesDir, "tts-models")

    fun readyRoot(): File? {
        val root = TtsPack.findRoot(installed) ?: return null
        return if (TtsPack.verify(root, checkHashes = true) == null) root else null
    }

    fun prepareBundled(): String? {
        readyRoot()?.let { return null }
        val staging = File(context.cacheDir, "tts-bundled")
        staging.deleteRecursively()
        staging.mkdirs()
        return try {
            copyAssetDir(TtsPack.ASSET_DIR, staging)
            installFrom(staging)
        } catch (_: Exception) {
            "Встроенный голос не найден."
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun installFrom(staging: File): String? {
        val error = TtsPack.verify(staging, checkHashes = true)
        if (error != null) return error
        val root = TtsPack.findRoot(staging) ?: return "В архиве нет файлов голоса."
        installed.deleteRecursively()
        installed.mkdirs()
        root.copyRecursively(installed, overwrite = true)
        return TtsPack.verify(installed, checkHashes = true)
    }

    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = context.assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        dest.mkdirs()
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(dest, child))
        }
    }
}
