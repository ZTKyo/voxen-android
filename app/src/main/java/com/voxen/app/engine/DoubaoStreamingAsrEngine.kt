package com.voxen.app.engine

import com.voxen.app.core.model.AsrConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 火山引擎豆包大模型流式语音识别 v3（SAUC BigModel）二进制协议编解码器：
 * - 端点：wss://openspeech.bytedance.com/api/v3/sauc/bigmodel（或 bigmodel_async）
 * - 默认开启 enable_ddc=true（口语顺滑：直接去除“嗯、呃、那个”与口吃重复）+ enable_itn + enable_punc，
 *   配合边说边传真流式，停说约 150–350ms 即可拿到接近成稿的干净文本！
 */
object DoubaoBinaryCodec {
    private const val PROTOCOL_VERSION = 0x1
    private const val HEADER_SIZE_UNITS = 0x1 // 1 * 4 = 4 bytes

    const val MSG_FULL_CLIENT_REQUEST = 0x1
    const val MSG_AUDIO_ONLY_REQUEST = 0x2
    const val MSG_SERVER_FULL_RESPONSE = 0x9
    const val MSG_SERVER_ERROR_RESPONSE = 0xF

    const val FLAG_NO_SEQ = 0x0
    const val FLAG_POS_SEQ = 0x1
    const val FLAG_NEG_NO_SEQ = 0x2 // 最后一包音频结束标记
    const val FLAG_NEG_WITH_SEQ = 0x3

    const val SERIALIZE_NONE = 0x0
    const val SERIALIZE_JSON = 0x1

    const val COMPRESS_NONE = 0x0
    const val COMPRESS_GZIP = 0x1

    fun buildHeader(msgType: Int, flags: Int, serialization: Int, compression: Int): ByteArray = byteArrayOf(
        ((PROTOCOL_VERSION shl 4) or HEADER_SIZE_UNITS).toByte(),
        ((msgType shl 4) or (flags and 0x0F)).toByte(),
        ((serialization shl 4) or (compression and 0x0F)).toByte(),
        0x00,
    )

    fun buildFullClientRequestPacket(
        vocabulary: List<String>,
        enableSmoothDdc: Boolean = true,
    ): ByteArray {
        val reqObj = JSONObject().apply {
            put("model_name", "bigmodel")
            put("enable_itn", true)
            put("enable_punc", true)
            put("enable_ddc", enableSmoothDdc)
            put("show_utterances", false)
            put("result_type", "full")
            val hotwords = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }
            if (hotwords.isNotEmpty()) {
                val ctx = JSONObject().put(
                    "hotwords",
                    JSONArray().apply {
                        hotwords.forEach { w -> put(JSONObject().put("word", w)) }
                    },
                )
                put("corpus", JSONObject().put("context", ctx.toString()))
            }
        }
        val root = JSONObject().apply {
            put("user", JSONObject().put("uid", "voxen_android"))
            put(
                "audio",
                JSONObject()
                    .put("format", "pcm")
                    .put("codec", "raw")
                    .put("rate", 16000)
                    .put("bits", 16)
                    .put("channel", 1),
            )
            put("request", reqObj)
        }
        val payload = gzip(root.toString().toByteArray(Charsets.UTF_8))
        val header = buildHeader(MSG_FULL_CLIENT_REQUEST, FLAG_NO_SEQ, SERIALIZE_JSON, COMPRESS_GZIP)
        return ByteBuffer.allocate(4 + 4 + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(header)
            .putInt(payload.size)
            .put(payload)
            .array()
    }

    fun buildAudioChunkPacket(pcm16k: ByteArray, isLast: Boolean): ByteArray {
        val compressed = gzip(pcm16k)
        val flags = if (isLast) FLAG_NEG_NO_SEQ else FLAG_NO_SEQ
        val header = buildHeader(MSG_AUDIO_ONLY_REQUEST, flags, SERIALIZE_NONE, COMPRESS_GZIP)
        return ByteBuffer.allocate(4 + 4 + compressed.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(header)
            .putInt(compressed.size)
            .put(compressed)
            .array()
    }

    sealed interface ParsedServerFrame {
        data class Result(val text: String, val isFinal: Boolean) : ParsedServerFrame
        data class Error(val code: Int, val message: String) : ParsedServerFrame
        data object Ignored : ParsedServerFrame
    }

    fun parseServerFrame(bytes: ByteArray): ParsedServerFrame {
        if (bytes.size < 8) return ParsedServerFrame.Ignored
        val headerBytes = (bytes[0].toInt() and 0x0F) * 4
        if (headerBytes < 4 || bytes.size < headerBytes + 4) return ParsedServerFrame.Ignored

        val msgType = (bytes[1].toInt() shr 4) and 0x0F
        val flags = bytes[1].toInt() and 0x0F
        val compression = bytes[2].toInt() and 0x0F

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(headerBytes)

        when (msgType) {
            MSG_SERVER_FULL_RESPONSE -> {
                val hasSequence = (flags and 0x01) != 0
                val isLast = (flags and 0x02) != 0
                if (hasSequence) {
                    if (buf.remaining() < 8) return ParsedServerFrame.Ignored
                    val seq = buf.int
                    val payloadLen = buf.int
                    if (payloadLen < 0 || payloadLen > buf.remaining()) return ParsedServerFrame.Ignored
                    val raw = ByteArray(payloadLen)
                    buf.get(raw)
                    val decoded = decodePayload(raw, compression)
                    return parseResultJson(decoded, isFinal = isLast || seq < 0)
                } else {
                    val payloadLen = buf.int
                    if (payloadLen < 0 || payloadLen > buf.remaining()) return ParsedServerFrame.Ignored
                    val raw = ByteArray(payloadLen)
                    buf.get(raw)
                    val decoded = decodePayload(raw, compression)
                    return parseResultJson(decoded, isFinal = isLast)
                }
            }

            MSG_SERVER_ERROR_RESPONSE -> {
                if (buf.remaining() < 8) return ParsedServerFrame.Error(-1, "豆包语音服务端返回错误")
                val errCode = buf.int
                val msgLen = buf.int
                val msg = if (msgLen in 1..buf.remaining()) {
                    val raw = ByteArray(msgLen)
                    buf.get(raw)
                    String(decodePayload(raw, compression), Charsets.UTF_8)
                } else {
                    "错误码 $errCode"
                }
                return ParsedServerFrame.Error(errCode, msg)
            }

            else -> return ParsedServerFrame.Ignored
        }
    }

    private fun parseResultJson(payloadBytes: ByteArray, isFinal: Boolean): ParsedServerFrame {
        val textJson = String(payloadBytes, Charsets.UTF_8)
        val obj = runCatching { JSONObject(textJson) }.getOrNull() ?: return ParsedServerFrame.Ignored
        val text = obj.optJSONObject("result")?.optString("text").orEmpty().trim()
        return ParsedServerFrame.Result(text = text, isFinal = isFinal)
    }

    private fun decodePayload(raw: ByteArray, compression: Int): ByteArray =
        if (compression == COMPRESS_GZIP) runCatching { gunzip(raw) }.getOrDefault(raw) else raw

    private fun gzip(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(data.size)
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun gunzip(data: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
}

/**
 * 火山引擎豆包流式 ASR v3 会话实现：
 * 支持 `appId` + `apiKey`（X-Api-App-Key / X-Api-Access-Key），支持在 `model` 字段指定 Resource ID
 * （默认 `volc.bigasr.sauc.duration`，Seed 2.0 可填 `volc.seedasr.sauc.duration`）。
 */
class DoubaoStreamingAsrSession(
    private val config: AsrConfig,
    private val vocabulary: List<String>,
    private val enableSmoothDdc: Boolean = true,
    private val onPartialText: ((String) -> Unit)? = null,
) : StreamingAsrSession {

    private val lock = Any()
    private val pendingPcm = ByteArrayOutputStream(FRAME_BATCH_BYTES * 2)
    private val closed = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private var socketOpened = false
    private var finishRequested = false
    private var latestText = ""
    private val completion = CompletableDeferred<String>()
    private val ws: WebSocket

    override val hasFailed: Boolean get() = failed.get()

    init {
        val url = config.baseUrl.trim().ifBlank { "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel" }
        val resourceId = config.model.trim().ifBlank { "volc.bigasr.sauc.duration" }
        val req = Request.Builder()
            .url(url)
            .addHeader("X-Api-App-Key", config.appId.trim())
            .addHeader("X-Api-Access-Key", config.apiKey.trim())
            .addHeader("X-Api-Resource-Id", resourceId)
            .addHeader("X-Api-Connect-Id", UUID.randomUUID().toString())
            .build()
        ws = HttpClients.realtimeWs.newWebSocket(req, Listener())
    }

    override fun offerPcm16k(pcm: ByteArray, length: Int) {
        if (closed.get() || failed.get() || length <= 0) return
        val toSend: ByteArray? = synchronized(lock) {
            pendingPcm.write(pcm, 0, length)
            if (!socketOpened || pendingPcm.size() < FRAME_BATCH_BYTES) null
            else {
                val arr = pendingPcm.toByteArray()
                pendingPcm.reset()
                arr
            }
        }
        if (toSend != null) sendAudio(toSend, isLast = false)
    }

    override suspend fun finishAndAwaitTranscript(): String {
        val toSendNow: ByteArray? = synchronized(lock) {
            finishRequested = true
            if (socketOpened) {
                val arr = pendingPcm.toByteArray()
                pendingPcm.reset()
                arr
            } else {
                // 若连接尚未 onOpen，交由 onOpen 发送 FullClientRequest 后再发末包，严保协议帧序
                null
            }
        }
        if (toSendNow != null && !failed.get()) {
            sendAudio(toSendNow, isLast = true)
        }
        return try {
            withTimeout(FINISH_WAIT_MS) { completion.await() }
        } finally {
            closeQuietly()
        }
    }

    override fun abort() {
        if (closed.compareAndSet(false, true)) {
            if (!completion.isCompleted) completion.cancel()
            runCatching { ws.cancel() }
        }
    }

    private fun sendAudio(pcm: ByteArray, isLast: Boolean) {
        if (closed.get() || failed.get()) return
        val packet = DoubaoBinaryCodec.buildAudioChunkPacket(pcm, isLast)
        if (!ws.send(packet.toByteString())) {
            failSession(IOException("豆包流式连接已断开"))
        }
    }

    private fun failSession(error: Throwable) {
        failed.set(true)
        if (!completion.isCompleted) completion.completeExceptionally(error)
        closeQuietly()
    }

    private fun closeQuietly() {
        if (closed.compareAndSet(false, true)) {
            runCatching { ws.close(1000, "done") }
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val initPkt = DoubaoBinaryCodec.buildFullClientRequestPacket(vocabulary, enableSmoothDdc)
            webSocket.send(initPkt.toByteString())
            val pair: Pair<ByteArray, Boolean> = synchronized(lock) {
                socketOpened = true
                val arr = pendingPcm.toByteArray()
                pendingPcm.reset()
                arr to finishRequested
            }
            val (buffered, alreadyFinishing) = pair
            if (alreadyFinishing) {
                sendAudio(buffered, isLast = true)
            } else if (buffered.isNotEmpty()) {
                sendAudio(buffered, isLast = false)
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            when (val frame = DoubaoBinaryCodec.parseServerFrame(bytes.toByteArray())) {
                is DoubaoBinaryCodec.ParsedServerFrame.Result -> {
                    val updated: String? = synchronized(lock) {
                        if (frame.text.isNotBlank() && frame.text != latestText) {
                            latestText = frame.text
                            frame.text
                        } else {
                            null
                        }
                    }
                    if (updated != null && !frame.isFinal) {
                        runCatching { onPartialText?.invoke(updated) }
                    }
                    if (frame.isFinal && !completion.isCompleted) {
                        val finalOut = synchronized(lock) { latestText }
                        completion.complete(finalOut)
                    }
                }
                is DoubaoBinaryCodec.ParsedServerFrame.Error -> {
                    failSession(IOException("豆包语音错误(${frame.code})：${frame.message.take(80)}"))
                }
                DoubaoBinaryCodec.ParsedServerFrame.Ignored -> Unit
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (finishRequested && latestText.isNotBlank() && !completion.isCompleted) {
                completion.complete(latestText)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val err = if (response != null) ApiHttpException(response.code, response.message) else t
            failSession(err)
        }
    }

    companion object {
        // 每 100ms 推一包（3200 bytes PCM16），符合火山官方推荐 100–200ms 帧长
        private const val FRAME_BATCH_BYTES = 3_200
        private const val FINISH_WAIT_MS = 8_000L
    }
}
