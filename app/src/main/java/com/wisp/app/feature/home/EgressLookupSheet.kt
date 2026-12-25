package com.wisp.app.feature.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.EgressChecker
import com.wisp.app.data.EgressLookupResult
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispType

/**
 * Pure manual on-demand egress IP & geo sheet (v1.4.0).
 * Never polls in the background; runs only when explicitly opened or retried by the user.
 */
@Composable
fun EgressLookupSheet(
    graph: AppGraph,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val selected = graph.controller.activeProxyForDiagnostics()
    val target = remember(attempt) { Triple(state.runningProfileId, state.startedAtMs, selected) }
    val proxy = target.third
    var invalidated by remember(attempt) { mutableStateOf(false) }
    val current = !invalidated && state.runningProfileId == target.first &&
        state.startedAtMs == target.second && proxy == selected
    var response by remember(attempt) { mutableStateOf<EgressLookupResult?>(null) }
    LaunchedEffect(attempt, current) {
        if (!current) {
            // Switching back must neither resurrect an old result nor start a second query.
            invalidated = true
            return@LaunchedEffect
        }
        response = if (proxy == null) EgressLookupResult.Error("当前没有可查询的代理节点") else {
            EgressChecker.lookup(proxy.nodeId) { nodeId, url ->
                graph.nodeProbe.fetch(nodeId, url, timeoutMs = 6_000L, maxBodyBytes = 8192,
                    headers = mapOf("Accept" to "application/json"))
            }
        }
    }
    val result = if (current) response else EgressLookupResult.Error("连接或节点已变化，请重新查询")
    val loading = result == null

    SheetHeader(
        title = "实际出口信息",
        subtitle = proxy?.takeIf { current }?.let { "默认代理 · ${it.name}" } ?: "按需查询代理出口",
        controller = controller,
    )

    when {
        loading -> {
            SheetPanel {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallSpinner(size = 18.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("正在查询当前出口 IP 与归属地…", style = WispType.body, color = c.mid)
                }
            }
        }
        result is EgressLookupResult.Ok -> {
            val info = result.info
            SheetPanel {
                SheetRow(
                    title = "出口 IP",
                    value = info.ip,
                    valueColor = c.accent,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Egress IP", info.ip))
                        Toast.makeText(context, "已复制出口 IP", Toast.LENGTH_SHORT).show()
                    },
                )
                InsetDivider(16.dp)
                SheetRow(title = "归属地区", value = info.locationLabel)
                if (info.isp.isNotBlank()) {
                    InsetDivider(16.dp)
                    SheetRow(title = "运营商 / ASN", value = info.isp)
                }
                InsetDivider(16.dp)
                SheetRow(title = "查询耗时", value = "${info.latencyMs} ms", valueColor = c.success)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RowAction("重新查询", onClick = { attempt++ })
                Spacer(Modifier.weight(1f))
                Text("点击 IP 行可复制", style = WispType.caption, color = c.quiet)
            }
        }
        else -> {
            val msg = (result as? EgressLookupResult.Error)?.message ?: "查询失败"
            SheetPanel {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 7.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(msg, style = WispType.label, color = c.warn, modifier = Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(14.dp))
            PrimaryButton(text = "重新查询", onClick = { attempt++ })
        }
    }
}
