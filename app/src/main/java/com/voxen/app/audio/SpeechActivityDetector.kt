package com.voxen.app.audio

import kotlin.math.sqrt

/**
 * 本地轻量化有效语音活动检测（零外部依赖，低 CPU 占用）。
 * 在录音结束时用于拦截误触静音/纯底噪片段，防止把空白音频上传到 API 造成费用浪费或 Whisper 幻觉。
 */
object SpeechActivityDetector {

    private const val MIN_VOICE_RMS = 0.010f
    private const val MIN_ACTIVE_FRAMES = 3
    private const val FRAME_BYTES = 1_600 // 16kHz / 16-bit / mono 下约 50ms

    fun computeRms(pcm16Le: ByteArray, length: Int): Float {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt() shl 8
            val sample = (hi or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
            i += 2
        }
        return sqrt(sumSq / sampleCount).toFloat()
    }

    fun isDigitalSilence(buf: ByteArray, length: Int): Boolean {
        for (i in 0 until length) {
            if (buf[i].toInt() != 0) return false
        }
        return true
    }

    /**
     * 判断给定帧能量序列中是否存在真实语音活动：
     * 既要求达到最低语音门限，又要求在背景噪音之上存在明显峰值跃升。
     */
    fun containsSpeech(frameRmsList: List<Float>): Boolean {
        if (frameRmsList.size < MIN_ACTIVE_FRAMES) return false
        val sorted = frameRmsList.sorted()
        val floor = sorted[(sorted.size * 0.2).toInt().coerceIn(0, sorted.lastIndex)]
        val threshold = maxOf(MIN_VOICE_RMS, floor * 2.1f)
        val activeCount = frameRmsList.count { it >= threshold }
        return activeCount >= MIN_ACTIVE_FRAMES
    }

    fun containsSpeechPcm(pcmBytes: ByteArray): Boolean {
        if (pcmBytes.size < FRAME_BYTES * MIN_ACTIVE_FRAMES) return false
        val levels = ArrayList<Float>(pcmBytes.size / FRAME_BYTES + 1)
        var offset = 0
        val chunk = ByteArray(FRAME_BYTES)
        while (offset + FRAME_BYTES <= pcmBytes.size) {
            System.arraycopy(pcmBytes, offset, chunk, 0, FRAME_BYTES)
            levels += computeRms(chunk, FRAME_BYTES)
            offset += FRAME_BYTES
        }
        return containsSpeech(levels)
    }
}
