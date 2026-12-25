package com.wisp.app.feature.proxy

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppEntry
import com.wisp.app.data.loadInstalledApps
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.APP_FOLLOW
import com.wisp.core.policy.BundledPolicyData
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// --------------------------------------------------------------------------- ad blocking

/** Global ad-blocking toggle and custom block/allow lists (PRD §3.5 B, v0.8.0 live apply). */
@Composable
fun AdBlockSheet(graph: AppGraph, controller: SheetController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by graph.policyStore.state.collectAsStateWithLifecycle()
    val ad = state.adSettings
    val builtin = remember { BundledPolicyData.data.adDomains.size }
    var blockText by rememberSaveable { mutableStateOf(ad.blockDomains.joinToString("\n")) }
    var allowText by rememberSaveable { mutableStateOf(ad.allowDomains.joinToString("\n")) }
    var busy by remember { mutableStateOf(false) }

    fun parseDomains(text: String): List<String> =
        text.split(Regex("[\\s,，;；]+")).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    SheetHeader(title = "广告拦截", controller = controller)
    SheetPanel {
        ToggleRow(
            title = "广告拦截",
            subtitle = if (builtin > 0) "内置 $builtin 条广告域名" else "内置广告域名数据不可用",
            checked = ad.enabled,
            onChange = { on ->
                scope.launch {
                    val res = graph.controller.policyCoordinator.updateAdSettings(null) { it.copy(enabled = on) }
                    if (!res.ok) Toast.makeText(context, res.message ?: "操作失败", Toast.LENGTH_SHORT).show()
                }
            },
        )
        InsetDivider(16.dp)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            WispTextField(
                value = blockText,
                onValueChange = { blockText = it },
                label = "额外拦截域名",
                placeholder = "每行一个域名，子域名一并拦截",
                singleLine = false,
                minLines = 3,
                maxLines = 6,
            )
            Spacer(Modifier.height(12.dp))
            WispTextField(
                value = allowText,
                onValueChange = { allowText = it },
                label = "放行例外",
                placeholder = "每行一个域名，只跳过广告过滤",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
            )
        }
    }
    PrimaryButton(
        text = "保存名单",
        busy = busy,
        modifier = Modifier.padding(top = 14.dp),
        onClick = {
            busy = true
            scope.launch {
                val allow = parseDomains(allowText)
                val block = parseDomains(blockText)
                val res = graph.controller.policyCoordinator.updateAdSettings(null) {
                    it.copy(allowDomains = allow, blockDomains = block)
                }
                busy = false
                if (res.ok) controller.close()
                else Toast.makeText(context, res.message ?: "保存失败", Toast.LENGTH_SHORT).show()
            }
        },
    )
    SheetHint("放行只跳过广告过滤，不改变分流去向。", top = 4)
}

// --------------------------------------------------------------------------- app policies

private fun appPolicyLabel(config: WispConfig?, raw: String?): String {
    if (raw == null || raw == APP_FOLLOW) return "跟随规则"
    return when {
        raw == "DIRECT" -> "直连"
        raw == "REJECT" -> "拒绝"
        raw == PolicyTargets.PROXY -> "默认代理"
        raw.startsWith("NODE:") -> config?.nodes?.firstOrNull { it.id == raw.removePrefix("NODE:") }?.name ?: "已失效节点"
        raw.startsWith("GROUP:") -> config?.groups?.firstOrNull { it.id == raw.removePrefix("GROUP:") }?.name ?: "已失效策略组"
        else -> raw
    }
}

/**
 * Two-tier per-app policy overrides inside the VPN scope (PRD §3.5 B, §3.9, §3.10):
 * Shows both GLOBAL (cross-profile) and PROFILE-specific exceptions and edits via [PolicyTransactionCoordinator].
 */
@Composable
fun AppPolicySheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig?,
    scheme: String,
    controller: SheetController,
    initialPkg: String = "",
) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.policyStore.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = com.wisp.app.data.AppSettings())
    val effectiveApps = remember(state, profileId) { state.effectiveAppPolicies(profileId) }
    val profileApps = state.profiles[profileId]?.appPolicies.orEmpty()
    val globalApps = state.global.appPolicies

    var query by rememberSaveable { mutableStateOf("") }
    var onlyExceptions by rememberSaveable { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var pickingPkg by rememberSaveable(initialPkg) { mutableStateOf(initialPkg) }
    var chosenScope by rememberSaveable(initialPkg) {
        mutableStateOf(
            if (initialPkg.isNotEmpty()) state.effectiveAppPolicy(profileId, initialPkg).second ?: PolicyScope.GLOBAL
            else PolicyScope.GLOBAL,
        )
    }
    var confirmReset by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
        loading = false
    }

    val customizedKeys = remember(effectiveApps, profileApps, globalApps) {
        effectiveApps.keys + profileApps.keys + globalApps.keys
    }
    val all = remember(apps, customizedKeys) {
        val extra = customizedKeys
            .filter { pkg -> apps.none { it.packageName == pkg } }
            .map { AppEntry(it, it, null) }
        (apps + extra).sortedBy { it.label.lowercase() }
    }
    val shown = remember(all, query, onlyExceptions, effectiveApps) {
        val q = query.trim()
        all.filter { app ->
            (!onlyExceptions || app.packageName in effectiveApps) &&
                (q.isEmpty() || app.label.contains(q, ignoreCase = true) || app.packageName.contains(q, ignoreCase = true))
        }
    }
    val options = remember(config) { policyTargetOptions(config, includeFollow = true, includeReject = false) }
    val hasScopeRestriction = settings.perAppMode != com.wisp.core.compile.PerAppMode.ALL

    fun smartDirect(pkg: String) = scheme == Scheme.SMART && pkg in PolicyEngine.smartDirectApps
    SheetHeader(title = "应用分流", controller = controller)
    if (pickingPkg.isNotEmpty()) {
        val app = all.firstOrNull { it.packageName == pickingPkg }
        val (effRaw, effScope) = state.effectiveAppPolicy(profileId, pickingPkg)
        val current = effRaw ?: APP_FOLLOW
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowAction("返回列表", { if (!busy) { pickingPkg = ""; opError = null } }, enabled = !busy)
            Spacer(Modifier.weight(1f))
            if (effScope == PolicyScope.PROFILE && effRaw != null && PolicyTargets.isGlobalAllowed(effRaw)) {
                RowAction(
                    "设为通用",
                    enabled = !busy,
                    onClick = {
                        busy = true
                        opError = null
                        val pkg = pickingPkg
                        scope.launch {
                            val res = graph.controller.policyCoordinator.promoteAppPolicyToGlobal(profileId, pkg)
                            busy = false
                            if (res.ok) pickingPkg = "" else opError = res.message ?: "操作失败"
                        }
                    },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            com.wisp.app.feature.connections.AppIconBadge(icon = app?.icon, size = 32.dp)
            Spacer(Modifier.width(10.dp))
            Text(app?.label ?: pickingPkg, style = WispType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
            if (busy) SmallSpinner(size = 16.dp)
        }
        WispSegment(
            options = listOf("通用（全部配置）", "仅当前配置"),
            selectedIndex = if (chosenScope == PolicyScope.GLOBAL) 0 else 1,
            onSelect = { chosenScope = if (it == 0) PolicyScope.GLOBAL else PolicyScope.PROFILE },
            modifier = Modifier.padding(bottom = 10.dp),
        )
        SheetPanel {
            options.forEachIndexed { i, option ->
                if (i > 0) InsetDivider(16.dp)
                val profileOnly = option.raw != APP_FOLLOW && !PolicyTargets.isGlobalAllowed(option.raw)
                val sub = when {
                    option.raw == APP_FOLLOW && smartDirect(pickingPkg) -> "智能分流 · 直连"
                    option.raw == APP_FOLLOW -> null
                    profileOnly && chosenScope == PolicyScope.GLOBAL -> listOfNotNull(option.sub, "仅当前配置生效").joinToString(" · ")
                    else -> option.sub
                }
                SheetRow(
                    title = option.label,
                    subtitle = sub,
                    checked = current == option.raw && (effScope == null || effScope == chosenScope || profileOnly),
                    onClick = if (busy) null else ({
                        val raw = option.raw.takeUnless { it == APP_FOLLOW }
                        val targetScope = if (profileOnly) PolicyScope.PROFILE else chosenScope
                        if (raw == effRaw && targetScope == effScope) {
                            pickingPkg = ""
                        } else {
                            busy = true
                            opError = null
                            val pkg = pickingPkg
                            scope.launch {
                                val res = graph.controller.policyCoordinator.setAppPolicy(profileId, pkg, raw, targetScope, config)
                                busy = false
                                if (res.ok) pickingPkg = "" else opError = res.message ?: "保存失败"
                            }
                        }
                    }),
                )
            }
        }
        if (opError != null) {
            Text(opError!!, style = WispType.label, color = c.red, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
        }
        if (hasScopeRestriction) SheetHint("代理范围外的应用不进入 VPN，始终直连。", top = 4)
    } else {
        Column(Modifier.padding(horizontal = 2.dp)) {
            WispSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用名称或包名",
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChip("全部", selected = !onlyExceptions, onClick = { onlyExceptions = false })
                ChoiceChip(
                    "仅例外 · ${effectiveApps.size}",
                    selected = onlyExceptions,
                    onClick = { onlyExceptions = true },
                )
                Spacer(Modifier.weight(1f))
                RowAction(
                    "恢复跟随",
                    { confirmReset = true },
                    enabled = (effectiveApps.isNotEmpty() || profileApps.isNotEmpty() || globalApps.isNotEmpty()) && !busy,
                    busy = busy,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        SheetPanel {
            when {
                loading -> Text(
                    "正在加载已安装应用…",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
                all.isEmpty() -> Text(
                    "无法读取已安装应用列表",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
                shown.isEmpty() -> Text(
                    if (onlyExceptions) "还没有单独指定策略的应用" else "没有匹配的应用",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                )
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    itemsIndexed(shown, key = { _, app -> app.packageName }) { idx, app ->
                        if (idx > 0) InsetDivider(60.dp)
                        val (effRaw, effScope) = state.effectiveAppPolicy(profileId, app.packageName)
                        val valueText = if (smartDirect(app.packageName) && effRaw == null) {
                            "智能直连"
                        } else appPolicyLabel(config, effRaw)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = WispRowMinHeight)
                                .rowPressFeedback(onClick = {
                                    pickingPkg = app.packageName
                                    chosenScope = effScope ?: PolicyScope.GLOBAL
                                    opError = null
                                })
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            com.wisp.app.feature.connections.AppIconBadge(icon = app.icon, size = 32.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                app.label,
                                style = WispType.bodyStrong,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (effScope != null && effRaw != null) {
                                Spacer(Modifier.width(6.dp))
                                StatusPill(
                                    text = if (effScope == PolicyScope.GLOBAL) "通用" else "当前",
                                    tone = if (effScope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                valueText,
                                style = WispType.value,
                                color = if (effRaw != null) c.accent else c.mid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        if (opError != null) {
            Text(opError!!, style = WispType.label, color = c.red, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
        }
        if (hasScopeRestriction) SheetHint("代理范围外的应用不进入 VPN，始终直连。", top = 4)
    }

    if (confirmReset) {
        val count = (profileApps.keys + globalApps.keys).size
        WispAlert(
            title = "恢复全部跟随",
            message = "将清除 $count 个应用的通用及当前配置单独策略，之后按当前分流方案处理。",
            confirmText = "恢复跟随",
            onConfirm = {
                confirmReset = false
                busy = true
                opError = null
                scope.launch {
                    val res = graph.controller.policyCoordinator.resetAllAppPolicies(profileId, includeGlobal = true)
                    busy = false
                    if (!res.ok) opError = res.message ?: "恢复失败"
                }
            },
            onDismiss = { confirmReset = false },
        )
    }
}

/** Searchable installed-app picker used as optional context for rule queries. */
@Composable
fun AppPickerSheet(graph: AppGraph, controller: SheetController, onPick: (AppEntry?) -> Unit) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    var query by rememberSaveable { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
        loading = false
    }
    val shown = remember(apps, query) {
        val q = query.trim()
        if (q.isEmpty()) apps else apps.filter {
            it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
    }
    SheetHeader(title = "指定应用", controller = controller)
    WispSearchField(
        value = query,
        onValueChange = { query = it },
        placeholder = "搜索应用名称或包名",
    )
    Spacer(Modifier.height(10.dp))
    SheetPanel {
        SheetRow(
            title = "不指定应用",
            subtitle = "结果不区分应用",
            onClick = {
                onPick(null)
                controller.close()
            },
        )
        InsetDivider(16.dp)
        when {
            loading -> Text("正在加载…", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
            shown.isEmpty() -> Text("没有匹配的应用", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
            else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(shown, key = { it.packageName }) { app ->
                    InsetDivider(16.dp)
                    SheetRow(
                        title = app.label,
                        subtitle = app.packageName,
                        onClick = {
                            onPick(app)
                            controller.close()
                        },
                    )
                }
            }
        }
    }
}
