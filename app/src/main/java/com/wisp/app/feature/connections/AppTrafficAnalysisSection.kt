package com.wisp.app.feature.connections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.AppUsageRowUi
import com.wisp.app.data.PeriodAppUsageReport
import com.wisp.app.data.UsagePeriod
import com.wisp.app.data.buildPeriodAppUsageReport
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Surge-inspired Traffic Analysis view (v1.3.0):
 * - Today / This Week / This Month segmented selector
 * - Proxy vs Direct vs Unattributed proportional breakdown (strictly local aggregate bytes, zero domain history)
 * - Ranked per-app traffic rows tapping straight into per-app detail & routing adjustment
 */
@Composable
internal fun AppTrafficAnalysisSection(
    graph: AppGraph,
    sheets: SheetController,
    onOpenAppRouting: (String) -> Unit,
) {
    val c = LocalWispColors.current
    val rawDevice by graph.usageStore.state.collectAsStateWithLifecycle()
    val rawApp by graph.appUsageStore.state.collectAsStateWithLifecycle()
    var periodIdx by rememberSaveable { mutableIntStateOf(0) }
    val period = UsagePeriod.entries[periodIdx.coerceIn(0, UsagePeriod.entries.lastIndex)]
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            now = System.currentTimeMillis()
        }
    }

    val deviceSnap = remember(rawDevice, now) { graph.usageStore.snapshot(now) }
    val appSnap = remember(rawApp, now) { graph.appUsageStore.snapshot(now) }
    val deviceAmount = when (period) {
        UsagePeriod.DAY -> deviceSnap.day
        UsagePeriod.WEEK -> deviceSnap.week
        UsagePeriod.MONTH -> deviceSnap.month
    }
    val report = remember(period, deviceAmount, appSnap) {
        buildPeriodAppUsageReport(period, deviceAmount, appSnap.bucket(period))
    }

    var limit by remember(period) { mutableIntStateOf(40) }
    val packagesKey = remember(report.rows, limit) { report.rows.take(limit).map { it.packageName } }
    var identities by remember { mutableStateOf<Map<String, AppIdentity>>(emptyMap()) }
    LaunchedEffect(packagesKey) {
        if (packagesKey.isNotEmpty()) {
            identities = graph.appLabels.resolveIdentities(packagesKey)
        }
    }

    val s = com.wisp.app.ui.LocalAppStrings.current
    WispSegment(
        options = UsagePeriod.entries.map {
            when (it) {
                UsagePeriod.DAY -> s.tr("今日", "Today")
                UsagePeriod.WEEK -> s.tr("本周", "Week")
                UsagePeriod.MONTH -> s.tr("本月", "Month")
            }
        },
        selectedIndex = periodIdx,
        onSelect = { periodIdx = it },
        modifier = Modifier.padding(bottom = 12.dp),
    )

    // Hero Period Traffic Overview Card
    TrafficOverviewCard(report = report)

    // Per-app ranked breakdown
    GroupTitle(
        text = if (report.rows.isNotEmpty()) s.tr("应用排行 ${report.rows.size}", "Top Apps (${report.rows.size})") else s.tr("应用排行", "Top Apps"),
        horizontal = 4.dp,
        top = 16.dp,
        bottom = 8.dp,
    )
    Panel(padding = PaddingValues(0.dp)) {
        if (report.rows.isEmpty() && report.unattributedTotal <= 0L) {
            val pLabel = when (period) {
                UsagePeriod.DAY -> s.tr("今日", "Today")
                UsagePeriod.WEEK -> s.tr("本周", "This week")
                UsagePeriod.MONTH -> s.tr("本月", "This month")
            }
            WispEmptyRow(s.tr("${pLabel}暂无统计流量，连接后亮屏使用应用将自动汇总", "No recorded traffic for $pLabel yet"))
        } else {
            report.rows.take(limit).forEachIndexed { idx, row ->
                if (idx > 0) InsetDivider(64.dp)
                val id = identities[row.packageName]
                AppTrafficRankRow(
                    row = row,
                    identity = id,
                    onClick = {
                        sheets.open(SheetSpec("traffic-app-${row.packageName}") { ctl ->
                            AppTrafficDetailSheet(
                                row = row,
                                identity = id,
                                period = period,
                                controller = ctl,
                                onAdjustRouting = {
                                    ctl.close()
                                    onOpenAppRouting(row.packageName)
                                },
                            )
                        })
                    },
                )
            }
            if (report.rows.size > limit) {
                InsetDivider(64.dp)
                SheetRow(title = s.tr("显示更多应用", "Show More Apps"), onClick = { limit += 40 })
            }
            if (report.unattributedTotal > 0L) {
                if (report.rows.isNotEmpty()) InsetDivider(64.dp)
                UnattributedTrafficRow(report)
            }
        }
    }
}

@Composable
private fun TrafficOverviewCard(report: PeriodAppUsageReport) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val total = report.displayTotal
    val downTotal = maxOf(report.deviceDown, report.attributedDown)
    val upTotal = maxOf(report.deviceUp, report.attributedUp)
    val pLabel = when (report.period) {
        UsagePeriod.DAY -> s.tr("今日", "Today's")
        UsagePeriod.WEEK -> s.tr("本周", "Weekly")
        UsagePeriod.MONTH -> s.tr("本月", "Monthly")
    }

    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(s.tr("${pLabel}总流量", "$pLabel Total Traffic"), style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        formatBytes(total),
                        style = WispType.metricLarge.copy(fontSize = 26.sp),
                        color = c.ink,
                        maxLines = 1,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("↓ ${formatBytes(downTotal)}", style = WispType.value.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
                    Spacer(Modifier.height(2.dp))
                    Text("↑ ${formatBytes(upTotal)}", style = WispType.caption, color = c.uploadLabel)
                }
            }
            Spacer(Modifier.height(14.dp))

            // Surge 3-segment proportional bar: Proxy (blue) / Direct (emerald) / Unattributed (muted)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(CircleShape)
                    .background(c.track),
            ) {
                if (total > 0L) {
                    Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                        if (report.attributedProxyBytes > 0L) {
                            Box(Modifier.weight(report.attributedProxyBytes.toFloat()).fillMaxHeight().background(c.accent))
                        }
                        if (report.attributedDirectBytes > 0L) {
                            Box(Modifier.weight(report.attributedDirectBytes.toFloat()).fillMaxHeight().background(c.success))
                        }
                        if (report.unattributedTotal > 0L) {
                            Box(Modifier.weight(report.unattributedTotal.toFloat()).fillMaxHeight().background(c.quiet.copy(alpha = 0.55f)))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TrafficLegend("代理", formatBytes(report.attributedProxyBytes), StatusTone.ACCENT)
                TrafficLegend("直连", formatBytes(report.attributedDirectBytes), StatusTone.SUCCESS)
                if (report.unattributedTotal > 0L) {
                    TrafficLegend("未归属", formatBytes(report.unattributedTotal), StatusTone.NEUTRAL)
                }
            }
        }
    }
}

@Composable
private fun TrafficLegend(label: String, amount: String, tone: StatusTone) {
    val c = LocalWispColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        StatusDot(tone = tone, size = 7.dp)
        Text("$label $amount", style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1)
    }
}

@Composable
private fun AppTrafficRankRow(
    row: AppUsageRowUi,
    identity: AppIdentity?,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val pct = (row.shareOfTotal * 100f).roundToInt().coerceIn(0, 100)
    val t = row.totals
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .rowPressFeedback(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(icon = identity?.icon, size = 36.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    identity?.label ?: row.packageName,
                    style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatBytes(t.total),
                    style = WispType.value.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(c.track),
            ) {
                if (t.total > 0L) {
                    Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                        if (t.proxyTotal > 0L) {
                            Box(Modifier.weight(t.proxyTotal.toFloat()).fillMaxHeight().background(c.accent))
                        }
                        if (t.directTotal > 0L) {
                            Box(Modifier.weight(t.directTotal.toFloat()).fillMaxHeight().background(c.success))
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val splitText = buildString {
                    if (t.proxyTotal > 0L) append("代理 ${formatBytes(t.proxyTotal)}")
                    if (t.directTotal > 0L) {
                        if (isNotEmpty()) append(" · ")
                        append("直连 ${formatBytes(t.directTotal)}")
                    }
                }
                Text(splitText, style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (pct > 0) "$pct%" else "<1%", style = WispType.caption, color = c.quiet)
            }
        }
        Spacer(Modifier.width(6.dp))
        Chevron()
    }
}

@Composable
private fun UnattributedTrafficRow(report: PeriodAppUsageReport) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(icon = null, size = 36.dp, fallback = WispIcons.Layers)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("系统与其他未归属流量", style = WispType.bodyStrong, color = c.mid, modifier = Modifier.weight(1f))
                Text(formatBytes(report.unattributedTotal), style = WispType.value, color = c.mid)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "↓ ${formatBytes(report.unattributedDown)} · ↑ ${formatBytes(report.unattributedUp)} · 含系统与息屏区间",
                style = WispType.caption,
                color = c.quiet,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AppTrafficDetailSheet(
    row: AppUsageRowUi,
    identity: AppIdentity?,
    period: UsagePeriod,
    controller: SheetController,
    onAdjustRouting: () -> Unit,
) {
    val c = LocalWispColors.current
    val t = row.totals
    val pct = (row.shareOfTotal * 100f).roundToInt().coerceIn(0, 100)

    SheetHeader(
        title = identity?.label ?: row.packageName,
        subtitle = "${period.label}统计  占比 ${if (pct > 0) "$pct%" else "<1%"}",
        controller = controller,
    )
    SheetPanel {
        SheetRow(title = "总流量", value = formatBytes(t.total))
        InsetDivider(16.dp)
        SheetRow(title = "下载 / 上传", value = "↓ ${formatBytes(t.totalDown)}  ↑ ${formatBytes(t.totalUp)}")
        InsetDivider(16.dp)
        SheetRow(
            title = "代理流量",
            subtitle = "↓ ${formatBytes(t.proxyDown)}  ↑ ${formatBytes(t.proxyUp)}",
            value = formatBytes(t.proxyTotal),
            valueColor = if (t.proxyTotal > 0L) c.accent else c.mid,
        )
        InsetDivider(16.dp)
        SheetRow(
            title = "直连流量",
            subtitle = "↓ ${formatBytes(t.directDown)}  ↑ ${formatBytes(t.directUp)}",
            value = formatBytes(t.directTotal),
            valueColor = if (t.directTotal > 0L) c.ink else c.mid,
        )
    }
    Spacer(Modifier.height(14.dp))
    PrimaryButton(text = "调整应用分流", onClick = onAdjustRouting)
}
