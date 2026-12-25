package com.wisp.app.shortcut

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.wisp.app.R
import com.wisp.app.WispApplication
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.Origin
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ShortcutCommand(val id: Long, val action: String)

object ShortcutCommandBus {
    const val EXTRA_SHORTCUT_ACTION = "com.wisp.app.extra.SHORTCUT_ACTION"
    const val ACTION_QUICK_NODES = "quick_nodes"
    const val ACTION_SPEEDTEST = "speedtest"
    const val ACTION_CONNECT_WITH_CONSENT = "connect_with_consent"

    private val _pending = MutableStateFlow<ShortcutCommand?>(null)
    val pending: StateFlow<ShortcutCommand?> = _pending.asStateFlow()

    fun submit(action: String) {
        if (action.isBlank()) return
        _pending.value = ShortcutCommand(System.nanoTime(), action)
    }

    fun consume(id: Long) {
        if (_pending.value?.id == id) _pending.value = null
    }
}

data class ShortcutSpec(
    val id: String,
    val shortLabel: String,
    val longLabel: String,
    val iconRes: Int,
    val action: String,
    val directMainActivity: Boolean = false,
)

/**
 * Dynamic Android Launcher Shortcuts (long-press Wisp icon on home screen, v1.3.0):
 * 1. Dynamic Start / Disconnect (no-UI trampoline when VPN consent already granted)
 * 2. Dynamic Pause 15m / Resume Now
 * 3. Quick Node Switcher (opens compact node picker over Wisp)
 * 4. Connectivity Test (opens Home & runs full connectivity test)
 */
object WispShortcuts {
    const val ACTION_TOGGLE = "com.wisp.app.shortcut.TOGGLE"
    const val ACTION_PAUSE_OR_RESUME = "com.wisp.app.shortcut.PAUSE_OR_RESUME"

    private const val ID_TOGGLE = "wisp_toggle"
    private const val ID_PAUSE = "wisp_pause"
    private const val ID_NODES = "wisp_nodes"
    private const val ID_SPEEDTEST = "wisp_speedtest"

    fun buildSpecs(state: RunState): List<ShortcutSpec> {
        val active = state.phase == ConnPhase.CONNECTED || state.phase == ConnPhase.CONNECTING
        val paused = state.isPaused
        return listOf(
            ShortcutSpec(
                id = ID_TOGGLE,
                shortLabel = if (active) "断开代理" else "启动代理",
                longLabel = if (active) "断开当前代理" else "启动当前代理",
                iconRes = R.drawable.ic_shortcut_power,
                action = ACTION_TOGGLE,
                directMainActivity = false,
            ),
            ShortcutSpec(
                id = ID_PAUSE,
                shortLabel = if (paused) "立即恢复" else "暂停 15 分",
                longLabel = if (paused) "立即恢复代理" else "临时暂停 15 分钟",
                iconRes = R.drawable.ic_shortcut_pause,
                action = ACTION_PAUSE_OR_RESUME,
                directMainActivity = false,
            ),
            ShortcutSpec(
                id = ID_NODES,
                shortLabel = "切换节点",
                longLabel = "快速切换常用节点",
                iconRes = R.drawable.ic_shortcut_nodes,
                action = ShortcutCommandBus.ACTION_QUICK_NODES,
                directMainActivity = true,
            ),
            ShortcutSpec(
                id = ID_SPEEDTEST,
                shortLabel = "连通性测试",
                longLabel = "测试所有节点连通性",
                iconRes = R.drawable.ic_shortcut_speed,
                action = ShortcutCommandBus.ACTION_SPEEDTEST,
                directMainActivity = true,
            ),
        )
    }

    fun sync(context: Context, state: RunState) {
        val appCtx = context.applicationContext
        runCatching {
            val infos = buildSpecs(state).mapIndexed { rank, spec ->
                val intent = if (spec.directMainActivity) {
                    Intent(appCtx, MainActivity::class.java)
                        .setAction(Intent.ACTION_VIEW)
                        .putExtra(ShortcutCommandBus.EXTRA_SHORTCUT_ACTION, spec.action)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                } else {
                    Intent(appCtx, ShortcutActionActivity::class.java)
                        .setAction(spec.action)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                ShortcutInfoCompat.Builder(appCtx, spec.id)
                    .setShortLabel(spec.shortLabel)
                    .setLongLabel(spec.longLabel)
                    .setIcon(IconCompat.createWithResource(appCtx, spec.iconRes))
                    .setRank(rank)
                    .setIntent(intent)
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(appCtx, infos)
        }
    }
}

/**
 * Translucent no-UI trampoline so long-press Start/Disconnect and Pause 15m run without flashing
 * the full app window whenever VPN permission is already granted.
 */
class ShortcutActionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (application as? WispApplication)?.graph
        if (graph == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            graph.ready.await()
            if (isFinishing) return@launch
            if (graph.repository.currentConfig.value == null && graph.controller.state.value.phase == ConnPhase.DISCONNECTED) {
                openMainWith(ShortcutCommandBus.ACTION_CONNECT_WITH_CONSENT)
            } else {
                execute(graph)
            }
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun execute(graph: com.wisp.app.AppGraph) {
        val state = graph.controller.state.value
        when (intent?.action) {
            WispShortcuts.ACTION_TOGGLE -> {
                if (state.phase == ConnPhase.CONNECTED || state.phase == ConnPhase.CONNECTING) {
                    graph.controller.toggleConnection(Origin.TILE)
                    Toast.makeText(applicationContext, "已断开代理", Toast.LENGTH_SHORT).show()
                } else {
                    val needsConsent = runCatching { VpnService.prepare(this) != null }.getOrDefault(true)
                    if (needsConsent) {
                        openMainWith(ShortcutCommandBus.ACTION_CONNECT_WITH_CONSENT)
                    } else {
                        graph.controller.toggleConnection(Origin.TILE)
                        Toast.makeText(applicationContext, "正在启动代理", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            WispShortcuts.ACTION_PAUSE_OR_RESUME -> {
                when {
                    state.isPaused -> {
                        val needsConsent = runCatching { VpnService.prepare(this) != null }.getOrDefault(true)
                        if (needsConsent) {
                            openMainWith(ShortcutCommandBus.ACTION_CONNECT_WITH_CONSENT)
                        } else {
                            graph.controller.resumeFromPause()
                            Toast.makeText(applicationContext, "正在恢复代理", Toast.LENGTH_SHORT).show()
                        }
                    }
                    state.phase == ConnPhase.CONNECTED -> {
                        graph.controller.pauseConnection(PauseDurations.MIN_15_MS)
                        Toast.makeText(applicationContext, "已暂停 15 分钟", Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        Toast.makeText(applicationContext, "当前未连接代理", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun openMainWith(action: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(ShortcutCommandBus.EXTRA_SHORTCUT_ACTION, action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
