package com.voxen.app.engine

import com.voxen.app.audio.AudioCompressor
import com.voxen.app.core.model.AsrConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class BatchAsrResult(
    val text: String,
    val encodeMs: Long = 0L,
)

/**
 * 优化后的通用 OpenAI 兼容 HTTP 语音识别引擎：
 * 1. 修复硅基流动（SenseVoiceSmall）400 双重上传 Bug：识别到硅基流动或精简网关时，首次请求直接只传 file + model！
 * 2. 上传前自动将 WAV 硬件压缩为 32kbps M4A/AAC（体积直降 ~88%），大幅缩短手机弱网/VPN 下上传时间。
 * 3. Whisper 兼容服务商保留 verbose_json 静音幻觉过滤、术语词典偏置与词典回声重传防御。
 */
class OpenAiBatchAsrEngine(private val cacheDir: File? = null) : BatchAsrEngine {

    override suspend fun transcribeFile(
        wavFile: File,
        config: AsrConfig,
        vocabulary: List<String>,
    ): String = transcribeFileTimed(wavFile, config, vocabulary).text

    suspend fun transcribeFileTimed(
        wavFile: File,
        config: AsrConfig,
        vocabulary: List<String>,
    ): BatchAsrResult = withContext(Dispatchers.IO) {
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            throw IOException("录音文件为空")
        }
        if (!config.isConfigured) {
            throw IOException("请先在设置中填写语音识别接口与 API Key")
        }

        val encStarted = System.currentTimeMillis()
        val upload = if (config.compressBatchAudio && cacheDir != null) {
            AudioCompressor.compressWavToM4aOrFallback(wavFile, cacheDir)
        } else {
            AudioCompressor.EncodedUpload(wavFile, "audio/wav", false)
        }
        val encodeMs = if (upload.isTempCompressed) System.currentTimeMillis() - encStarted else 0L

        try {
            val minimalOnly = shouldUseMinimalMultipart(config)
            if (minimalOnly) {
                val res = executeMultipart(upload, config, prompt = "", minimalMode = true)
                return@withContext BatchAsrResult(res.text, encodeMs)
            }

            val prompt = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
            val first = try {
                executeMultipart(upload, config, prompt = prompt, minimalMode = false)
            } catch (e: ApiHttpException) {
                if (e.code in setOf(400, 422)) {
                    executeMultipart(upload, config, prompt = "", minimalMode = true)
                } else {
                    throw e
                }
            }

            if (prompt.isEmpty() || !BatchAsrFilter.isVocabularyEcho(first.text, prompt)) {
                return@withContext BatchAsrResult(first.text, encodeMs)
            }
            if (first.noSpeechProb >= ECHO_SILENCE_THRESHOLD) {
                return@withContext BatchAsrResult("", encodeMs)
            }

            val retry = executeMultipart(upload, config, prompt = "", minimalMode = false)
            val text = if (BatchAsrFilter.isUnreliableRetry(retry.text, retry.noSpeechProb)) "" else retry.text
            BatchAsrResult(text, encodeMs)
        } finally {
            if (upload.isTempCompressed) {
                runCatching { upload.file.delete() }
            }
        }
    }

    private suspend fun executeMultipart(
        upload: AudioCompressor.EncodedUpload,
        config: AsrConfig,
        prompt: String,
        minimalMode: Boolean,
    ): ParsedTranscript {
        val baseUrl = resolveBatchBaseUrl(config.baseUrl)
        val url = if (baseUrl.endsWith("/audio/transcriptions")) {
            baseUrl
        } else {
            "$baseUrl/audio/transcriptions"
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", config.model.trim())

        if (!minimalMode) {
            multipart.addFormDataPart("response_format", "verbose_json")
            multipart.addFormDataPart("temperature", "0")
            if (config.language.isNotBlank() && !config.language.equals("auto", ignoreCase = true)) {
                multipart.addFormDataPart("language", config.language.trim())
            }
            if (prompt.isNotBlank()) {
                multipart.addFormDataPart("prompt", prompt)
            }
        }

        multipart.addFormDataPart(
            "file",
            upload.file.name,
            upload.file.asRequestBody(upload.mimeType.toMediaType()),
        )

        val reqBuilder = Request.Builder()
            .url(url)
            .post(multipart.build())
        if (config.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
        }

        val resp = HttpClients.awaitText(HttpClients.batchAsr, reqBuilder.build())
        if (!resp.isSuccessful) {
            throw ApiHttpException(resp.code, resp.body)
        }
        return BatchAsrFilter.parseAndFilter(resp.body)
    }

    private fun resolveBatchBaseUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        return when {
            trimmed.startsWith("wss://", ignoreCase = true) ->
                "https://" + trimmed.substring(6).substringBefore("/realtime").trimEnd('/')
            trimmed.startsWith("ws://", ignoreCase = true) ->
                "http://" + trimmed.substring(5).substringBefore("/realtime").trimEnd('/')
            else -> trimmed
        }
    }

    companion object {
        private const val ECHO_SILENCE_THRESHOLD = 0.5

        /**
         * 硅基流动 SenseVoiceSmall / TeleSpeech 等国产接口仅接收精简字段 file + model，
         * 提前走精简模式可彻底避免首次请求 HTTP 400 导致的双重上传！
         */
        internal fun shouldUseMinimalMultipart(config: AsrConfig): Boolean {
            val url = config.baseUrl.lowercase()
            val model = config.model.lowercase()
            return url.contains("siliconflow") ||
                model.contains("sensevoice") ||
                model.contains("telespeech")
        }
    }
}

data class ParsedTranscript(
    val text: String,
    val noSpeechProb: Double,
)

object BatchAsrFilter {

    private const val UNIVERSAL_NO_SPEECH_THRESHOLD = 0.62
    private const val KNOWN_PHRASE_THRESHOLD = 0.12
    private const val RETRY_NO_SPEECH_THRESHOLD = 0.30

    private val WORD_TOKEN = Regex("""[\p{L}\p{M}\p{N}]+""")

    private val HALLUCINATION_PHRASES = setOf(
        "thank you",
        "thank you for watching",
        "thank you very much",
        "thanks for watching",
        "please subscribe",
        "subtitles by",
        "you",
        "bye",
        "谢谢观看",
        "谢谢大家",
        "感谢观看",
        "字幕由amara.org社区提供",
        "请不吝点赞 订阅 转发 打赏支持明镜与点点栏目",
        "ご視聴ありがとうございました",
        "감사합니다",
    )

    fun parseAndFilter(rawBody: String): ParsedTranscript {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return ParsedTranscript(rawBody.trim(), 0.0)
        val text = json.optString("text").trim()
        val firstSeg = json.optJSONArray("segments")?.optJSONObject(0)
        val noSpeechProb = firstSeg?.optDouble("no_speech_prob", 0.0) ?: 0.0
        if (text.isEmpty()) return ParsedTranscript("", noSpeechProb)
        if (isHallucination(text, noSpeechProb)) return ParsedTranscript("", noSpeechProb)
        return ParsedTranscript(text, noSpeechProb)
    }

    fun isHallucination(text: String, noSpeechProb: Double): Boolean {
        if (noSpeechProb >= UNIVERSAL_NO_SPEECH_THRESHOLD) return true
        val norm = normalizePhrase(text)
        return norm in HALLUCINATION_PHRASES && noSpeechProb >= KNOWN_PHRASE_THRESHOLD
    }

    fun isVocabularyEcho(text: String, vocabularyPrompt: String): Boolean {
        val textTokens = WORD_TOKEN.findAll(text.lowercase()).map { it.value }.toList()
        if (textTokens.isEmpty()) return false
        val promptTokens = WORD_TOKEN.findAll(vocabularyPrompt.lowercase()).map { it.value }.toSet()
        if (promptTokens.isEmpty()) return false
        return textTokens.all { it in promptTokens }
    }

    fun isUnreliableRetry(text: String, noSpeechProb: Double): Boolean =
        normalizePhrase(text) in HALLUCINATION_PHRASES || noSpeechProb >= RETRY_NO_SPEECH_THRESHOLD

    fun normalizePhrase(text: String): String =
        text.lowercase().trim { !it.isLetterOrDigit() }
}
