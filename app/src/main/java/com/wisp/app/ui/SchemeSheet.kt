package com.wisp.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.PauseDurations
import com.wisp.app.service.label
import com.wisp.core.compile.ProxyMode
import com.wisp.core.policy.Scheme

@Composable
fun RoutingSheet(graph: AppGraph, profileId: String, controller: SheetController) {
    val c = LocalWispColors.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED
    val currentMode = state.activeMode ?: state.mode
    var pauseExpanded by remember { mutableStateOf(false) }

    SheetHeader(title = "全局路由", controller = controller)
    SheetPanel {
        ProxyMode.entries.forEachIndexed { i, mode ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = mode.label(),
                subtitle = if (mode == ProxyMode.DIRECT && state.phase != ConnPhase.DISCONNECTED) "将断开代理连接" else null,
                checked = currentMode == mode,
                onClick = {
                    controller.close()
                    if (mode != currentMode) graph.controller.setMode(mode)
                },
            )
        }
        if (currentMode == ProxyMode.RULE && index.currentId == profileId) {
            val saved = index.profiles.firstOrNull { it.id == profileId }?.scheme
            val current = Scheme.normalize(state.appliedPolicy?.scheme?.takeIf { live } ?: saved)
            val auto = live && !state.activeSceneOverridden && (state.recovery.appliedOverrideScheme != null || state.activeSceneId != null)
            InsetDivider(16.dp)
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
        if (live && state.activeSceneName != null) {
            InsetDivider(16.dp)
            SheetRow(
                title = "网络场景 · ${state.activeSceneName}",
                subtitle = if (state.activeSceneOverridden) "已手动临时覆盖，离开该网络后自动恢复" else "当前按场景自动运行",
                value = if (state.activeSceneOverridden) "立即恢复" else "生效中",
                valueColor = if (state.activeSceneOverridden) c.accent else c.success,
                onClick = if (state.activeSceneOverridden) ({
                    controller.close()
                    graph.controller.restoreActiveScene()
                }) else null,
            )
        }
    }

    if (live) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            WispRow(
                title = "查看实际出口",
                value = "IP 与地区",
                leading = { RowIconBadge(WispIcons.Globe, tint = c.accent, containerColor = c.focus) },
                onClick = {
                    val activeLabel = state.groups.firstOrNull()?.selected?.takeIf { it.isNotBlank() }
                    controller.replace(SheetSpec("egress-lookup") { ctl ->
                        com.wisp.app.feature.home.EgressLookupSheet(
                            activeNodeLabel = state.runningProfileName ?: activeLabel,
                            controller = ctl,
                        )
                    })
                },
            )
            InsetDivider(56.dp)
            WispRow(
                title = "暂停代理",
                value = if (pauseExpanded) null else "定时自动恢复",
                leading = { RowIconBadge(WispIcons.Pause, tint = c.warn, containerColor = c.warnBg) },
                chevron = !pauseExpanded,
                onClick = { pauseExpanded = !pauseExpanded },
            )
            if (pauseExpanded) {
                PauseDurations.presets.forEach { (label, durationMs) ->
                    InsetDivider(56.dp)
                    SheetRow(
                        title = "暂停 $label",
                        subtitle = "$label 后自动恢复连接",
                        onClick = {
                            controller.close()
                            graph.controller.pauseConnection(durationMs)
                        },
                    )
                }
            }
        }
    }
}

/** Rule-mode scheme chooser shared by home and proxy pages: exactly three schemes. */
@Composable
fun SchemeSheet(current: String, reload: Boolean, onSelect: (String) -> Unit, controller: SheetController) {
    SheetHeader(
        title = "分流方案",
        controller = controller,
        subtitle = if (reload) "切换会重新加载连接" else null,
    )
    SheetPanel {
        val entries = listOf(
            Scheme.SMART to "局域网与国内直连，其余代理",
            Scheme.ORIGINAL to "沿用配置自带规则",
            Scheme.PROXY_ONLY to "仅指定流量走代理，其余直连",
        )
        entries.forEachIndexed { i, (value, desc) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = Scheme.label(value),
                subtitle = desc,
                checked = value == current,
                onClick = { onSelect(value) },
            )
        }
    }
}
