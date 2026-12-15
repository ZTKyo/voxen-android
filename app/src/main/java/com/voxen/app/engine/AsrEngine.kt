package com.voxen.app.engine

import com.voxen.app.core.model.AsrConfig
import java.io.File

/**
 * 真流式语音识别会话：在录音过程中持续接收 16kHz PCM16 音频帧，
 * 停止录音时立即触发 commit 并极速返回完整转写文本。
 */
interface StreamingAsrSession {
    /** 由录音线程调用：推送最新采集的 16kHz / 16-bit / mono PCM 字节片段 */
    fun offerPcm16k(pcm: ByteArray, length: Int)

    /** 通知服务端本次语音结束，等待最终转写结果 */
    suspend fun finishAndAwaitTranscript(): String

    /** 用户取消或出错时释放连接 */
    fun abort()

    /** 是否已遇到不可恢复的流式异常（便于管线立刻切换到本地 WAV 重试/降级） */
    val hasFailed: Boolean
}

interface BatchAsrEngine {
    suspend fun transcribeFile(
        wavFile: File,
        config: AsrConfig,
        vocabulary: List<String>,
    ): String
}
