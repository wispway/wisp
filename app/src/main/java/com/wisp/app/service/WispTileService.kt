package com.wisp.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.wisp.app.WispApplication
import com.wisp.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Quick settings tile sharing RunController state, honest reachability and pause status. */
class WispTileService : TileService() {
    private val graph get() = (application as WispApplication).graph
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        s.launch {
            graph.controller.state.collect { updateTile() }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val s = graph.controller.state.value
        val health = s.connectionHealth()
        tile.state = when {
            s.phase == ConnPhase.CONNECTED -> Tile.STATE_ACTIVE
            s.phase == ConnPhase.CONNECTING -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Wisp"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                s.isPaused -> "已暂停"
                s.phase == ConnPhase.CONNECTING -> "连接中"
                s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.WAITING_NETWORK -> "无网络"
                health == ConnectionHealth.CHECKING -> "确认中"
                health == ConnectionHealth.UNCONFIRMED -> "连接待确认"
                health == ConnectionHealth.RECOVERY_FAILED -> "恢复未完成"
                s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.RECOVERING -> "恢复中"
                s.phase == ConnPhase.CONNECTED -> s.activeMode?.label() ?: "已连接"
                else -> "未连接"
            }
        }
        tile.contentDescription = when {
            s.isPaused -> "Wisp 已暂停，点击恢复"
            health == ConnectionHealth.CHECKING -> "Wisp 正在确认连接，点击断开"
            health == ConnectionHealth.UNCONFIRMED -> "Wisp 连接待确认，点击断开"
            health == ConnectionHealth.RECOVERY_FAILED -> "Wisp 恢复未完成，点击断开"
            health == ConnectionHealth.RECOVERING -> "Wisp 恢复中，点击断开"
            s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.WAITING_NETWORK -> "Wisp 无网络，点击断开"
            s.phase == ConnPhase.CONNECTED -> "Wisp 已连接，点击断开"
            s.phase == ConnPhase.CONNECTING -> "Wisp 正在连接"
            else -> "Wisp 未连接，点击连接"
        }
        runCatching { tile.updateTile() }
    }

    override fun onClick() {
        super.onClick()
        val s = graph.controller.state.value
        if (s.phase == ConnPhase.DISCONNECTED) {
            val prepare = runCatching { VpnService.prepare(this) }.getOrNull()
            if (prepare != null) {
                openApp()
                return
            }
        }
        graph.scope.launch {
            graph.ready.await()
            graph.controller.toggleConnection(Origin.TILE)
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pending)
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }.onFailure { startActivity(intent) }
        }
    }
}
