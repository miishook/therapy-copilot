package ru.therapycopilot.speech

/** One replaceable way to turn a piece of sound into text. */
fun interface RecognitionProvider {
    fun transcribe(samples: FloatArray): String
}

data class RecognitionChoice(val id: String, val titleRu: String)

/** The working recognizer. Another provider can replace it without changing the screens. */
object RecognitionCatalog {
    const val PHONE = "phone"
    val phone = RecognitionChoice(PHONE, "Телефон")
    val working: RecognitionChoice = phone
}
