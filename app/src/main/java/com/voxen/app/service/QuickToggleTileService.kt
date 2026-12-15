package com.voxen.app.service

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 下拉控制中心快捷开关磁贴，方便随时一键启用/暂停 Voxen 悬浮助手。
 */
class QuickToggleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (FloatingAssistantService.isRunning.value) {
            FloatingAssistantService.stop(this)
        } else if (Settings.canDrawOverlays(this)) {
            FloatingAssistantService.start(this)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val running = FloatingAssistantService.isRunning.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Voxen"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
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
