package ru.therapycopilot.app.hearing

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Debug
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.therapycopilot.speech.SpeechChunker
import ru.therapycopilot.speech.WavPcmReader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class GigaamState(
    val status: String = "Модель не скачана.",
    val progress: Int = 0,
    val ready: Boolean = false,
    val text: String = "",
    val diagnostics: String = "",
    val busy: Boolean = false,
)

class GigaamViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(GigaamState())
    val state: StateFlow<GigaamState> = _state
    @Volatile private var cancel = false

    init {
        refresh()
    }

    fun refresh() {
        val ready = GigaamFiles(getApplication()).ready()
        _state.value = _state.value.copy(
            ready = ready,
            status = if (ready) "Модель готова." else "Модель не скачана.",
            progress = if (ready) 100 else 0,
        )
    }

    fun download() {
        if (_state.value.busy) return
        _state.value = _state.value.copy(busy = true, status = "Скачиваю модель…", progress = 0)
        Thread {
            try {
                GigaamFiles(getApplication()).download { progress ->
                    _state.value = _state.value.copy(progress = progress)
                }
                refresh()
            } catch (_: Exception) {
                _state.value = _state.value.copy(status = "Не удалось скачать или проверить модель.", ready = false)
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }.start()
    }

    fun deleteModel() {
        GigaamFiles(getApplication()).delete()
        refresh()
    }

    fun cancel() {
        cancel = true
    }

    fun recognize(uri: Uri) {
        if (_state.value.busy || !_state.value.ready) return
        cancel = false
        _state.value = _state.value.copy(busy = true, text = "", status = "Распознаю файл…", progress = 0)
        Thread {
            val report = StringBuilder()
            try {
                val memoryBefore = memoryMb()
                val files = GigaamFiles(getApplication())
                val loadStarted = System.nanoTime()
                val recognizer = files.recognizer()
                val loadMs = (System.nanoTime() - loadStarted) / 1_000_000
                val memoryLoaded = memoryMb()
                val started = System.nanoTime()
                var decodeMs = 0L
                var chunks = 0
                var words = 0
                var audioSamples = 0L
                var expectedSamples = 1L
                val text = StringBuilder()
                getApplication<Application>().contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input)
                    val reader = WavPcmReader(input)
                    expectedSamples = (reader.durationSeconds() * 16_000).toLong().coerceAtLeast(1)
                    val chunker = SpeechChunker()
                    fun emit(chunk: ru.therapycopilot.speech.SpeechChunk) {
                        if (cancel) return
                        val decodeStarted = System.nanoTime()
                        val stream = recognizer.createStream()
                        stream.acceptWaveform(chunk.samples, 16_000)
                        recognizer.decode(stream)
                        val spoken = recognizer.getResult(stream).text.trim()
                        stream.release()
                        decodeMs += (System.nanoTime() - decodeStarted) / 1_000_000
                        chunks += 1
                        words += spoken.split(Regex("\\s+")).count { it.isNotBlank() }
                        val start = chunk.startSample / 16_000.0
                        val end = (chunk.startSample + chunk.samples.size) / 16_000.0
                        if (spoken.isNotEmpty()) {
                            if (text.isNotEmpty()) text.append('\n')
                            text.append("%.1f–%.1f с: %s".format(start, end, spoken))
                        }
                        val percent = ((audioSamples * 100) / expectedSamples).toInt().coerceIn(0, 100)
                        _state.value = _state.value.copy(text = text.toString(), progress = percent)
                    }
                    while (!cancel) {
                        val part = reader.read16k(16_000) ?: break
                        audioSamples += part.size
                        val percent = ((audioSamples * 100) / expectedSamples).toInt().coerceIn(0, 99)
                        _state.value = _state.value.copy(progress = percent)
                        chunker.accept(part).forEach(::emit)
                    }
                    if (!cancel) chunker.finish()?.let(::emit)
                    val totalMs = (System.nanoTime() - started) / 1_000_000
                    val audioSec = audioSamples / 16_000.0
                    val rtf = if (audioSec <= 0.0) "нет данных" else "%.3f".format((decodeMs / 1000.0) / audioSec)
                    recognizer.release()
                    report.append("модель=GigaAM v3 E2E CTC INT8; sherpa=2.0.4; потоки=2; ")
                    report.append("длительность=%.2f с; загрузка=%d мс; распознавание=%d мс; всего=%d мс; ".format(reader.durationSeconds(), loadMs, decodeMs, totalMs))
                    report.append("RTF=$rtf; фрагменты=$chunks; слова=$words; ")
                    report.append("память до=${memoryBefore} МБ; при работе=${memoryLoaded} МБ; после=${memoryMb()} МБ; ")
                    report.append("тепло=${thermal()}; отмена=${if (cancel) "да" else "нет"}")
                }
                _state.value = _state.value.copy(
                    text = text.toString(),
                    diagnostics = report.toString(),
                    status = if (cancel) "Обработка отменена." else "Распознавание завершено.",
                    progress = if (cancel) _state.value.progress else 100,
                    busy = false,
                )
            } catch (_: Exception) {
                _state.value = _state.value.copy(status = "Не удалось распознать файл.", diagnostics = "ошибка чтения или распознавания", busy = false)
            }
        }.start()
    }

    private fun memoryMb(): Long = (Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)

    private fun thermal(): String {
        val power = getApplication<Application>().getSystemService(PowerManager::class.java)
        return if (android.os.Build.VERSION.SDK_INT >= 29) power.currentThermalStatus.toString() else "нет данных"
    }
}

class GigaamFiles(context: Context) {
    private val root = File(context.filesDir, "gigaam-v3").also { it.mkdirs() }
    private val model = File(root, MODEL)
    private val tokens = File(root, TOKENS)

    fun ready(): Boolean = model.isFile && tokens.isFile && sha256(model) == MODEL_SHA && sha256(tokens) == TOKENS_SHA

    fun download(progress: (Int) -> Unit) {
        fetch(MODEL_URL, model, MODEL_SHA, 0, 95, progress)
        fetch(TOKENS_URL, tokens, TOKENS_SHA, 95, 100, progress)
        require(ready())
    }

    fun delete() {
        root.listFiles()?.forEach { it.delete() }
    }

    fun recognizer(): OfflineRecognizer = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 64, dither = 0f),
            modelConfig = OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model.absolutePath),
                tokens = tokens.absolutePath,
                numThreads = 2,
                provider = "cpu",
            ),
        ),
    )

    private fun fetch(url: String, target: File, sha: String, from: Int, to: Int, progress: (Int) -> Unit) {
        if (target.isFile && sha256(target) == sha) {
            progress(to)
            return
        }
        val temp = File(root, target.name + ".part")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.inputStream.use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                val total = connection.contentLengthLong.coerceAtLeast(1L)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    done += count
                    progress(from + ((to - from) * done / total).toInt())
                }
            }
        }
        require(sha256(temp) == sha)
        if (target.exists()) target.delete()
        require(temp.renameTo(target))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MODEL = "gigaam_v3_e2e_ctc_int8.onnx"
        const val TOKENS = "gigaam_v3_e2e_ctc_tokens.txt"
        const val MODEL_SHA = "0aacb41f70f0f5aaac4b45dd430337b9e16b180f22c72af04db8516e7609c3c0"
        const val TOKENS_SHA = "f8eb9b115e2748db9c40a5897cae11dd0678cc0b40fd7e25f8c43b3bf28715e4"
        const val MODEL_URL = "https://huggingface.co/Smirnov75/GigaAM-v3-sherpa-onnx/resolve/main/gigaam_v3_e2e_ctc_int8.onnx"
        const val TOKENS_URL = "https://huggingface.co/Smirnov75/GigaAM-v3-sherpa-onnx/resolve/main/gigaam_v3_e2e_ctc_tokens.txt"
    }
}
