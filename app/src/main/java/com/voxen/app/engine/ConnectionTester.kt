package com.voxen.app.engine

import com.voxen.app.core.model.AsrConfig
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.LlmConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ConnectionCheckResult(
    val ok: Boolean,
    val latencyMs: Long,
    val message: String,
)

object ConnectionTester {

    suspend fun testAsr(
        config: AsrConfig,
        localEngine: OnDeviceSenseVoiceEngine? = null,
    ): ConnectionCheckResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        when (config.protocol) {
            AsrProtocol.LOCAL_SENSEVOICE_ONNX -> {
                val effective = localEngine?.resolveEffectiveTier(config.localModelTier)
                if (localEngine == null || effective == null) {
                    ConnectionCheckResult(false, 0L, "离线模型尚未下载，请先点击上方一键下载")
                } else {
                    localEngine.warmUp(effective, config.language)
                    val elapsed = System.currentTimeMillis() - started
                    ConnectionCheckResult(true, elapsed, "本地「${effective.title}」已就绪并完成热加载（${elapsed} ms）")
                }
            }
            AsrProtocol.DOUBAO_STREAMING_WS -> {
                if (!config.isConfigured) {
                    ConnectionCheckResult(false, 0L, "请先填写豆包 App ID（X-Api-App-Key）与 Access Key")
                } else {
                    testDoubaoWs(config, started)
                }
            }
            AsrProtocol.DASHSCOPE_REALTIME_WS,
            AsrProtocol.OPENAI_REALTIME_WS -> {
                if (!config.isConfigured) {
                    ConnectionCheckResult(false, 0L, "请先填写语音识别地址、模型与 API Key")
                } else {
                    testRealtimeWs(config, started)
                }
            }
            AsrProtocol.OPENAI_COMPAT_HTTP -> {
                if (!config.isConfigured) {
                    ConnectionCheckResult(false, 0L, "请先填写语音识别地址、模型与 API Key")
                } else {
                    testHttpModelsOrAuth(config, started)
                }
            }
        }
    }

    suspend fun testLlm(config: LlmConfig): ConnectionCheckResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext ConnectionCheckResult(false, 0L, "请先填写大模型接口地址、模型与 API Key")
        }
        val started = System.currentTimeMillis()
        val baseUrl = HttpClients.normalizeHttpBaseUrl(config.baseUrl)
        val url = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"

        val body = JSONObject().apply {
            put("model", config.model.trim())
            put("max_tokens", 8)
            put("temperature", 0)
            put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", "回复OK")),
            )
        }
        val req = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .apply {
                if (config.apiKey.isNotBlank()) addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        runCatching {
            val resp = HttpClients.awaitText(HttpClients.connectivity, req)
            val elapsed = System.currentTimeMillis() - started
            if (resp.isSuccessful) {
                ConnectionCheckResult(true, elapsed, "大模型连接正常（往返 ${elapsed} ms）")
            } else {
                ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(ApiHttpException(resp.code, resp.body)))
            }
        }.getOrElse { e ->
            ConnectionCheckResult(false, System.currentTimeMillis() - started, HttpClients.friendlyError(e))
        }
    }

    private suspend fun testDoubaoWs(config: AsrConfig, started: Long): ConnectionCheckResult {
        val deferred = CompletableDeferred<ConnectionCheckResult>()
        val url = config.baseUrl.trim().ifBlank { "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel" }
        val req = Request.Builder()
            .url(url)
            .addHeader("X-Api-App-Key", config.appId.trim())
            .addHeader("X-Api-Access-Key", config.apiKey.trim())
            .addHeader("X-Api-Resource-Id", config.model.trim().ifBlank { "volc.bigasr.sauc.duration" })
            .addHeader("X-Api-Connect-Id", UUID.randomUUID().toString())
            .build()

        val ws = HttpClients.realtimeWs.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val elapsed = System.currentTimeMillis() - started
                    deferred.complete(ConnectionCheckResult(true, elapsed, "豆包流式 WebSocket 鉴权握手成功（${elapsed} ms）"))
                    webSocket.close(1000, "test_ok")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val elapsed = System.currentTimeMillis() - started
                    val err = if (response != null) ApiHttpException(response.code, response.message) else t
                    if (!deferred.isCompleted) {
                        deferred.complete(ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(err)))
                    }
                }
            },
        )
        return try {
            withTimeout(10_000L) { deferred.await() }
        } catch (_: Exception) {
            ws.cancel()
            ConnectionCheckResult(false, System.currentTimeMillis() - started, "豆包流式连接超时，请检查网络或鉴权信息")
        }
    }

    private suspend fun testRealtimeWs(config: AsrConfig, started: Long): ConnectionCheckResult {
        val deferred = CompletableDeferred<ConnectionCheckResult>()
        val req = Request.Builder()
            .url(RealtimeProtocolCodec.buildWebSocketUrl(config))
            .addHeader("OpenAI-Beta", "realtime=v1")
            .apply {
                if (config.apiKey.isNotBlank()) addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            .build()

        val ws = HttpClients.realtimeWs.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val elapsed = System.currentTimeMillis() - started
                    deferred.complete(ConnectionCheckResult(true, elapsed, "流式 WebSocket 握手成功（${elapsed} ms）"))
                    webSocket.close(1000, "test_ok")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val elapsed = System.currentTimeMillis() - started
                    val err = if (response != null) ApiHttpException(response.code, response.message) else t
                    if (!deferred.isCompleted) {
                        deferred.complete(ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(err)))
                    }
                }
            },
        )
        return try {
            withTimeout(10_000L) { deferred.await() }
        } catch (_: Exception) {
            ws.cancel()
            ConnectionCheckResult(false, System.currentTimeMillis() - started, "流式连接超时，请检查地址与网络")
        }
    }

    private suspend fun testHttpModelsOrAuth(config: AsrConfig, started: Long): ConnectionCheckResult {
        val baseUrl = HttpClients.normalizeHttpBaseUrl(config.baseUrl).substringBefore("/audio/transcriptions").trimEnd('/')
        val req = Request.Builder()
            .url("$baseUrl/models")
            .get()
            .apply {
                if (config.apiKey.isNotBlank()) addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            .build()

        return runCatching {
            val resp = HttpClients.awaitText(HttpClients.connectivity, req)
            val elapsed = System.currentTimeMillis() - started
            when {
                resp.isSuccessful -> ConnectionCheckResult(true, elapsed, "语音识别服务连接正常（往返 ${elapsed} ms）")
                resp.code == 401 || resp.code == 403 ->
                    ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(ApiHttpException(resp.code, resp.body)))
                else ->
                    ConnectionCheckResult(true, elapsed, "服务端可达（HTTP ${resp.code} · ${elapsed} ms）")
            }
        }.getOrElse { e ->
            ConnectionCheckResult(false, System.currentTimeMillis() - started, HttpClients.friendlyError(e))
        }
    }
}
