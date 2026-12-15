package com.voxen.app.engine

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class HttpTextResponse(
    val code: Int,
    val isSuccessful: Boolean,
    val body: String,
)

/**
 * 共享连接池的 OkHttp 客户端集合：
 * 支持录音阶段后台 DNS/TCP/TLS 连接预热（Keep-Alive 复用），省去停说后 120–210ms 冷建连耗时。
 */
object HttpClients {
    private val sharedPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedPool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val batchAsr: OkHttpClient = baseClient.newBuilder()
        .writeTimeout(45, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    val realtimeWs: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    val modelDownload: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun llm(timeoutSeconds: Int): OkHttpClient {
        val sec = timeoutSeconds.coerceIn(5, 60).toLong()
        return baseClient.newBuilder()
            .writeTimeout(sec, TimeUnit.SECONDS)
            .readTimeout(sec, TimeUnit.SECONDS)
            .callTimeout(sec + 4, TimeUnit.SECONDS)
            .build()
    }

    val connectivity: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * 后台轻量预热目标域名连接池：录音刚开始时触发一次极小 HEAD 握手，
     * 等用户讲完话按下停止时，热 Keep-Alive 通道已在池中等候。
     */
    fun preWarmOrigin(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) return
        val origin = runCatching {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme ?: return
            val host = uri.host ?: return
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$portPart/"
        }.getOrNull() ?: return

        val req = Request.Builder().url(origin).head().build()
        connectivity.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) {
                response.close()
            }
        })
    }

    suspend fun awaitText(client: OkHttpClient, request: Request): HttpTextResponse =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bodyStr = response.body?.string().orEmpty()
                        val result = HttpTextResponse(response.code, response.isSuccessful, bodyStr)
                        response.close()
                        if (cont.isActive) cont.resume(result)
                    } catch (e: IOException) {
                        response.close()
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
            })
        }

    fun normalizeHttpBaseUrl(raw: String): String = raw.trim().trimEnd('/')

    fun friendlyError(error: Throwable): String {
        val cause = error.cause ?: error
        val msg = error.message.orEmpty()
        return when {
            error is ApiHttpException -> when (error.code) {
                401 -> "API 密钥无效或已过期（401）"
                403 -> "接口拒绝访问，请检查密钥权限（403）"
                404 -> "接口地址或模型名不存在（404）"
                429 -> "请求频率受限或额度不足（429）"
                in 500..599 -> "服务端暂时不可用（${error.code}），可稍后重试"
                else -> "接口返回错误（HTTP ${error.code}）"
            }
            cause is UnknownHostException || error is UnknownHostException -> "无法连接服务器，请检查网络或代理设置"
            cause is SocketTimeoutException || error is SocketTimeoutException -> "网络请求超时，录音已本地保留"
            cause is SSLException || error is SSLException -> "安全证书校验失败，请检查接口地址"
            msg.isNotBlank() -> msg.take(72)
            else -> "处理失败，请重试"
        }
    }
}

class ApiHttpException(val code: Int, val detail: String) :
    IOException("HTTP $code: ${detail.take(200)}")
