package com.wisp.app.feature.routing

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppIdentity
import com.wisp.app.data.AppSettings
import com.wisp.app.feature.connections.AppIconBadge
import com.wisp.app.feature.proxy.AppPolicySheet
import com.wisp.app.feature.proxy.PolicyDirtyPanel
import com.wisp.app.feature.proxy.RulesSection
import com.wisp.app.feature.proxy.ServicesSection
import com.wisp.app.feature.proxy.policyTargetLabel
import com.wisp.app.feature.settings.PerAppSheet
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.RunState
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowIconBadge
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTopIconButton
import com.wisp.app.ui.WispType
import com.wisp.core.compile.PerAppMode
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.Scheme

/**
 * First-class Routing & Policy Workspace (`分流`, Tab 2 in Wisp 2.0):
 * - Elevates Services, Personal Rules, Ad Blocking, External Rule Sets and Per-App Traffic Control
 *   out of the Proxies tab into their own dedicated space.
 */
@Composable
fun RoutingScreen(
    graph: AppGraph,
    config: WispConfig?,
    state: RunState,
    settings: AppSettings,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val nav = LocalRouteNavigator.current
    if (config == null) {
        WispPage(title = s.navRules) {
            Panel(padding = PaddingValues(0.dp)) {
                Text(
                    s.tr("导入配置后可管理服务分流、个人规则与应用策略", "Import a profile to manage services, rules, and app routing"),
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    var segment by rememberSaveable(config.id) { mutableIntStateOf(0) }

    WispPage(
        title = s.navRules,
        actions = {
            WispTopIconButton(
                icon = WispIcons.Search,
                contentDescription = s.tr("网站走向与诊断", "Site route lookup"),
                tint = c.mid,
                onClick = {
                    if (nav != null) {
                        nav.push(AppRoute.SiteDiagnosis(config.id))
                    } else {
                        sheets.open(SheetSpec("site-diag-${config.id}") { ctl ->
                            com.wisp.app.feature.settings.SiteDiagnosisSheet(
                                graph = graph,
                                profileId = config.id,
                                initialHost = "",
                                appPackage = null,
                                controller = ctl,
                            )
                        })
                    }
                },
            )
        },
    ) {
        WispSegment(
            options = listOf(s.tr("服务", "Services"), s.tr("规则", "Rules"), s.tr("应用", "Apps")),
            selectedIndex = segment,
            onSelect = { segment = it },
            modifier = Modifier.padding(bottom = 12.dp),
        )
        when (segment) {
            0 -> ServicesSection(graph, config, config.id, settings, sheets)
            1 -> RulesSection(graph, config, config.id, state, settings, sheets)
            else -> AppsRoutingSection(graph, config, config.id, state, settings, sheets)
        }
    }
}

/**
 * Unified App Traffic Control panel under `分流 → 应用`:
 * - Top card controls global VPN Proxy Scope (`全部应用 / 仅代理所选 / 排除所选`).
 * - Below manages per-app routing exceptions (Android 10+) with real app icons, search, and scope pills.
 */
@Composable
private fun AppsRoutingSection(
    graph: AppGraph,
    config: WispConfig,
    profileId: String,
    state: RunState,
    settings: AppSettings,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val live = state.phase == ConnPhase.CONNECTED && state.runningProfileId == profileId
    val scheme = Scheme.normalize(
        state.appliedPolicy?.scheme?.takeIf { live }
            ?: state.activeScheme.takeIf { live }
            ?: index.profiles.firstOrNull { it.id == profileId }?.scheme,
    )
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val apps = remember(policyState, profileId) { policyState.managedAppPolicies(profileId) }
    val attachedRefs = policyState.policyFor(profileId).attachedNodes

    val scopeLabel = when (settings.perAppMode) {
        PerAppMode.ALL -> s.tr("全部应用", "All Apps")
        PerAppMode.ALLOW -> s.tr("仅代理 ${settings.allowPackages.size} 个", "Allow ${settings.allowPackages.size}")
        PerAppMode.DISALLOW -> s.tr("已排除 ${settings.disallowPackages.size} 个", "Bypass ${settings.disallowPackages.size}")
    }

    if ((state.policyDirty || state.nodeDirty) && live) {
        PolicyDirtyPanel(graph, Modifier.padding(bottom = 10.dp))
    }

    Panel(padding = PaddingValues(0.dp), modifier = Modifier.padding(bottom = 14.dp)) {
        WispRow(
            title = s.tr("VPN 代理范围", "VPN Per-App Scope"),
            value = scopeLabel,
            valueColor = if (settings.perAppMode == PerAppMode.ALL) c.mid else c.accent,
            leading = { RowIconBadge(WispIcons.Shield, tint = c.accent, containerColor = c.focus) },
            onClick = {
                sheets.open(SheetSpec("routing-perapp") { ctl ->
                    PerAppSheet(graph, settings, state.phase == ConnPhase.CONNECTED, ctl)
                })
            },
        )
    }

    if (!supported) {
        Panel(padding = PaddingValues(0.dp)) {
            Text(
                s.tr("按应用指定分流线路需要 Android 10 及以上系统", "Per-app routing rules require Android 10 or higher"),
                style = WispType.label,
                color = c.mid,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }

    val pkgKeys = remember(apps) { apps.keys.sorted() }
    var identities by remember { mutableStateOf<Map<String, AppIdentity>>(emptyMap()) }
    LaunchedEffect(pkgKeys) {
        if (pkgKeys.isNotEmpty()) {
            identities = graph.appLabels.resolveIdentities(pkgKeys)
        }
    }

    var query by rememberSaveable(profileId) { mutableStateOf("") }
    val sortedApps = remember(apps, identities, query) {
        val q = query.trim()
        apps.entries
            .filter { (pkg, _) ->
                if (q.isEmpty()) true
                else {
                    val label = identities[pkg]?.label.orEmpty()
                    pkg.contains(q, ignoreCase = true) || label.contains(q, ignoreCase = true)
                }
            }
            .sortedBy { identities[it.key]?.label?.lowercase() ?: it.key }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupTitle(
            text = if (apps.isEmpty()) s.tr("应用分流例外", "App Routing Exceptions") else s.tr("应用分流例外 ${apps.size}", "App Exceptions (${apps.size})"),
            modifier = Modifier.weight(1f),
            top = 2.dp,
            bottom = 2.dp,
        )
        RowAction(
            text = s.tr("添加例外", "Add"),
            onClick = {
                sheets.open(SheetSpec("app-policy-$profileId") { ctl ->
                    AppPolicySheet(graph, profileId, config, scheme, ctl)
                })
            },
        )
    }

    if (apps.size > 4) {
        WispSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = s.tr("搜索已配置的应用或包名", "Search app or package"),
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }

    if (apps.isEmpty()) {
        Panel(padding = PaddingValues(0.dp)) {
            WispRow(
                title = s.tr("为指定应用单独指定线路", "Assign custom routes per app"),
                titleColor = c.accent,
                chevron = false,
                trailing = {
                    Icon(
                        WispIcons.PlusSmall,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    sheets.open(SheetSpec("app-policy-$profileId") { ctl ->
                        AppPolicySheet(graph, profileId, config, scheme, ctl)
                    })
                },
            )
        }
    } else if (sortedApps.isEmpty()) {
        Panel(padding = PaddingValues(0.dp)) {
            Text(
                s.tr("没有匹配的应用例外", "No matching app exceptions"),
                style = WispType.label,
                color = c.mid,
                modifier = Modifier.padding(16.dp),
            )
        }
    } else {
        Panel(padding = PaddingValues(0.dp)) {
            sortedApps.forEachIndexed { idx, (pkg, target) ->
                if (idx > 0) InsetDivider(62.dp)
                val (_, appScope) = policyState.effectiveAppPolicy(profileId, pkg)
                val id = identities[pkg]
                val label = id?.label ?: pkg
                val targetLabel = policyTargetLabel(
                    config, target, attachedRefs, policyState.customGroups, policyState.proxyChains,
                )
                WispRow(
                    title = label,
                    subtitle = if (label != pkg) pkg else null,
                    value = targetLabel,
                    valueColor = c.accent,
                    leading = { AppIconBadge(icon = id?.icon, size = 34.dp) },
                    trailing = if (appScope != null) {
                        {
                            Spacer(Modifier.width(6.dp))
                            StatusPill(
                                text = if (appScope == PolicyScope.GLOBAL) s.tr("通用", "Global") else s.tr("当前", "Profile"),
                                tone = if (appScope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                            )
                        }
                    } else null,
                    onClick = {
                        sheets.open(SheetSpec("app-policy-$profileId-$pkg") { ctl ->
                            AppPolicySheet(graph, profileId, config, scheme, ctl, initialPkg = pkg)
                        })
                    },
                )
            }
        }
    }
}
