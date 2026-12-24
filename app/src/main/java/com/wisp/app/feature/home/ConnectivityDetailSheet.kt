package com.wisp.app.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AddressCheckState
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IssueRow
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType
import com.wisp.app.ui.addressCheckLabel
import com.wisp.app.ui.nodeProtocolLabel

/**
 * Grouped-by-source connectivity detail sheet (PRD §3.7 A).
 * Subscription address reachability is shown separately from node latency, never mixing them into
 * one count and never displaying full subscription URLs or credentials.
 */
@Composable
fun ConnectivityDetailSheet(graph: AppGraph, controller: SheetController) {
    val c = LocalWispColors.current
    val ui by graph.connectivityTester.ui.collectAsStateWithLifecycle()
    val summary = ui.summary
    val failedAddresses = ui.addresses.values.count { it is AddressCheckState.Failed }
    val hasAnyRetryable = summary.hasFailures || failedAddresses > 0

    SheetHeader(
        title = "连通性测试",
        subtitle = when {
            ui.running -> "正在测试 ${summary.completed}/${summary.total} 个节点"
            summary.total == 0 -> "尚未导入含节点的来源"
            summary.testedAny -> "${summary.ok}/${summary.total} 可用 · 共 ${ui.catalog.sources.size} 个来源"
            else -> "${summary.total} 个节点 · ${ui.catalog.sources.size} 个来源"
        },
        controller = controller,
    )

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ui.running) {
                RowAction("取消", onClick = { graph.connectivityTester.cancel() })
            } else {
                RowAction(
                    "重试失败",
                    onClick = { graph.connectivityTester.retryFailed() },
                    enabled = hasAnyRetryable,
                )
                Spacer(Modifier.width(22.dp))
                RowAction("再测全部", onClick = { graph.connectivityTester.testAll() })
            }
            Spacer(Modifier.weight(1f))
            if (ui.lastRunCancelled && !ui.running) {
                Text("已取消", style = WispType.caption, color = c.mid)
            }
        }
        ui.probeError?.let { err ->
            RowDivider(Modifier.padding(horizontal = 20.dp))
            IssueRow(
                text = err,
                actionLabel = "重试",
                onAction = { graph.connectivityTester.testAll() },
                busy = ui.running,
            )
        }
    }

    if (ui.catalog.sources.isEmpty()) {
        SheetRow(title = "暂无来源", subtitle = "在配置页导入订阅、分享链接或本地文件后即可测试")
        return
    }

    ui.catalog.sources.forEach { src ->
        GroupTitle(src.profileName + if (src.entries.size == 1) " · 单节点" else "", Modifier.padding(start = 0.dp, top = 14.dp))
        Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 4.dp)) {
            if (src.isSubscription) {
                val addr = ui.addresses[src.profileId]
                val reason = (addr as? AddressCheckState.Failed)?.reason
                WispRow(
                    title = "订阅地址",
                    subtitle = if (!reason.isNullOrBlank()) reason else src.urlHost,
                    value = addressCheckLabel(addr),
                    valueColor = when (addr) {
                        is AddressCheckState.Failed -> c.warn
                        is AddressCheckState.Reachable -> c.ink
                        is AddressCheckState.Checking -> c.accent
                        else -> c.mid
                    },
                    chevron = false,
                )
                if (src.entries.isNotEmpty()) RowDivider(Modifier.padding(horizontal = 20.dp))
            }
            if (src.entries.isEmpty()) {
                Text(
                    "该来源暂无节点",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            src.entries.forEachIndexed { i, entry ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            entry.node.name,
                            style = WispType.bodyStrong,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            nodeProtocolLabel(entry.node),
                            style = WispType.caption,
                            color = c.mid,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    LatencySlot(
                        state = ui.stateFor(src.profileId, entry.node),
                        onTest = { graph.connectivityTester.testNode(src.profileId, entry.node.id) },
                    )
                }
            }
        }
    }
}
