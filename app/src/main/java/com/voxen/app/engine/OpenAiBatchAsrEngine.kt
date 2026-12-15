package com.voxen.app.engine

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

/**
 * 通用 OpenAI 兼容 HTTP 语音识别引擎：
 * 兼容硅基流动 SenseVoiceSmall（免费直连）、Groq Whisper Large V3 Turbo、
 * OpenAI Whisper、阶跃星辰 Step-ASR、自建 faster-whisper / speaches 等所有标准接口。
 *
 * 内置：
 * 1. Whisper 静音幻觉过滤（no_speech_prob + 中英日韩常见静音幻觉短语表）。
 * 2. 术语词典 prompt 偏置 + 词典回声自动检测重传。
 * 3. 若某服务商拒绝 prompt / verbose_json（返回 400/422），自动回退精简参数重试一次。
 */
class OpenAiBatchAsrEngine : BatchAsrEngine {

    override suspend fun transcribeFile(
        wavFile: File,
        config: AsrConfig,
        vocabulary: List<String>,
    ): String = withContext(Dispatchers.IO) {
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            throw IOException("录音文件为空")
        }
        if (!config.isConfigured) {
            throw IOException("请先在设置中填写语音识别接口与 API Key")
        }

        val prompt = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
        val first = try {
            executeMultipart(wavFile, config, prompt = prompt, verbose = true)
        } catch (e: ApiHttpException) {
            // 部分国产兼容接口（如部分 SenseVoice/Step 网关）不接受 verbose_json 或 prompt，自动降级精简请求
            if (e.code in setOf(400, 422)) {
                executeMultipart(wavFile, config, prompt = "", verbose = false)
            } else {
                throw e
            }
        }

        if (prompt.isEmpty() || !BatchAsrFilter.isVocabularyEcho(first.text, prompt)) {
            return@withContext first.text
        }
        if (first.noSpeechProb >= ECHO_SILENCE_THRESHOLD) return@withContext ""

        val retry = executeMultipart(wavFile, config, prompt = "", verbose = true)
        if (BatchAsrFilter.isUnreliableRetry(retry.text, retry.noSpeechProb)) "" else retry.text
    }

    private suspend fun executeMultipart(
        wavFile: File,
        config: AsrConfig,
        prompt: String,
        verbose: Boolean,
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
            .addFormDataPart("response_format", if (verbose) "verbose_json" else "json")
            .addFormDataPart("temperature", "0")
        if (config.language.isNotBlank()) {
            multipart.addFormDataPart("language", config.language.trim())
        }
        if (prompt.isNotBlank()) {
            multipart.addFormDataPart("prompt", prompt)
        }
        multipart.addFormDataPart(
            "file",
            wavFile.name,
            wavFile.asRequestBody("audio/wav".toMediaType()),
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
