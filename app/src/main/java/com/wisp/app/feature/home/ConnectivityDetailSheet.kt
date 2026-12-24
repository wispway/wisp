package com.wisp.app.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.LatencySlot
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispType
import com.wisp.app.ui.addressCheckLabel
import com.wisp.app.ui.connectivityRowDisplay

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
    val display = connectivityRowDisplay(ui)
    val failed = summary.hasFailures || ui.addresses.values.any { it is AddressCheckState.Failed }
    val sources = ui.catalog.sources
    SheetHeader(title = "连通性测试", controller = controller)
    if (sources.isEmpty() && !ui.running && ui.probeError == null) {
        Text("暂无节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(8.dp))
        return
    }

    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            ui.probeError ?: display.text ?: "${summary.total} 个节点",
            style = WispType.value,
            color = if (ui.probeError != null) c.warn else c.mid,
            modifier = Modifier.weight(1f),
        )
        if (ui.running) {
            RowAction("取消", onClick = { graph.connectivityTester.cancel() })
        } else {
            if (failed) {
                RowAction("重试失败项", onClick = { graph.connectivityTester.retryFailed() })
                Spacer(Modifier.width(16.dp))
            }
            IconTool(WispIcons.Gauge, "测试全部节点", onClick = { graph.connectivityTester.testAll() })
        }
    }
    // Only the results scroll. Cancelling a long run never requires scrolling back to the top.
    LazyColumn(Modifier.fillMaxWidth()) {
        sources.forEach { src ->
            val sourceKey = "${src.profileId.length}:${src.profileId}"
            item(key = "source:$sourceKey", contentType = "source") {
                Text(
                    src.profileName, style = WispType.groupLabel, color = c.mid,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 6.dp),
                )
            }
            if (src.isSubscription) {
                item(key = "url:$sourceKey", contentType = "address") {
                    val addr = ui.addresses[src.profileId]
                    WispRow(
                        title = "订阅地址",
                        subtitle = (addr as? AddressCheckState.Failed)?.reason,
                        value = addressCheckLabel(addr),
                        valueColor = when (addr) {
                            is AddressCheckState.Failed -> c.warn
                            is AddressCheckState.Checking -> c.accent
                            else -> c.mid
                        },
                        chevron = false,
                        modifier = Modifier.background(c.panel, groupShape(first = true, last = src.entries.isEmpty())),
                    )
                }
            }
            if (src.entries.isEmpty()) {
                item(key = "empty:$sourceKey", contentType = "empty") {
                    Text("暂无节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(12.dp))
                }
            }
            itemsIndexed(
                items = src.entries,
                key = { _, entry -> "node:$sourceKey:${entry.key.nodeId}" },
                contentType = { _, _ -> "node" },
            ) { index, entry ->
                val first = index == 0 && !src.isSubscription
                Column(Modifier.fillMaxWidth().background(c.panel, groupShape(first, index == src.entries.lastIndex))) {
                    if (!first) RowDivider(Modifier.padding(horizontal = 18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 18.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            entry.node.name, style = WispType.body, color = c.ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(vertical = 7.dp),
                        )
                        LatencySlot(
                            state = ui.results[entry.key], enabled = !ui.running,
                            onTest = { graph.connectivityTester.testNode(src.profileId, entry.node.id) },
                        )
                    }
                }
            }
        }
    }
}

private fun groupShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) 18.dp else 0.dp
    val bottom = if (last) 18.dp else 0.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}
