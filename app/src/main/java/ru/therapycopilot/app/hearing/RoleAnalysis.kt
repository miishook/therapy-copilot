package ru.therapycopilot.app.hearing

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.therapycopilot.app.KeystoreSecretStore
import ru.therapycopilot.app.LabGigaChat
import ru.therapycopilot.gigachat.ChatMessageDto
import ru.therapycopilot.gigachat.GigaChatClient
import ru.therapycopilot.gigachat.GigaChatEndpoints
import ru.therapycopilot.gigachat.GigaChatHttp
import ru.therapycopilot.gigachat.GigaChatModels
import ru.therapycopilot.gigachat.GigaChatTokenProvider
import ru.therapycopilot.gigachat.ROLE_INSTRUCTION
import ru.therapycopilot.gigachat.RoleMarkup
import ru.therapycopilot.gigachat.SystemEpochClock
import ru.therapycopilot.speech.TranscriptJournal

/** Labels roles from transcript text. Speech recognition does not wait for this. */
object RoleAnalysis {
    @Volatile private var running = false

    fun request(context: Context, finishing: Boolean) {
        val settings = RecognitionSettings(context)
        if (!settings.roleAnalysis()) return
        if (!settings.roleConsent()) {
            TranscriptRuntime.update { it.copy(status = "Нужно согласие на определение ролей через GigaChat.") }
            return
        }
        if (running) return
        running = true
        Thread {
            try {
                label(context.applicationContext, finishing)
            } finally {
                running = false
            }
        }.start()
    }

    private fun label(context: Context, finishing: Boolean) {
        val files = SessionFiles(context, SessionFiles(context).id())
        val snapshot = TranscriptJournal.parse(files.transcriptText()).lines.filter { it.text.isNotBlank() }
        if (snapshot.isEmpty()) return
        TranscriptRuntime.update { it.copy(status = "Определяю участников разговора…") }
        val key = KeystoreSecretStore(context).readKey()
        if (key.isNullOrBlank()) {
            TranscriptRuntime.update { it.copy(status = "Нет ключа GigaChat. Роли не определены.") }
            return
        }
        val versions = snapshot.associate { it.id to it.textVersion }
        val http = GigaChatHttp(GigaChatEndpoints(), 20_000, lane = LabGigaChat.lane)
        val client = GigaChatClient(http, GigaChatTokenProvider(http, SystemEpochClock()) { key })
        var lines = snapshot
        try {
            for (batch in RoleMarkup.batches(snapshot)) {
                val body = requestBody(batch)
                val response = runBlocking { client.complete(body) { true } }
                if (response.code !in 200..299) {
                    TranscriptRuntime.update { it.copy(status = "GigaChat не разметил роли. Стенограмма не изменена.") }
                    return
                }
                val content = contentOf(response.body) ?: run {
                    TranscriptRuntime.update { it.copy(status = "Ответ GigaChat не разобран. Стенограмма не изменена.") }
                    return
                }
                val answer = RoleMarkup.parse(content) ?: run {
                    TranscriptRuntime.update { it.copy(status = "Ответ GigaChat не разобран. Стенограмма не изменена.") }
                    return
                }
                val current = TranscriptJournal.parse(files.transcriptText()).lines
                lines = RoleMarkup.apply(current, answer, versions)
                lines = files.saveTranscript(lines)
            }
            val unknown = lines.count { it.text.isNotBlank() && it.role == "неясно" }
            val status = if (unknown == 0) "Роли участников определены" else "Роли участников определены. Не определено: $unknown."
            TranscriptRuntime.update {
                it.copy(status = if (finishing) status else status, lines = lines.filter { line -> line.text.isNotBlank() })
            }
        } catch (_: Exception) {
            TranscriptRuntime.update { it.copy(status = "Не удалось определить роли. Стенограмма не изменена.") }
        }
    }

    private fun requestBody(lines: List<ru.therapycopilot.speech.TranscriptLine>): String {
        val json = Json { encodeDefaults = true }
        val payload = lines.joinToString(prefix = "[", postfix = "]") { line ->
            """{"id":"${line.id}","start":${line.atSamples},"end":${line.endSamples},"text":${json.encodeToString(line.text)},"voice":"${line.voiceRole}","speaker":"${line.speakerId}","manual":${line.manual},"role":"${line.role}"}"""
        }
        val messages = listOf(
            ChatMessageDto("system", ROLE_INSTRUCTION.trim()),
            ChatMessageDto("user", payload),
        )
        return """{"model":"${GigaChatModels.DEFAULT}","messages":${json.encodeToString(messages)},"temperature":0.1}"""
    }

    private fun contentOf(body: String): String? {
        val marker = "\"content\""
        val at = body.indexOf(marker)
        if (at < 0) return null
        val start = body.indexOf('"', at + marker.length)
        if (start < 0) return null
        val text = StringBuilder()
        var index = start + 1
        while (index < body.length) {
            val char = body[index]
            if (char == '\\' && index + 1 < body.length) {
                text.append(body[index + 1])
                index += 2
                continue
            }
            if (char == '"') return text.toString()
            text.append(char)
            index += 1
        }
        return null
    }
}
