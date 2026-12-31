package com.wisp.app.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.LastSessionSummary
import com.wisp.app.data.MissingNodeNotice
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.UsageAmount
import com.wisp.app.data.activeResourceWarnings
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.CloseButton
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowSymbol
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.WispConfig

/** Surge 6-inspired Last Session summary card displayed cleanly while disconnected. */
@Composable
internal fun LastSessionCard(last: LastSessionSummary) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(s.tr("上次会话", "Last Session"), style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                Text(
                    relativeTime(java.time.Instant.ofEpochMilli(last.endedAtMs).toString(), en = s.isEnglish),
                    style = WispType.caption,
                    color = c.quiet,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1.1f)) {
                    Text(s.tr("时长", "Duration"), style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(formatCompactDuration(last.durationMs, s.isEnglish), style = WispType.stat, color = c.ink, maxLines = 1)
                }
                Column(Modifier.weight(1.1f)) {
                    Text(s.tr("流量", "Traffic"), style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(formatBytes(last.totalBytes), style = WispType.stat, color = c.ink, maxLines = 1)
                    if (last.totalBytes > 0L) {
                        Spacer(Modifier.height(1.dp))
                        Text("↓${formatBytes(last.downBytes)}", style = WispType.caption.copy(fontSize = 11.sp), color = c.quiet, maxLines = 1)
                    }
                }
                Column(Modifier.weight(0.8f)) {
                    Text(s.tr("峰值连接", "Peak"), style = WispType.caption, color = c.mid)
                    Spacer(Modifier.height(3.dp))
                    Text(last.peakConnections.toString(), style = WispType.stat, color = c.ink, maxLines = 1)
                }
            }
        }
    }
}

internal fun formatCompactDuration(ms: Long, en: Boolean = com.wisp.app.ui.AppLang.isEnglish): String {
    val sec = (ms / 1_000L).coerceAtLeast(1L)
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return if (en) {
        when {
            h > 0L -> "${h}h ${m}m"
            m > 0L -> "${m}m ${s}s"
            else -> "${s}s"
        }
    } else {
        when {
            h > 0L -> "${h} 时 ${m} 分"
            m > 0L -> "${m} 分 ${s} 秒"
            else -> "${s} 秒"
        }
    }
}

/** Left half of the 2-column Bento pair: Outbound Mode & active link overview. */
@Composable
internal fun OutboundBentoCard(
    modeLabel: String,
    networkLabel: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Panel(modifier = modifier, padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .rowPressFeedback(onClick = onClick)
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            val s = com.wisp.app.ui.LocalAppStrings.current
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(s.tr("全局路由", "Global Routing"), style = WispType.caption.copy(fontWeight = FontWeight.Medium), color = c.mid, modifier = Modifier.weight(1f))
                Icon(WispIcons.Route, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                modeLabel,
                style = WispType.metricLarge.copy(fontSize = 19.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone = if (active) StatusTone.ACCENT else StatusTone.NEUTRAL, size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    networkLabel,
                    style = WispType.caption,
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Unified Swiss-grid 2x2 Bento card geometry for the Home Dashboard (v2.2.2):
 * Locks height (108dp), header rail (24dp), focal value rail (26dp @ 17sp), and footer rail (24dp)
 * so Default Proxy, Profile, Connectivity Test, and Today Usage align pixel-for-pixel.
 */
@Composable
internal fun WispBentoMetricCard(
    title: String,
    headline: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    headlineColor: Color = LocalWispColors.current.ink,
    onLongClick: (() -> Unit)? = null,
    headerTrailing: @Composable () -> Unit = {},
    footer: @Composable BoxScope.() -> Unit = {},
) {
    val c = LocalWispColors.current
    Panel(modifier = modifier.heightIn(min = 108.dp), padding = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 108.dp)
                .rowPressFeedback(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = WispType.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                headerTrailing()
            }
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = 26.dp).padding(vertical = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    headline,
                    style = WispType.heroTitle.copy(fontSize = 17.sp),
                    color = headlineColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp),
                contentAlignment = Alignment.BottomStart,
                content = footer,
            )
        }
    }
}

/** Right half of the 2-column Bento pair: Today's Usage aligned with the unified 2x2 Bento grid. */
@Composable
internal fun TodayUsageBentoCard(
    today: UsageAmount,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val total = (today.up + today.down).coerceAtLeast(0L)
    WispBentoMetricCard(
        title = s.tr("今日用量", "Today"),
        headline = formatBytes(total),
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        headerTrailing = { Chevron() },
        footer = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Bottom) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "↓ ${formatBytes(today.down)}",
                        style = WispType.caption.copy(fontSize = 11.sp),
                        color = c.mid,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "↑ ${formatBytes(today.up)}",
                        style = WispType.caption.copy(fontSize = 11.sp),
                        color = c.quiet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(c.track),
                ) {
                    if (total > 0L) {
                        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                            if (today.down > 0L) {
                                Box(Modifier.weight(today.down.toFloat()).fillMaxHeight().background(c.lineDown))
                            }
                            if (today.up > 0L) {
                                Box(Modifier.weight(today.up.toFloat()).fillMaxHeight().background(c.lineUp))
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun MissingNodePanel(
    notice: MissingNodeNotice,
    onPick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalWispColors.current
    Panel(padding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(tone = StatusTone.WARN, size = 7.dp)
            Spacer(Modifier.width(9.dp))
            val s = com.wisp.app.ui.LocalAppStrings.current
            Column(Modifier.weight(1f)) {
                Text(s.tr("原节点 ${notice.lostNodeName} 已下线", "Node ${notice.lostNodeName} unavailable"), style = WispType.label.copy(fontWeight = FontWeight.SemiBold), color = c.warn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.tr("已自动切至 ${notice.fallbackLabel}", "Switched to ${notice.fallbackLabel}"), style = WispType.caption, color = c.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RowAction(s.tr("改选", "Change"), onClick = onPick)
            CloseButton(onClick = onDismiss)
        }
    }
}

/** Before a result exists the whole row starts the same test. */
@Composable
internal fun ConnectivityTestRow(
    connectivity: com.wisp.app.data.ConnectivityUiState,
    latencyVisible: Boolean,
    onTestAll: () -> Unit,
    onOpenDetails: () -> Unit,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val display = com.wisp.app.ui.connectivityRowDisplay(connectivity, latencyVisible)
    val addressFailed = connectivity.addresses.values.any { it is com.wisp.app.data.AddressCheckState.Failed }
    val showIssue = !display.running && (addressFailed || connectivity.probeError != null)
    Row(
        Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight)
            .rowPressFeedback(if (display.running) onOpenDetails else onTestAll)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowSymbol(WispIcons.Gauge, tint = c.accent)
        Spacer(Modifier.width(12.dp))
        Text(s.tr("连通性测试", "Connectivity Test"), style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
        if (display.text != null) {
            Box(
                modifier = Modifier
                    .heightIn(min = WispRowMinHeight)
                    .rowPressFeedback(onOpenDetails)
                    .semantics {
                        contentDescription = display.contentDescription + if (addressFailed) s.tr("，订阅地址异常", ", subscription URL issue") else ""
                    },
            ) {
                Row(
                    Modifier.heightIn(min = WispRowMinHeight).padding(start = 8.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        display.text,
                        style = WispType.value.copy(fontWeight = FontWeight.Medium),
                        color = when {
                            display.running -> c.accent
                            showIssue || display.text == "未测得" || display.text == "Unmeasured" -> c.warn
                            else -> c.ink
                        },
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.width(4.dp))
                    Chevron()
                }
            }
        }
    }
}

enum class HomeImport { ADD, SCAN, PHOTO, URL, PASTE, FILE }

@Composable
fun ImportOptions(onPick: (HomeImport) -> Unit) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val items = listOf(
        s.tr("扫描二维码", "Scan QR Code") to HomeImport.SCAN,
        s.tr("从相册识别二维码", "Scan from Photos") to HomeImport.PHOTO,
        s.tr("订阅地址", "Subscription URL") to HomeImport.URL,
        s.tr("从剪贴板导入", "Import from Clipboard") to HomeImport.PASTE,
        s.tr("选择文件", "Choose File") to HomeImport.FILE,
    )
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { i, (label, kind) ->
            if (i > 0) InsetDivider(16.dp)
            Pressable(
                onClick = { onPick(kind) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = WispType.bodyStrong.copy(color = c.accent), modifier = Modifier.weight(1f))
                    Chevron()
                }
            }
        }
    }
}

/** Current config row merged with subscription status and a single refresh button. */
@Composable
internal fun ConfigRow(
    summary: ProfileSummary?,
    config: WispConfig,
    update: UpdateUi?,
    onOpenProfiles: () -> Unit,
    onRefresh: () -> Unit,
    onRetryResources: () -> Unit,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val isSubscription = !summary?.sourceUrl.isNullOrBlank()
    val busy = update?.busy == true
    val failed = update?.ok == false
    val pending = summary?.pendingUpdate != null
    val hasResourceIssue = summary != null && summary.activeResourceWarnings().isNotEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WispRowMinHeight)
            .rowPressFeedback(onOpenProfiles)
            .padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowSymbol(WispIcons.FolderOutline, tint = c.mid)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                summary?.name ?: config.name,
                style = WispType.bodyStrong,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val (line, color) = when {
                failed -> (update?.failureText ?: s.tr("更新失败，已保留当前配置", "Update failed; kept current profile")) to c.warn
                busy -> s.tr("正在更新…", "Updating…") to c.mid
                summary?.pendingUpdate?.requiresConfirmation == true -> s.tr("附加节点变更待确认", "Attached node changes need review") to c.warn
                pending -> s.tr("更新待应用", "Update pending") to c.accent
                hasResourceIssue -> s.tr("部分资源需要处理", "Some resources need attention") to c.warn
                else -> configSubline(summary, isSubscription, s.isEnglish) to c.mid
            }
            Text(line, style = WispType.caption, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            isSubscription && busy -> Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                SmallSpinner(color = c.accent, size = 16.dp)
            }
            isSubscription && failed -> IconTool(WispIcons.Refresh, s.tr("重试更新", "Retry update"), onRefresh)
            isSubscription -> IconTool(WispIcons.Refresh, s.tr("更新订阅", "Refresh subscription"), onRefresh)
            hasResourceIssue -> IconTool(WispIcons.Refresh, s.tr("重试资源", "Retry resources"), onRetryResources)
            else -> Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Chevron() }
        }
    }
}

private fun configSubline(summary: ProfileSummary?, isSubscription: Boolean, en: Boolean = com.wisp.app.ui.AppLang.isEnglish): String {
    if (summary == null) return ""
    val parts = mutableListOf<String>()
    val userinfo = summary.userinfo
    if (isSubscription && userinfo != null) {
        if (userinfo.hasExpire && userinfo.expireEpochSec!! <= System.currentTimeMillis() / 1000L) {
            parts += if (en) "Expired" else "订阅已到期"
        } else if (userinfo.hasQuota && userinfo.exhausted) {
            parts += if (en) "Quota exhausted" else "流量已用尽"
        } else if (userinfo.hasQuota) {
            userinfo.remainingBytes?.let { parts += if (en) "${formatTrafficAmount(it)} left" else "剩余 ${formatTrafficAmount(it)}" }
        }
    }
    val whenText = relativeTime(summary.lastSuccessAt ?: summary.updatedAt, en = en)
    if (parts.isEmpty()) {
        return if (isSubscription) {
            if (en) "Updated $whenText" else "更新于 $whenText"
        } else {
            if (en) "Local  $whenText" else "本地配置  $whenText"
        }
    }
    return "${parts.first()}  $whenText"
}

@Composable
internal fun ErrorPanel(
    title: String,
    hint: String,
    detail: String,
    onDiagnose: (() -> Unit)?,
    dismiss: () -> Unit,
) {
    val c = LocalWispColors.current
    var expanded by remember(title, detail) { mutableStateOf(false) }
    Panel(padding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 10.dp)) {
            val s = com.wisp.app.ui.LocalAppStrings.current
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone = StatusTone.WARN, size = 7.dp)
                Spacer(Modifier.width(9.dp))
                Text(title, style = WispType.bodyStrong, color = c.warn, modifier = Modifier.weight(1f))
                if (onDiagnose != null) RowAction(s.tr("排查原因", "Diagnose"), onDiagnose)
                CloseButton(dismiss)
            }
            if (hint.isNotBlank() && hint != title) {
                Text(hint, style = WispType.label, color = c.mid, modifier = Modifier.padding(end = 8.dp))
            }
            if (detail.isNotBlank()) {
                RowAction(if (expanded) s.tr("收起详情", "Hide Details") else s.tr("查看详情", "Details"), { expanded = !expanded }, color = c.mid)
            }
            if (expanded && detail.isNotBlank()) {
                Text(detail, style = WispType.caption, color = c.mid, modifier = Modifier.padding(end = 8.dp))
            }
        }
    }
}
