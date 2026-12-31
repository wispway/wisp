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
                s.isPaused -> com.wisp.app.ui.AppLang.tr("已暂停", "Paused")
                s.phase == ConnPhase.CONNECTING -> com.wisp.app.ui.AppLang.tr("连接中", "Connecting")
                s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.WAITING_NETWORK -> com.wisp.app.ui.AppLang.tr("无网络", "Offline")
                health == ConnectionHealth.CHECKING -> com.wisp.app.ui.AppLang.tr("确认中", "Checking")
                health == ConnectionHealth.UNCONFIRMED -> com.wisp.app.ui.AppLang.tr("连接待确认", "Unconfirmed")
                health == ConnectionHealth.RECOVERY_FAILED -> com.wisp.app.ui.AppLang.tr("恢复未完成", "Recovery failed")
                s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.RECOVERING -> com.wisp.app.ui.AppLang.tr("恢复中", "Reconnecting")
                s.phase == ConnPhase.CONNECTED -> s.activeMode?.let { com.wisp.app.ui.AppLang.proxyModeLabel(it) } ?: com.wisp.app.ui.AppLang.tr("已连接", "Connected")
                else -> com.wisp.app.ui.AppLang.tr("未连接", "Disconnected")
            }
        }
        tile.contentDescription = when {
            s.isPaused -> com.wisp.app.ui.AppLang.tr("Wisp 已暂停，点击恢复", "Wisp paused, tap to resume")
            health == ConnectionHealth.CHECKING -> com.wisp.app.ui.AppLang.tr("Wisp 正在确认连接，点击断开", "Wisp checking connectivity, tap to disconnect")
            health == ConnectionHealth.UNCONFIRMED -> com.wisp.app.ui.AppLang.tr("Wisp 连接待确认，点击断开", "Wisp unconfirmed, tap to disconnect")
            health == ConnectionHealth.RECOVERY_FAILED -> com.wisp.app.ui.AppLang.tr("Wisp 恢复未完成，点击断开", "Wisp recovery failed, tap to disconnect")
            health == ConnectionHealth.RECOVERING -> com.wisp.app.ui.AppLang.tr("Wisp 恢复中，点击断开", "Wisp reconnecting, tap to disconnect")
            s.phase == ConnPhase.CONNECTED && health == ConnectionHealth.WAITING_NETWORK -> com.wisp.app.ui.AppLang.tr("Wisp 无网络，点击断开", "Wisp offline, tap to disconnect")
            s.phase == ConnPhase.CONNECTED -> com.wisp.app.ui.AppLang.tr("Wisp 已连接，点击断开", "Wisp connected, tap to disconnect")
            s.phase == ConnPhase.CONNECTING -> com.wisp.app.ui.AppLang.tr("Wisp 正在连接", "Wisp connecting")
            else -> com.wisp.app.ui.AppLang.tr("Wisp 未连接，点击连接", "Wisp disconnected, tap to connect")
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
