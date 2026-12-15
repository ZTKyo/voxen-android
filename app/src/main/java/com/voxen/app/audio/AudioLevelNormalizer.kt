package com.voxen.app.audio

import kotlin.math.pow

/**
 * 将原始麦克风 RMS 能量平滑归一化到 [0f, 1f]，用于驱动悬浮球 5 柱声波与外环光晕。
 * 采用快起慢落（Fast Attack / Smooth Release）和动态底噪压制，保证安静环境不抖动、说话时弹性十足。
 */
class AudioLevelNormalizer {
    private var noiseFloor = INITIAL_NOISE_FLOOR
    private var smoothed = 0f

    fun reset() {
        noiseFloor = INITIAL_NOISE_FLOOR
        smoothed = 0f
    }

    fun normalize(rms: Float): Float {
        val clamped = rms.coerceIn(0f, 1f)
        noiseFloor = if (clamped < noiseFloor) {
            noiseFloor * 0.85f + clamped * 0.15f
        } else {
            (noiseFloor * 0.992f + clamped * 0.008f).coerceAtMost(MAX_NOISE_FLOOR)
        }

        val aboveFloor = (clamped - noiseFloor * 1.35f).coerceAtLeast(0f)
        val normalized = (aboveFloor / SPEECH_CEILING).coerceIn(0f, 1f).pow(0.62f)

        val alpha = if (normalized > smoothed) ATTACK_ALPHA else RELEASE_ALPHA
        smoothed = smoothed + (normalized - smoothed) * alpha
        return smoothed.coerceIn(0f, 1f)
    }

    companion object {
        private const val INITIAL_NOISE_FLOOR = 0.006f
        private const val MAX_NOISE_FLOOR = 0.03f
        private const val SPEECH_CEILING = 0.18f
        private const val ATTACK_ALPHA = 0.55f
        private const val RELEASE_ALPHA = 0.25f
    }
}
