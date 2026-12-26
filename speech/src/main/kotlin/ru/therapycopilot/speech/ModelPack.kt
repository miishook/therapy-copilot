package ru.therapycopilot.speech

import java.io.File
import java.security.MessageDigest

data class ModelFile(
    val relativePath: String,
    val sha256: String,
)

object ModelPack {
    val required: List<ModelFile> = listOf(
        ModelFile("encoder.int8.onnx", "b51efc61e3c0037ad1cb804079975468de3d175324fe8323aef5be4f5c6a38a1"),
        ModelFile("decoder.onnx", "208e24cc150fb0ebca3fab169502796daa12e0255dcf7b4acf65015c436e9f76"),
        ModelFile("joiner.onnx", "4b02eced18e033fc5173e6c47b6ab166b5efea8d35c3f33a6755ff0d622fb5b0"),
        ModelFile("tokens.txt", "17cc514451bcceac9c280068c71502f8448f99e9fb1456b8d0761651fd0392f2"),
        ModelFile("silero_vad.onnx", "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"),
        ModelFile(
            "speaker.onnx",
            "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b",
        ),
    )

    fun findRoot(directory: File): File? {
        if (hasRequiredNames(directory)) return directory
        val children = directory.listFiles()?.filter { it.isDirectory }.orEmpty()
        return children.firstOrNull { hasRequiredNames(it) }
    }

    fun verify(directory: File, checkHashes: Boolean): String? {
        val root = findRoot(directory) ?: return "В архиве нет файлов модели распознавания."
        for (file in required) {
            val target = File(root, file.relativePath)
            if (!target.isFile) return "Нет файла ${file.relativePath}."
            if (checkHashes && sha256(target) != file.sha256) {
                return "Контрольная сумма ${file.relativePath} не совпала."
            }
        }
        return null
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hasRequiredNames(directory: File): Boolean =
        required.all { File(directory, it.relativePath).isFile }
}
