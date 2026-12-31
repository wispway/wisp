package com.wisp.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
    val s = LocalAppStrings.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED
    val currentMode = state.activeMode ?: state.mode
    var pauseExpanded by remember { mutableStateOf(false) }

    SheetHeader(title = s.tr("全局路由", "Outbound Mode"), controller = controller)
    SheetPanel {
        ProxyMode.entries.forEachIndexed { i, mode ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = AppLang.proxyModeLabel(mode, s.isEnglish),
                subtitle = if (mode == ProxyMode.DIRECT && state.phase != ConnPhase.DISCONNECTED) s.tr("将断开代理连接", "Disconnects active proxy") else null,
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
                title = s.tr("分流方案", "Routing Scheme"),
                value = AppLang.schemeLabel(current, s.isEnglish),
                trailing = if (auto) {
                    {
                        Spacer(Modifier.width(6.dp))
                        StatusPill(text = s.tr("自动", "Auto"), tone = StatusTone.ACCENT)
                    }
                } else null,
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
                title = state.activeSceneName!!,
                value = if (state.activeSceneOverridden) s.tr("恢复场景", "Restore Scene") else s.tr("自动生效", "Active"),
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
            if (currentMode != ProxyMode.DIRECT) {
                WispRow(
                    title = s.tr("查看实际出口", "Check Egress IP"),
                    value = s.tr("IP 与地区", "IP & Region"),
                    leading = { RowIconBadge(WispIcons.Globe, tint = c.accent, containerColor = c.focus) },
                    onClick = {
                        controller.replace(SheetSpec("egress-lookup") { ctl ->
                            com.wisp.app.feature.home.EgressLookupSheet(graph, ctl)
                        })
                    },
                )
                InsetDivider(56.dp)
            }
            WispRow(
                title = s.tr("暂停代理", "Pause Proxy"),
                leading = { RowIconBadge(WispIcons.Pause, tint = c.warn, containerColor = c.warnBg) },
                chevron = !pauseExpanded,
                onClick = { pauseExpanded = !pauseExpanded },
            )
            if (pauseExpanded) {
                PauseDurations.presets.forEach { (label, durationMs) ->
                    InsetDivider(56.dp)
                    SheetRow(
                        title = s.tr("暂停 $label", "Pause $label"),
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
    val s = LocalAppStrings.current
    SheetHeader(
        title = s.tr("分流方案", "Routing Scheme"),
        controller = controller,
    )
    SheetPanel {
        val entries = listOf(
            Scheme.SMART to s.tr("国内直连，其余代理", "Direct for CN & LAN, proxy the rest"),
            Scheme.ORIGINAL to s.tr("沿用配置自带规则", "Follow rules bundled in the profile"),
            Scheme.PROXY_ONLY to s.tr("仅指定流量走代理", "Proxy only traffic matched by rules"),
        )
        entries.forEachIndexed { i, (value, desc) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = AppLang.schemeLabel(value, s.isEnglish),
                subtitle = desc,
                checked = value == current,
                onClick = { onSelect(value) },
            )
        }
    }
}
