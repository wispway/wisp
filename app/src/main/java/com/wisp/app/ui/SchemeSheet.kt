package com.wisp.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.label
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.Scheme

@Composable
fun RoutingSheet(graph: AppGraph, profileId: String, controller: SheetController) {
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED
    SheetHeader(title = "全局路由", controller = controller)
    SheetPanel {
        ProxyMode.entries.forEachIndexed { i, mode ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = mode.label(),
                subtitle = if (mode == ProxyMode.DIRECT && state.phase != ConnPhase.DISCONNECTED) "将断开 VPN" else null,
                checked = state.mode == mode,
                onClick = {
                    controller.close()
                    if (mode != state.mode) graph.controller.setMode(mode)
                },
            )
        }
        if (state.mode == ProxyMode.RULE && index.currentId == profileId) {
            val saved = index.profiles.firstOrNull { it.id == profileId }?.scheme
            val current = Scheme.normalize(state.appliedPolicy?.scheme?.takeIf { live } ?: saved)
            val auto = live && state.recovery.appliedOverrideScheme != null
            RowDivider(Modifier.padding(horizontal = 20.dp))
            WispRow(
                title = "分流方案",
                value = Scheme.label(current) + if (auto) " · 自动" else "",
                onClick = {
                    controller.replace(SheetSpec("home-scheme") { ctl ->
                        SchemeSheet(current, reload = live, onSelect = { chosen ->
                            ctl.close()
                            graph.controller.setScheme(profileId, chosen)
                        }, controller = ctl)
                    })
                },
            )
        }
    }
}

/** Rule-mode scheme chooser shared by home and proxy pages: exactly three schemes. */
@Composable
fun SchemeSheet(current: String, reload: Boolean, onSelect: (String) -> Unit, controller: SheetController) {
    SheetHeader(
        title = "规则分流", controller = controller,
        subtitle = if (reload) "切换将重新加载规则，现有连接可能中断" else null,
    )
    SheetPanel {
        val entries = listOf(
            Scheme.SMART to "本地网络和国内目标直连，其余走默认代理",
            Scheme.ORIGINAL to "按订阅自带规则和兜底决定",
            Scheme.PROXY_ONLY to "只代理规则指定的流量，其余直连",
        )
        entries.forEachIndexed { i, (value, desc) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = Scheme.label(value),
                subtitle = desc,
                checked = value == current,
                onClick = { onSelect(value) },
            )
        }
    }
}
