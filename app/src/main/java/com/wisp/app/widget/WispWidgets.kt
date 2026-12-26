package com.wisp.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.view.View
import android.widget.RemoteViews
import com.wisp.app.R
import com.wisp.app.WispApplication
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.TrafficHistory
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionHealth
import com.wisp.app.service.Origin
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.RunState
import com.wisp.app.service.connectionHealth
import com.wisp.app.service.formatBytes
import com.wisp.app.data.UsageAmount
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    val modeShortLabel: String = "规则",
    val pauseLabel: String,
    val canPauseOrResume: Boolean,
    val needsSetup: Boolean,
    val quotaRemainingPercent: Int? = null,
    val quotaLabel: String? = null,
)

object WidgetPresentation {
    fun build(
        state: RunState,
        profileName: String?,
        activeNodeName: String?,
        downBytesPerSec: Long?,
        upBytesPerSec: Long?,
        today: UsageAmount = UsageAmount(),
        consentRequired: Boolean = false,
        userinfo: SubscriptionUserinfo? = null,
    ): WidgetSnapshot {
        val live = state.phase == ConnPhase.CONNECTED
        val busy = state.phase == ConnPhase.CONNECTING
        val paused = state.isPaused
        val needsSetup = !live && !busy && (profileName.isNullOrBlank() || consentRequired)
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
                val time = Instant.ofEpochMilli(requireNotNull(state.pausedUntilMs)).atZone(ZoneId.systemDefault())
                "${time.format(DateTimeFormatter.ofPattern("HH:mm"))} 自动恢复"
            }
            !activeNodeName.isNullOrBlank() && !profileName.isNullOrBlank() -> "$profileName · $activeNodeName"
            !activeNodeName.isNullOrBlank() -> activeNodeName
            !profileName.isNullOrBlank() -> profileName
            else -> "尚未添加配置"
        }
        val toggleLabel = when {
            needsSetup -> "打开应用"
            paused -> "立即恢复"
            live || busy -> "断开"
            else -> "启动"
        }
        val downStr = if (!live) "今日 ↓ ${formatBytes(today.down)}" else if (downBytesPerSec != null) {
            val (n, u) = TrafficHistory.formatRate(downBytesPerSec)
            "↓ $n $u"
        } else "↓ 0 B/s"
        val upStr = if (!live) "今日 ↑ ${formatBytes(today.up)}" else if (upBytesPerSec != null) {
            val (n, u) = TrafficHistory.formatRate(upBytesPerSec)
            "↑ $n $u"
        } else "↑ 0 B/s"

        val modeLabel = when (effectiveMode) {
            ProxyMode.GLOBAL -> "全局模式"
            ProxyMode.DIRECT -> "直连模式"
            ProxyMode.RULE -> "规则模式"
        }
        val modeShortLabel = when (effectiveMode) {
            ProxyMode.GLOBAL -> "全局"
            ProxyMode.DIRECT -> "直连"
            ProxyMode.RULE -> "规则"
        }
        val pauseLabel = when {
            paused -> "取消暂停"
            live -> "暂停 15 分"
            else -> "打开应用"
        }
        val quotaPct: Int?
        val quotaText: String?
        if (userinfo?.hasQuota == true && userinfo.total != null && userinfo.total > 0L && userinfo.remainingBytes != null) {
            quotaPct = ((userinfo.remainingBytes!!.toDouble() / userinfo.total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            quotaText = "余 ${formatTrafficAmount(userinfo.remainingBytes!!)}"
        } else {
            quotaPct = null
            quotaText = null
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
            modeShortLabel = modeShortLabel,
            pauseLabel = pauseLabel,
            canPauseOrResume = live || paused,
            needsSetup = needsSetup,
            quotaRemainingPercent = quotaPct,
            quotaLabel = quotaText,
        )
    }
}

object WispWidgetActions {
    const val ACTION_TOGGLE = "com.wisp.app.widget.ACTION_TOGGLE"
    const val ACTION_TOGGLE_MODE = "com.wisp.app.widget.ACTION_TOGGLE_MODE"
    const val ACTION_PAUSE_15M = "com.wisp.app.widget.ACTION_PAUSE_15M"
}

object WispWidgetUpdater {
    private var mediumIds = intArrayOf()

    fun refresh(context: Context, ratesOnly: Boolean, snapshot: () -> WidgetSnapshot) {
        if (ratesOnly && mediumIds.isEmpty()) return
        val mgr = AppWidgetManager.getInstance(context) ?: return
        val smallIds = if (ratesOnly) intArrayOf() else mgr.getAppWidgetIds(ComponentName(context, WispSmallWidgetProvider::class.java))
        if (!ratesOnly) mediumIds = mgr.getAppWidgetIds(ComponentName(context, WispMediumWidgetProvider::class.java))
        if (smallIds.isEmpty() && mediumIds.isEmpty()) return
        val snap = snapshot()
        if (smallIds.isNotEmpty()) mgr.updateAppWidget(smallIds, buildSmallViews(context, snap))
        if (mediumIds.isNotEmpty()) mgr.updateAppWidget(mediumIds, buildMediumViews(context, snap))
    }

    internal fun buildSmallViews(context: Context, snap: WidgetSnapshot): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_wisp_small)
        rv.setImageViewResource(R.id.widget_dot, dotRes(snap.dotTone))
        rv.setTextViewText(R.id.widget_small_mode, snap.modeShortLabel)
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
            if (snap.needsSetup) openAppIntent(context, 402)
            else broadcastIntent(context, WispSmallWidgetProvider::class.java, WispWidgetActions.ACTION_TOGGLE, 402),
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
        if (snap.quotaRemainingPercent != null && !snap.quotaLabel.isNullOrBlank()) {
            rv.setViewVisibility(R.id.widget_quota_container, View.VISIBLE)
            rv.setProgressBar(R.id.widget_quota_bar, 100, snap.quotaRemainingPercent, false)
            rv.setTextViewText(R.id.widget_quota_label, snap.quotaLabel)
        } else {
            rv.setViewVisibility(R.id.widget_quota_container, View.GONE)
        }
        rv.setTextViewText(R.id.widget_mode_btn, snap.modeLabel)
        rv.setTextViewText(R.id.widget_pause_btn, snap.pauseLabel)

        rv.setOnClickPendingIntent(R.id.widget_root, openAppIntent(context, 411))
        rv.setOnClickPendingIntent(
            R.id.widget_toggle_btn,
            if (snap.needsSetup) openAppIntent(context, 412)
            else broadcastIntent(context, WispMediumWidgetProvider::class.java, WispWidgetActions.ACTION_TOGGLE, 412),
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

abstract class WispWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        dispatch(context, null)

    override fun onDisabled(context: Context) = dispatch(context, null)

    override fun onReceive(context: Context, intent: Intent) {
        when (val action = intent.action) {
            WispWidgetActions.ACTION_TOGGLE,
            WispWidgetActions.ACTION_TOGGLE_MODE,
            WispWidgetActions.ACTION_PAUSE_15M -> dispatch(context, action)
            else -> super.onReceive(context, intent)
        }
    }

    private fun dispatch(context: Context, action: String?) {
        val graph = (context.applicationContext as WispApplication).graph
        val pending = goAsync()
        graph.scope.launch {
            try {
                withTimeoutOrNull(8_000L) {
                    graph.ready.await()
                    val controller = graph.controller
                    val state = controller.state.value
                    when (action) {
                        WispWidgetActions.ACTION_TOGGLE -> {
                            if (state.phase != ConnPhase.DISCONNECTED ||
                                (graph.repository.currentConfig.value != null &&
                                    runCatching { VpnService.prepare(context) == null }.getOrDefault(false))
                            ) controller.toggleConnection(Origin.TILE)
                        }
                        WispWidgetActions.ACTION_TOGGLE_MODE -> {
                            val mode = state.activeMode ?: state.mode
                            controller.setMode(if (mode == ProxyMode.RULE) ProxyMode.GLOBAL else ProxyMode.RULE)
                        }
                        WispWidgetActions.ACTION_PAUSE_15M -> {
                            if (state.isPaused) controller.cancelPause()
                            else if (state.phase == ConnPhase.CONNECTED) controller.pauseConnection(PauseDurations.MIN_15_MS)
                        }
                    }
                    controller.refreshWidgetsNow()
                }
            } finally {
                pending.finish()
            }
        }
    }
}

class WispSmallWidgetProvider : WispWidgetProvider()
class WispMediumWidgetProvider : WispWidgetProvider()
