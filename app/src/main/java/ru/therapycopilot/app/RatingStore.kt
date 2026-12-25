package ru.therapycopilot.app

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class RatingRecord(
    val dialogId: String,
    val approach: String,
    val engineId: String,
    val modelId: String,
    val instructionVersion: String,
    val rating: Int,
    val latencyMs: Long,
    val outcome: String,
    val primary: Boolean,
    val general: Boolean,
)

class RatingStore(context: Context) {
    private val prefs = context.getSharedPreferences("stand_ratings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<RatingRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<RatingRecord>>(raw) }.getOrDefault(emptyList())
    }

    fun save(records: List<RatingRecord>) {
        prefs.edit().putString(KEY, json.encodeToString(records)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val KEY = "records"
    }
}
