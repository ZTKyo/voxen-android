package com.voxen.app.ui.hyperos

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.voxen.app.service.InputAccessibilityService

data class PermissionHealth(
    val microphoneGranted: Boolean,
    val overlayGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val notificationsGranted: Boolean,
    val batteryUnrestricted: Boolean,
    val isXiaomiDevice: Boolean,
) {
    val coreReady: Boolean
        get() = microphoneGranted && overlayGranted && accessibilityEnabled
}

/**
 * 小米 14 / HyperOS 3（Android 16）深度权限体检与系统设置页一键直达工具：
 * 覆盖「受限设置解锁」「无障碍服务」「悬浮窗」「小米后台弹出界面」「自启动」「省电无限制」。
 */
object HyperOsPermissionHelper {

    fun isXiaomiOrHyperOs(): Boolean {
        val brand = Build.BRAND.orEmpty().lowercase()
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
        return brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") ||
            manufacturer.contains("xiaomi")
    }

    fun inspect(context: Context): PermissionHealth {
        val mic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        val overlay = Settings.canDrawOverlays(context)
        val a11y = InputAccessibilityService.isConnected()

        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val battery = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true

        return PermissionHealth(
            microphoneGranted = mic,
            overlayGranted = overlay,
            accessibilityEnabled = a11y,
            notificationsGranted = notif,
            batteryUnrestricted = battery,
            isXiaomiDevice = isXiaomiOrHyperOs(),
        )
    }

    fun openOverlaySettings(context: Context) {
        launchFirstAvailable(
            context,
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            appDetailsIntent(context),
        )
    }

    fun openAccessibilitySettings(context: Context) {
        launchFirstAvailable(
            context,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    /** 用于 Android 13–16 侧载 APK 解锁“允许受限设置”：直达应用详情页 */
    fun openAppDetailsForRestrictedSettings(context: Context) {
        launchFirstAvailable(context, appDetailsIntent(context))
    }

    /** 小米 HyperOS 独有“其他权限”页面（含：后台弹出界面、显示悬浮窗） */
    fun openXiaomiOtherPermissions(context: Context) {
        val miuiPerm = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity",
            )
            putExtra("extra_pkgname", context.packageName)
        }
        val miuiPermAlt = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            putExtra("extra_pkgname", context.packageName)
        }
        launchFirstAvailable(context, miuiPerm, miuiPermAlt, appDetailsIntent(context))
    }

    /** 小米 HyperOS 自启动管理直达 */
    fun openXiaomiAutostart(context: Context) {
        val autostart = Intent().apply {
            component = ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity",
            )
        }
        launchFirstAvailable(context, autostart, appDetailsIntent(context))
    }

    /** 省电策略 → 无限制直达 */
    fun openBatteryUnrestricted(context: Context) {
        val miuiPower = Intent().apply {
            component = ComponentName(
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
            )
            putExtra("package_name", context.packageName)
            putExtra("package_label", "Voxen")
        }
        val ignoreOpt = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        val batteryList = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        launchFirstAvailable(context, miuiPower, ignoreOpt, batteryList, appDetailsIntent(context))
    }

    private fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    private fun launchFirstAvailable(context: Context, vararg intents: Intent) {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return
        }
    }
}
