package com.wisp.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews
import com.wisp.app.R
import com.wisp.app.WispApplication
import com.wisp.app.data.TrafficHistory
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.Origin
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.label
import com.wisp.app.ui.MainActivity
import com.wisp.core.compile.ProxyMode

/** Pure JVM presentation state for both Small and Medium home-screen widgets (v1.2.0). */
enum class WidgetDotTone { EMERALD, AMBER, MUTED }

data class WidgetSnapshot(
    val statusText: String,
    val subtitleText: String,
    val dotTone: WidgetDotTone,
    val toggleLabel: String,
    val toggleActive: Boolean,
    val downRateText: String,
    val upRateText: String,
    val modeLabel: String,
    val pauseLabel: String,
    val canPauseOrResume: Boolean,
)

object WidgetPresentation {
    fun build(
        state: RunState,
        profileName: String?,
        activeNodeName: String?,
        downBytesPerSec: Long?,
        upBytesPerSec: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): WidgetSnapshot {
        val live = state.phase == ConnPhase.CONNECTED
        val busy = state.phase == ConnPhase.CONNECTING
        val paused = state.isPaused
        val health = state.connectionHealth()
        val effectiveMode = if (live) (state.activeMode ?: state.mode) else state.mode

        val status = when {
            paused -> "已暂停"
            busy -> "连接中"
            live && health == ConnectionHealth.WAITING_NETWORK -> "无网络"
            live && health == ConnectionHealth.RECOVERING -> "恢复中"
            live && health == ConnectionHealth.CHECKING -> "确认中"
            live && health == ConnectionHealth.UNCONFIRMED -> "待确认"
            live && health == ConnectionHealth.RECOVERY_FAILED -> "恢复未完成"
            live -> "运行中"
            else -> "未连接"
        }
        val dot = when {
            paused -> WidgetDotTone.AMBER
            live && health == ConnectionHealth.HEALTHY -> WidgetDotTone.EMERALD
            live && health == ConnectionHealth.CHECKING -> WidgetDotTone.EMERALD
            live -> WidgetDotTone.AMBER
            else -> WidgetDotTone.MUTED
        }
        val subtitle = when {
            paused -> {
                val rem = PauseDurations.formatRemaining(((state.pausedUntilMs ?: nowMs) - nowMs).coerceAtLeast(0L))
                "剩余 $rem 自动恢复"
            }
            !activeNodeName.isNullOrBlank() && !profileName.isNullOrBlank() -> "$profileName · $activeNodeName"
            !activeNodeName.isNullOrBlank() -> activeNodeName
            !profileName.isNullOrBlank() -> profileName
            else -> "轻触启动代理"
        }
        val toggleLabel = when {
            paused -> "立即恢复"
            live || busy -> "断开"
            else -> "启动"
        }
        val downStr = if (live && downBytesPerSec != null) {
            val (n, u) = TrafficHistory.formatRate(downBytesPerSec)
            "↓ $n $u"
        } else "↓ 0 B/s"
        val upStr = if (live && upBytesPerSec != null) {
            val (n, u) = TrafficHistory.formatRate(upBytesPerSec)
            "↑ $n $u"
        } else "↑ 0 B/s"

        val modeLabel = when (effectiveMode) {
            ProxyMode.GLOBAL -> "全局模式"
            ProxyMode.DIRECT -> "直连模式"
            ProxyMode.RULE -> "规则模式"
        }
        val pauseLabel = when {
            paused -> "取消暂停"
            live -> "暂停 15 分"
            else -> "打开应用"
        }
        return WidgetSnapshot(
            statusText = status,
            subtitleText = subtitle,
            dotTone = dot,
            toggleLabel = toggleLabel,
            toggleActive = live || busy,
            downRateText = downStr,
            upRateText = upStr,
            modeLabel = modeLabel,
            pauseLabel = pauseLabel,
            canPauseOrResume = live || paused,
        )
    }
}

object WispWidgetActions {
    const val ACTION_TOGGLE = "com.wisp.app.widget.ACTION_TOGGLE"
    const val ACTION_TOGGLE_MODE = "com.wisp.app.widget.ACTION_TOGGLE_MODE"
    const val ACTION_PAUSE_15M = "com.wisp.app.widget.ACTION_PAUSE_15M"
}

object WispWidgetUpdater {
    fun hasAnyWidgets(context: Context): Boolean {
        val mgr = AppWidgetManager.getInstance(context) ?: return false
        val small = mgr.getAppWidgetIds(ComponentName(context, WispSmallWidgetProvider::class.java))
        if (small.isNotEmpty()) return true
        val medium = mgr.getAppWidgetIds(ComponentName(context, WispMediumWidgetProvider::class.java))
        return medium.isNotEmpty()
    }

    fun refresh(context: Context, snapshot: WidgetSnapshot) {
        val mgr = AppWidgetManager.getInstance(context) ?: return
        val smallIds = mgr.getAppWidgetIds(ComponentName(context, WispSmallWidgetProvider::class.java))
        if (smallIds.isNotEmpty()) {
            val views = buildSmallViews(context, snapshot)
            for (id in smallIds) mgr.updateAppWidget(id, views)
        }
        val mediumIds = mgr.getAppWidgetIds(ComponentName(context, WispMediumWidgetProvider::class.java))
        if (mediumIds.isNotEmpty()) {
            val views = buildMediumViews(context, snapshot)
            for (id in mediumIds) mgr.updateAppWidget(id, views)
        }
    }

    internal fun buildSmallViews(context: Context, snap: WidgetSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_wisp_small)
        rv.setImageViewResource(R.id.widget_dot, dotRes(snap.dotTone))
        rv.setTextViewText(R.id.widget_status, snap.statusText)
        rv.setTextViewText(R.id.widget_subtitle, snap.subtitleText)
        rv.setTextViewText(R.id.widget_toggle_btn, snap.toggleLabel)
        rv.setInt(
            R.id.widget_toggle_btn,
            "setBackgroundResource",
            if (snap.toggleActive) R.drawable.widget_pill_neutral else R.drawable.widget_pill_accent,
        )
        rv.setTextColor(
            R.id.widget_toggle_btn,
            context.getColor(if (snap.toggleActive) R.color.widget_ink else R.color.widget_on_accent),
        )
        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 401))
        rv.setOnClickPendingIntent(
            R.id.widget_toggle_btn,
            broadcastIntent(context, WispSmallWidgetProvider::class.java, WispWidgetActions.ACTION_TOGGLE, 402),
        )
        return rv
    }

    internal fun buildMediumViews(context: Context, snap: WidgetSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_wisp_medium)
        rv.setImageViewResource(R.id.widget_dot, dotRes(snap.dotTone))
        rv.setTextViewText(R.id.widget_status, snap.statusText)
        rv.setTextViewText(R.id.widget_node, snap.subtitleText)
        rv.setTextViewText(R.id.widget_toggle_btn, snap.toggleLabel)
        rv.setInt(
            R.id.widget_toggle_btn,
            "setBackgroundResource",
            if (snap.toggleActive) R.drawable.widget_pill_neutral else R.drawable.widget_pill_accent,
        )
        rv.setTextColor(
            R.id.widget_toggle_btn,
            context.getColor(if (snap.toggleActive) R.color.widget_ink else R.color.widget_on_accent),
        )
        rv.setTextViewText(R.id.widget_down_rate, snap.downRateText)
        rv.setTextViewText(R.id.widget_up_rate, snap.upRateText)
        rv.setTextViewText(R.id.widget_mode_btn, snap.modeLabel)
        rv.setTextViewText(R.id.widget_pause_btn, snap.pauseLabel)

        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 411))
        rv.setOnClickPendingIntent(
            R.id.widget_toggle_btn,
            broadcastIntent(context, WispMediumWidgetProvider::class.java, WispWidgetActions.ACTION_TOGGLE, 412),
        )
        rv.setOnClickPendingIntent(
            R.id.widget_mode_btn,
            broadcastIntent(context, WispMediumWidgetProvider::class.java, WispWidgetActions.ACTION_TOGGLE_MODE, 413),
        )
        rv.setOnClickPendingIntent(
            R.id.widget_pause_btn,
            if (snap.canPauseOrResume) {
                broadcastIntent(context, WispMediumWidgetProvider::class.java, WispWidgetActions.ACTION_PAUSE_15M, 414)
            } else {
                openAppIntent(context, 415)
            },
        )
        return rv
    }

    private fun dotRes(tone: WidgetDotTone): Int = when (tone) {
        WidgetDotTone.EMERALD -> R.drawable.widget_dot_emerald
        WidgetDotTone.AMBER -> R.drawable.widget_dot_amber
        WidgetDotTone.MUTED -> R.drawable.widget_dot_muted
    }

    private fun openAppIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun broadcastIntent(
        context: Context,
        cls: Class<*>,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, cls).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

private fun handleWidgetAction(context: Context, action: String?) {
    val app = context.applicationContext as? WispApplication ?: return
    val graph = runCatching { app.graph }.getOrNull() ?: return
    val controller = graph.controller
    when (action) {
        WispWidgetActions.ACTION_TOGGLE -> {
            val st = controller.state.value
            val needsStart = st.isPaused || st.phase == ConnPhase.DISCONNECTED
            if (needsStart && VpnService.prepare(context) != null) {
                // VPN consent requires an Activity; bring user to Home cleanly.
                runCatching {
                    context.startActivity(
                        Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
                return
            }
            controller.toggleConnection(Origin.TILE)
        }
        WispWidgetActions.ACTION_TOGGLE_MODE -> {
            val cur = controller.state.value.activeMode ?: controller.state.value.mode
            val next = if (cur == ProxyMode.RULE) ProxyMode.GLOBAL else ProxyMode.RULE
            controller.setMode(next)
        }
        WispWidgetActions.ACTION_PAUSE_15M -> {
            val st = controller.state.value
            if (st.isPaused) controller.cancelPause()
            else if (st.phase == ConnPhase.CONNECTED) controller.pauseConnection(PauseDurations.MIN_15_MS)
        }
    }
    controller.refreshWidgetsNow()
}

class WispSmallWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext as? WispApplication ?: return
        runCatching { app.graph.controller.refreshWidgetsNow() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == WispWidgetActions.ACTION_TOGGLE) {
            handleWidgetAction(context, intent.action)
        }
    }
}

class WispMediumWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext as? WispApplication ?: return
        runCatching { app.graph.controller.refreshWidgetsNow() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            WispWidgetActions.ACTION_TOGGLE,
            WispWidgetActions.ACTION_TOGGLE_MODE,
            WispWidgetActions.ACTION_PAUSE_15M,
            -> handleWidgetAction(context, intent.action)
        }
    }
}
