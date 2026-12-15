package com.voxen.app.service

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 针对小米 14 线性马达调校的细腻触觉反馈封装。
 */
class Haptics(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun recordStart() = vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))

    fun recordStop() = vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))

    fun success() = vibrate(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        } else {
            VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
    )

    fun error() = vibrate(
        VibrationEffect.createWaveform(longArrayOf(0, 22, 48, 22), intArrayOf(0, 140, 0, 160), -1)
    )

    fun tick() = vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))

    private fun vibrate(effect: VibrationEffect) {
        runCatching {
            if (vibrator?.hasVibrator() == true) {
                vibrator.vibrate(effect)
            }
        }
    }
}
