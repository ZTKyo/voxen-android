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

data class ConnectionCheckResult(
    val ok: Boolean,
    val latencyMs: Long,
    val message: String,
)

/**
 * 语音识别（ASR）与大模型（LLM）独立连通性检测器。
 */
object ConnectionTester {

    suspend fun testAsr(config: AsrConfig): ConnectionCheckResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext ConnectionCheckResult(false, 0L, "请先填写语音识别地址、模型与 API Key")
        }
        val started = System.currentTimeMillis()
        when (config.protocol) {
            AsrProtocol.DASHSCOPE_REALTIME_WS,
            AsrProtocol.OPENAI_REALTIME_WS -> testRealtimeWs(config, started)
            AsrProtocol.OPENAI_COMPAT_HTTP -> testHttpModelsOrAuth(config, started)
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
                ConnectionCheckResult(true, elapsed, "大模型连接正常（${elapsed} ms）")
            } else {
                ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(ApiHttpException(resp.code, resp.body)))
            }
        }.getOrElse { e ->
            ConnectionCheckResult(false, System.currentTimeMillis() - started, HttpClients.friendlyError(e))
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
                resp.isSuccessful -> ConnectionCheckResult(true, elapsed, "语音识别服务连接正常（${elapsed} ms）")
                resp.code == 401 || resp.code == 403 ->
                    ConnectionCheckResult(false, elapsed, HttpClients.friendlyError(ApiHttpException(resp.code, resp.body)))
                else ->
                    // 部分私有/兼容代理不开放 /models，只要非 401/403 且能正常响应即提示端点可达
                    ConnectionCheckResult(true, elapsed, "服务端可达（HTTP ${resp.code} · ${elapsed} ms），请试说验证模型名")
            }
        }.getOrElse { e ->
            ConnectionCheckResult(false, System.currentTimeMillis() - started, HttpClients.friendlyError(e))
        }
    }
}
