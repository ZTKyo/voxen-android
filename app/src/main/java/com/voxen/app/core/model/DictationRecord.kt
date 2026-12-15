package com.voxen.app.core.model

enum class RecordStatus {
    SUCCESS,
    FAILED,
}

/**
 * 语音输入记录与全链路 6 阶段精准计时快照：
 * 便于用户直观量化「停麦 / 压缩 / 识别 / AI 整理 / 上屏 / 总等待」各自耗时。
 */
data class DictationRecord(
    val id: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val modeId: String,
    val modeName: String,
    val rawText: String,
    val finalText: String,
    val sourcePackage: String = "",
    val sourceAppLabel: String = "",
    val durationMs: Long = 0L,
    val stopCaptureMs: Long = 0L,
    val encodeMs: Long = 0L,
    val asrLatencyMs: Long = 0L,
    val llmLatencyMs: Long = 0L,
    val insertLatencyMs: Long = 0L,
    val totalWaitMs: Long = 0L,
    val asrEngineLabel: String = "",
    val status: RecordStatus = RecordStatus.SUCCESS,
    val errorMessage: String = "",
    /** 失败时保留的本地 WAV 绝对路径，供一键重试 */
    val audioPath: String? = null,
) {
    val canRetry: Boolean get() = !audioPath.isNullOrBlank()
    val displayText: String get() = finalText.ifBlank { rawText }
}
