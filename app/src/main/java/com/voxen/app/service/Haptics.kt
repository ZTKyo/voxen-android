package com.voxen.app.service

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 针对小米 14 线性马达调校的细腻触觉反馈封装（全量兼容 Android 9 / API 28+）。
 */
class Haptics(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun recordStart() = vibratePredefinedOrShot(
        predefinedId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_CLICK else 0,
        fallbackMs = 14L,
        fallbackAmp = 140,
    )

    fun recordStop() = vibratePredefinedOrShot(
        predefinedId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_TICK else 0,
        fallbackMs = 10L,
        fallbackAmp = 110,
    )

    fun success() = vibratePredefinedOrShot(
        predefinedId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_HEAVY_CLICK else 0,
        fallbackMs = 18L,
        fallbackAmp = VibrationEffect.DEFAULT_AMPLITUDE,
    )

    fun error() = vibrate {
        VibrationEffect.createWaveform(longArrayOf(0, 22, 48, 22), intArrayOf(0, 140, 0, 160), -1)
    }

    fun tick() = vibratePredefinedOrShot(
        predefinedId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_TICK else 0,
        fallbackMs = 8L,
        fallbackAmp = 90,
    )

    private fun vibratePredefinedOrShot(predefinedId: Int, fallbackMs: Long, fallbackAmp: Int) {
        vibrate {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(predefinedId)
            } else {
                VibrationEffect.createOneShot(fallbackMs, fallbackAmp)
            }
        }
    }

    private fun vibrate(effectBuilder: () -> VibrationEffect) {
        runCatching {
            val v = vibrator ?: return
            if (v.hasVibrator()) {
                v.vibrate(effectBuilder())
            }
        }
    }
}
