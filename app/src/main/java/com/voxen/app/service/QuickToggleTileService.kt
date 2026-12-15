package com.voxen.app.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.voxen.app.MainActivity

/**
 * 下拉控制中心快捷开关磁贴，方便随时一键启用/暂停 Voxen 悬浮助手。
 */
class QuickToggleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile(FloatingAssistantService.isRunning.value)
    }

    override fun onClick() {
        super.onClick()
        if (FloatingAssistantService.isRunning.value) {
            FloatingAssistantService.stop(this)
            syncTile(running = false)
        } else if (Settings.canDrawOverlays(this)) {
            FloatingAssistantService.start(this)
            syncTile(running = true)
        } else {
            Toast.makeText(this, "请先在 Voxen 中开启悬浮窗权限", Toast.LENGTH_SHORT).show()
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    2001,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                runCatching { startActivityAndCollapse(pi) }
            } else {
                @Suppress("DEPRECATION")
                runCatching { startActivityAndCollapse(intent) }
            }
        }
    }

    private fun syncTile(running: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Voxen"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (running) "悬浮球已开启" else "点击开启"
        }
        tile.updateTile()
    }

    companion object {
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, QuickToggleTileService::class.java),
                )
            }
        }
    }
}
