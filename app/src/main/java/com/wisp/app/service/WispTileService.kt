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

/** Quick settings tile sharing the same RunController state as home and notifications (FR-11). */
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
        val phase = graph.controller.state.value.phase
        tile.state = when (phase) {
            ConnPhase.CONNECTED -> Tile.STATE_ACTIVE
            ConnPhase.CONNECTING -> Tile.STATE_UNAVAILABLE
            ConnPhase.DISCONNECTED -> Tile.STATE_INACTIVE
        }
        tile.label = "Wisp"
        tile.contentDescription = when (phase) {
            ConnPhase.CONNECTED -> "Wisp 已连接，点击断开"
            ConnPhase.CONNECTING -> "Wisp 正在连接"
            ConnPhase.DISCONNECTED -> "Wisp 未连接，点击连接"
        }
        runCatching { tile.updateTile() }
    }

    override fun onClick() {
        super.onClick()
        val phase = graph.controller.state.value.phase
        if (phase == ConnPhase.DISCONNECTED) {
            // Authorization must happen in an interactive screen (CONTRACT §6.1).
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
            // API 26-33 only has the Intent overload; the PendingIntent overload exists from 34.
            runCatching {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }.onFailure { startActivity(intent) }
        }
    }
}
