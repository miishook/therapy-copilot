package ru.therapycopilot.app.meeting

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class MeetingHistoryRecord(
    val specialistSharePercent: Int,
    val specialistQuestions: Int,
    val specialistReflections: Int,
    val hintsRequested: Int,
    val durationSeconds: Int,
    val batteryStart: Int,
    val batteryEnd: Int,
    val thermalStart: Int,
    val thermalEnd: Int,
)

class MeetingHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("meeting_numbers", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<MeetingHistoryRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<MeetingHistoryRecord>>(raw) }.getOrDefault(emptyList())
    }

    fun append(record: MeetingHistoryRecord) {
        save(load() + record)
    }

    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private fun save(records: List<MeetingHistoryRecord>) {
        prefs.edit().putString(KEY, json.encodeToString(records.takeLast(20))).apply()
    }

    companion object {
        private const val KEY = "records"
    }
}
