package ru.therapycopilot.speech

import java.io.File

object TtsPack {
    const val ASSET_DIR = "speech/tts"
    const val MODEL = "ru_RU-denis-medium.onnx"
    const val TOKENS = "tokens.txt"
    const val ESPEAK_DIR = "espeak-ng-data"
    const val RU_DICT = "espeak-ng-data/ru_dict"
    const val PHONTAB = "espeak-ng-data/phontab"
    const val MODEL_CARD = "MODEL_CARD"

    val required: List<ModelFile> = listOf(
        ModelFile(MODEL, "17c2e7eb5c3876e62e0028549c3a91a344c658db2eb7a2f137bf0337b9342276"),
        ModelFile(TOKENS, "2619c1a9de1bcf928162f40c583caf39368cfd6b2340c7bcad51dc634411ec36"),
        ModelFile(RU_DICT, "f0f6181bbbf9e53cd1e8f9d26bde8fc62119c4f78181948f961cb29866e5e585"),
        ModelFile(PHONTAB, "886f3fa402cb0ba73d483aa8ad000af47a6b7cc06293c75a97913fba68a530f6"),
        ModelFile(MODEL_CARD, "f037c8ec8b6574de644bf9e5916c749e83d4ff297facd97895b56d733f6ba3fe"),
    )

    fun findRoot(directory: File): File? {
        if (hasRequiredNames(directory)) return directory
        val children = directory.listFiles()?.filter { it.isDirectory }.orEmpty()
        return children.firstOrNull { hasRequiredNames(it) }
            ?: children.firstNotNullOfOrNull { findRoot(it) }
    }

    fun verify(directory: File, checkHashes: Boolean): String? {
        val root = findRoot(directory) ?: return "В архиве нет файлов голоса."
        for (file in required) {
            val target = File(root, file.relativePath)
            if (!target.isFile) return "Нет файла ${file.relativePath}."
            if (checkHashes && ModelPack.sha256(target) != file.sha256) {
                return "Контрольная сумма ${file.relativePath} не совпала."
            }
        }
        val card = File(root, MODEL_CARD).readText()
        if (!card.contains("License: CC0")) return "Лицензия голоса не подтверждена."
        return null
    }

    private fun hasRequiredNames(directory: File): Boolean =
        required.all { File(directory, it.relativePath).isFile } && File(directory, ESPEAK_DIR).isDirectory
}
