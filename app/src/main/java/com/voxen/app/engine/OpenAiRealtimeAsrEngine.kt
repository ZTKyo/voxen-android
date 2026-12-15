package com.voxen.app.engine

import com.voxen.app.audio.WavCodec
import com.voxen.app.core.model.AsrConfig
import com.voxen.app.core.model.AsrProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 真流式 WebSocket 语音识别客户端：
 * - 协议 1（DASHSCOPE_REALTIME_WS）：原生适配阿里百炼 `qwen3-asr-flash-realtime`（16kHz PCM16，直连低延迟）。
 * - 协议 2（OPENAI_REALTIME_WS）：原生适配 OpenAI Realtime Transcription（24kHz PCM16 自动重采样，含自建 Speaches）。
 *
 * 所有 JSON 协议帧构造与事件解析均抽离为纯函数（[RealtimeProtocolCodec]），便于 JVM 单元测试覆盖。
 */
object RealtimeProtocolCodec {

    fun buildWebSocketUrl(config: AsrConfig): String {
        val raw = config.baseUrl.trim().trimEnd('/')
        val wsBase = when {
            raw.startsWith("https://", ignoreCase = true) -> "wss://" + raw.substring(8)
            raw.startsWith("http://", ignoreCase = true) -> "ws://" + raw.substring(7)
            raw.startsWith("wss://", ignoreCase = true) || raw.startsWith("ws://", ignoreCase = true) -> raw
            else -> "wss://$raw"
        }
        return when (config.protocol) {
            AsrProtocol.DASHSCOPE_REALTIME_WS -> {
                if (wsBase.contains("model=")) wsBase
                else {
                    val sep = if (wsBase.contains("?")) "&" else "?"
                    "${wsBase}${sep}model=${config.model.trim()}"
                }
            }
            AsrProtocol.OPENAI_REALTIME_WS -> {
                if (wsBase.contains("intent=")) wsBase
                else {
                    val sep = if (wsBase.contains("?")) "&" else "?"
                    "${wsBase}${sep}intent=transcription"
                }
            }
            else -> wsBase
        }
    }

    fun buildSessionUpdatePayload(config: AsrConfig, vocabulary: List<String>): String {
        val vocabText = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
        return when (config.protocol) {
            AsrProtocol.DASHSCOPE_REALTIME_WS -> {
                val transcription = JSONObject().apply {
                    if (config.language.isNotBlank()) put("language", config.language.trim())
                    if (vocabText.isNotEmpty()) {
                        put("corpus", JSONObject().put("text", vocabText))
                    }
                }
                val session = JSONObject().apply {
                    put("input_audio_format", "pcm")
                    put("sample_rate", 16000)
                    put("input_audio_transcription", transcription)
                    // 手动提交模式：用户停说时主动 commit，避免思考停顿导致中途断句丢字
                    put("turn_detection", JSONObject.NULL)
                }
                JSONObject().apply {
                    put("event_id", "voxen_cfg_${System.currentTimeMillis()}")
                    put("type", "session.update")
                    put("session", session)
                }.toString()
            }

            AsrProtocol.OPENAI_REALTIME_WS -> {
                val transcription = JSONObject().apply {
                    put("model", config.model.trim())
                    if (config.language.isNotBlank()) put("language", config.language.trim())
                    if (vocabText.isNotEmpty()) put("prompt", vocabText)
                }
                val session = JSONObject().apply {
                    put("input_audio_format", "pcm16")
                    put("input_audio_transcription", transcription)
                    put("turn_detection", JSONObject.NULL)
                }
                JSONObject().apply {
                    put("event_id", "voxen_cfg_${System.currentTimeMillis()}")
                    put("type", "transcription_session.update")
                    put("session", session)
                }.toString()
            }

            else -> "{}"
        }
    }

    fun buildAudioAppendPayload(pcmBytes: ByteArray): String {
        val b64 = Base64.getEncoder().encodeToString(pcmBytes)
        return JSONObject().apply {
            put("type", "input_audio_buffer.append")
            put("audio", b64)
        }.toString()
    }

    fun buildCommitPayload(): String = JSONObject().put("type", "input_audio_buffer.commit").toString()

    fun buildSessionFinishPayload(): String = JSONObject().put("type", "session.finish").toString()

    sealed interface ServerEvent {
        data object SessionReady : ServerEvent
        data class Delta(val text: String, val stash: String = "") : ServerEvent
        data class Completed(val transcript: String) : ServerEvent
        data object SessionFinished : ServerEvent
        data class Error(val message: String) : ServerEvent
        data object Ignored : ServerEvent
    }

    fun parseServerEvent(rawJson: String): ServerEvent {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ServerEvent.Ignored
        return when (obj.optString("type")) {
            "session.created", "transcription_session.created", "session.updated", "transcription_session.updated" ->
                ServerEvent.SessionReady

            "conversation.item.input_audio_transcription.delta" ->
                ServerEvent.Delta(obj.optString("delta"))

            "conversation.item.input_audio_transcription.text" ->
                ServerEvent.Delta(
                    text = obj.optString("text"),
                    stash = obj.optString("stash"),
                )

            "conversation.item.input_audio_transcription.completed" ->
                ServerEvent.Completed(obj.optString("transcript").trim())

            "session.finished" -> ServerEvent.SessionFinished

            "error" -> {
                val errObj = obj.optJSONObject("error")
                val msg = errObj?.optString("message").orEmpty()
                    .ifBlank { obj.optString("message").ifBlank { "流式语音服务端返回错误" } }
                ServerEvent.Error(msg)
            }

            else -> ServerEvent.Ignored
        }
    }
}

class OpenAiRealtimeAsrSession(
    private val config: AsrConfig,
    private val vocabulary: List<String>,
    private val onPartialText: ((String) -> Unit)? = null,
) : StreamingAsrSession {

    private val lock = Any()
    private val pendingPcm = ByteArrayOutputStream(FRAME_BATCH_BYTES * 2)
    private val closed = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private var socketOpened = false
    private var finishRequested = false
    private var commitSent = false

    private val finalSegments = mutableListOf<String>()
    private var latestPartialText = ""
    private var latestStashText = ""
    private val completion = CompletableDeferred<String>()

    private val ws: WebSocket

    override val hasFailed: Boolean get() = failed.get()

    init {
        val url = RealtimeProtocolCodec.buildWebSocketUrl(config)
        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("OpenAI-Beta", "realtime=v1")
        if (config.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
        }
        ws = HttpClients.realtimeWs.newWebSocket(reqBuilder.build(), Listener())
    }

    override fun offerPcm16k(pcm: ByteArray, length: Int) {
        if (closed.get() || failed.get() || length <= 0) return
        val toSend: ByteArray? = synchronized(lock) {
            pendingPcm.write(pcm, 0, length)
            if (!socketOpened || pendingPcm.size() < FRAME_BATCH_BYTES) {
                null
            } else {
                val bytes = pendingPcm.toByteArray()
                pendingPcm.reset()
                bytes
            }
        }
        if (toSend != null) sendAudioFrame(toSend)
    }

    override suspend fun finishAndAwaitTranscript(): String {
        val shouldCommitNow: Pair<Boolean, ByteArray?> = synchronized(lock) {
            finishRequested = true
            if (socketOpened && !commitSent) {
                commitSent = true
                val bytes = if (pendingPcm.size() > 0) {
                    val arr = pendingPcm.toByteArray()
                    pendingPcm.reset()
                    arr
                } else null
                true to bytes
            } else {
                // 若连接尚未 onOpen，交由 onOpen 发送 session.update 后再冲刷并 commit，严保协议帧序
                false to null
            }
        }
        if (shouldCommitNow.first && !failed.get()) {
            sendRemainingAndCommit(shouldCommitNow.second)
        }
        return try {
            withTimeout(FINISH_WAIT_MS) { completion.await() }
        } finally {
            closeSocketQuietly()
        }
    }

    private fun sendRemainingAndCommit(remaining: ByteArray?) {
        if (closed.get() || failed.get()) return
        if (remaining != null && remaining.isNotEmpty()) {
            sendAudioFrame(remaining)
        }
        ws.send(RealtimeProtocolCodec.buildCommitPayload())
        if (config.protocol == AsrProtocol.DASHSCOPE_REALTIME_WS) {
            ws.send(RealtimeProtocolCodec.buildSessionFinishPayload())
        }
    }

    override fun abort() {
        if (closed.compareAndSet(false, true)) {
            if (!completion.isCompleted) {
                completion.cancel()
            }
            runCatching { ws.cancel() }
        }
    }

    private fun sendAudioFrame(pcm16k: ByteArray) {
        if (closed.get() || failed.get()) return
        val payloadBytes = if (config.protocol == AsrProtocol.OPENAI_REALTIME_WS) {
            WavCodec.resample16kTo24k(pcm16k)
        } else {
            pcm16k
        }
        val sent = ws.send(RealtimeProtocolCodec.buildAudioAppendPayload(payloadBytes))
        if (!sent) {
            failSession(IOException("流式语音发送缓冲已满或连接已断开"))
        }
    }

    private fun flushBufferedFrames() {
        val pair: Pair<ByteArray?, Boolean> = synchronized(lock) {
            socketOpened = true
            val bytes = if (pendingPcm.size() > 0) {
                val arr = pendingPcm.toByteArray()
                pendingPcm.reset()
                arr
            } else {
                null
            }
            val commitNow = finishRequested && !commitSent
            if (commitNow) commitSent = true
            bytes to commitNow
        }
        val (buffered, commitNow) = pair
        if (commitNow) {
            sendRemainingAndCommit(buffered)
        } else if (buffered != null && buffered.isNotEmpty()) {
            sendAudioFrame(buffered)
        }
    }

    private fun failSession(error: Throwable) {
        failed.set(true)
        if (!completion.isCompleted) {
            completion.completeExceptionally(error)
        }
        closeSocketQuietly()
    }

    private fun closeSocketQuietly() {
        if (closed.compareAndSet(false, true)) {
            runCatching { ws.close(1000, "done") }
        }
    }

    private fun buildCombinedTranscript(): String {
        val committed = finalSegments.joinToString("").trim()
        if (committed.isNotEmpty()) return committed
        return (latestPartialText + latestStashText).trim()
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(RealtimeProtocolCodec.buildSessionUpdatePayload(config, vocabulary))
            flushBufferedFrames()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            when (val ev = RealtimeProtocolCodec.parseServerEvent(text)) {
                RealtimeProtocolCodec.ServerEvent.SessionReady -> {
                    flushBufferedFrames()
                }
                is RealtimeProtocolCodec.ServerEvent.Delta -> {
                    synchronized(lock) {
                        if (ev.stash.isNotEmpty()) {
                            latestPartialText = ev.text
                            latestStashText = ev.stash
                        } else if (ev.text.isNotEmpty()) {
                            latestPartialText += ev.text
                        }
                    }
                    val preview = buildCombinedTranscript()
                    if (preview.isNotBlank()) onPartialText?.invoke(preview)
                }
                is RealtimeProtocolCodec.ServerEvent.Completed -> {
                    val resultToComplete: String? = synchronized(lock) {
                        if (ev.transcript.isNotBlank()) {
                            finalSegments += ev.transcript
                            latestPartialText = ""
                            latestStashText = ""
                        }
                        if (finishRequested && config.protocol == AsrProtocol.OPENAI_REALTIME_WS) {
                            buildCombinedTranscript()
                        } else if (finishRequested && finalSegments.isNotEmpty()) {
                            buildCombinedTranscript()
                        } else {
                            null
                        }
                    }
                    if (resultToComplete != null && !completion.isCompleted) {
                        completion.complete(resultToComplete)
                    }
                }
                RealtimeProtocolCodec.ServerEvent.SessionFinished -> {
                    val textOut = synchronized(lock) { buildCombinedTranscript() }
                    if (!completion.isCompleted) {
                        completion.complete(textOut)
                    }
                }
                is RealtimeProtocolCodec.ServerEvent.Error -> {
                    failSession(IOException(ev.message))
                }
                RealtimeProtocolCodec.ServerEvent.Ignored -> Unit
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            val textOut = synchronized(lock) { buildCombinedTranscript() }
            if (finishRequested && textOut.isNotBlank() && !completion.isCompleted) {
                completion.complete(textOut)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val err = if (response != null) {
                ApiHttpException(response.code, response.message)
            } else {
                t
            }
            failSession(err)
        }
    }

    companion object {
        // 每 100ms 打包推送一次 16kHz PCM16（3200 bytes），平衡低延迟与 WebSocket 帧开销
        private const val FRAME_BATCH_BYTES = 3_200
        private const val FINISH_WAIT_MS = 10_000L
    }
}
