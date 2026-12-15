package com.voxen.app.core.model

enum class RecordStatus {
    SUCCESS,
    FAILED,
}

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
    val asrLatencyMs: Long = 0L,
    val llmLatencyMs: Long = 0L,
    val status: RecordStatus = RecordStatus.SUCCESS,
    val errorMessage: String = "",
    /** 失败时或近期保留的本地 WAV 绝对路径，供一键重试使用 */
    val audioPath: String? = null,
) {
    val canRetry: Boolean get() = !audioPath.isNullOrBlank()
    val displayText: String get() = finalText.ifBlank { rawText }
}
