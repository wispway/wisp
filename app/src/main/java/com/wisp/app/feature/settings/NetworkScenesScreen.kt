package com.wisp.app.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppEntry
import com.wisp.app.data.AppSettings
import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneResolver
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.loadInstalledApps
import com.wisp.app.data.nodeParamHash
import com.wisp.app.feature.connections.AppIconBadge
import com.wisp.app.service.RunState
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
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
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispPage
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings -> 网络场景 (v1.3.0):
 * Configure once, run automatically across Home Wi-Fi, Office Wi-Fi, Any Wi-Fi, Cellular, and Other networks.
 * Supports manual temporary override, automatic restore on network leave, and safe fallback on missing nodes.
 */
@Composable
fun NetworkScenesScreen(
    graph: AppGraph,
    state: RunState,
    sheets: SheetController,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sceneState by graph.networkSceneStore.state.collectAsStateWithLifecycle()
    val config by graph.repository.currentConfig.collectAsStateWithLifecycle()

    var hasLocation by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var netSnapshot by remember(state.recovery.networkLabel, hasLocation) {
        mutableStateOf(runCatching { graph.networkEnv.current() }.getOrNull())
    }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        hasLocation = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true
        netSnapshot = runCatching { graph.networkEnv.current() }.getOrNull()
        graph.controller.recoveryCoordinator?.notifyNetworkOrPermissionChanged()
    }
    val matchedScene = remember(sceneState, netSnapshot) {
        NetworkSceneResolver.match(sceneState, netSnapshot)
    }

    fun openEditor(existing: NetworkScene? = null, presetTrigger: SceneTrigger = SceneTrigger.WIFI_SSID, presetName: String = "") {
        sheets.open(SheetSpec("scene-editor-${existing?.id ?: System.nanoTime()}") { ctl ->
            NetworkSceneEditorSheet(
                graph = graph,
                config = config,
                currentSsid = netSnapshot?.ssid,
                initial = existing ?: NetworkScene(
                    name = presetName,
                    trigger = presetTrigger,
                    ssid = if (presetTrigger == SceneTrigger.WIFI_SSID) netSnapshot?.ssid else null,
                    scheme = Scheme.SMART,
                ),
                isNew = existing == null,
                controller = ctl,
            )
        })
    }

    val s = com.wisp.app.ui.LocalAppStrings.current
    WispPage(
        title = s.networkScenes,
        onBack = onBack,
        actions = {
            IconTool(WispIcons.Plus, s.tr("新建场景", "New Scene"), onClick = { openEditor() })
        },
    ) {
        // Master toggle + live current network status
        Panel(padding = PaddingValues(0.dp)) {
            ToggleRow(
                title = s.tr("启用网络场景自动化", "Enable Network Scene Automation"),
                checked = sceneState.enabled,
                onChange = { on ->
                    scope.launch { graph.networkSceneStore.setEnabled(on) }
                },
            )
            InsetDivider(16.dp)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val netLabel = netSnapshot?.let { snap ->
                    when {
                        !snap.connected -> s.tr("当前无可用网络", "No active network")
                        snap.ssid != null -> s.tr("当前 Wi-Fi  ${snap.ssid}", "Wi-Fi · ${snap.ssid}")
                        else -> s.tr("当前网络 · ${snap.label}", "Network · ${snap.label}")
                    }
                } ?: s.tr("当前网络未知", "Unknown network")
                StatusDot(
                    tone = when {
                        state.activeSceneOverridden -> StatusTone.WARN
                        matchedScene != null && sceneState.enabled -> StatusTone.SUCCESS
                        else -> StatusTone.NEUTRAL
                    },
                    size = 7.dp,
                )
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(netLabel, style = WispType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    val statusSub = when {
                        !sceneState.enabled -> s.tr("未启用自动化，沿用默认配置", "Automation off; using default profile")
                        state.activeSceneOverridden && state.activeSceneName != null -> s.tr("已手动临时覆盖「${state.activeSceneName}」，离开网络后自动恢复", "Temporarily overridden \"${state.activeSceneName}\"; resumes on network switch")
                        matchedScene != null -> s.tr("已匹配场景「${matchedScene.name}」", "Matched scene \"${matchedScene.name}\"")
                        else -> s.tr("未匹配场景，沿用默认配置", "No matching scene; using default profile")
                    }
                    Text(statusSub, style = WispType.caption, color = c.mid, maxLines = 2)
                }
                if (state.activeSceneOverridden) {
                    Spacer(Modifier.width(8.dp))
                    RowAction(s.tr("恢复场景", "Restore"), onClick = { graph.controller.restoreActiveScene() })
                }
            }
        }

        // Honest Android Wi-Fi SSID permission notice (only when SSID scenes exist or user hasn't granted permission)
        val needsSsidPerm = !hasLocation && sceneState.scenes.any { it.trigger == SceneTrigger.WIFI_SSID }
        if (needsSsidPerm) {
            Spacer(Modifier.height(10.dp))
            Panel(padding = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(tone = StatusTone.WARN, size = 7.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(
                        s.tr("识别指定 Wi-Fi 名称需要位置权限，未授权时将回退到「任意 Wi-Fi」或默认设置", "Location permission is required to read Wi-Fi SSID; falls back to Any Wi-Fi or default without it"),
                        style = WispType.caption,
                        color = c.mid,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    RowAction(s.tr("去授权", "Grant"), onClick = { locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) })
                }
            }
        }

        // Quick preset chips for common daily scenes
        GroupTitle(s.tr("快速添加常用场景", "Quick Presets"), top = 16.dp, bottom = 8.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(s.tr("家庭 Wi-Fi", "Home Wi-Fi"), selected = false, onClick = { openEditor(presetTrigger = SceneTrigger.WIFI_SSID, presetName = s.tr("家庭 Wi-Fi", "Home Wi-Fi")) })
            ChoiceChip(s.tr("公司 Wi-Fi", "Office Wi-Fi"), selected = false, onClick = { openEditor(presetTrigger = SceneTrigger.WIFI_SSID, presetName = s.tr("公司 Wi-Fi", "Office Wi-Fi")) })
            ChoiceChip("移动数据", selected = false, onClick = { openEditor(presetTrigger = SceneTrigger.CELLULAR, presetName = "移动数据") })
        }

        // Configured scenes list
        GroupTitle("已配置场景 · ${sceneState.scenes.size}", top = 16.dp, bottom = 8.dp)
        Panel(padding = PaddingValues(0.dp)) {
            if (sceneState.scenes.isEmpty()) {
                WispEmptyRow("尚未配置网络场景，可从上方快速添加或点右上角新建")
            } else {
                sceneState.scenes.forEachIndexed { idx, scene ->
                    if (idx > 0) InsetDivider(16.dp)
                    val isMatched = state.activeSceneId == scene.id
                    SceneItemRow(
                        scene = scene,
                        config = config,
                        active = isMatched,
                        overridden = isMatched && state.activeSceneOverridden,
                        onToggle = { on -> scope.launch { graph.networkSceneStore.toggleScene(scene.id, on) } },
                        onClick = { openEditor(existing = scene) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SceneItemRow(
    scene: NetworkScene,
    config: WispConfig?,
    active: Boolean,
    overridden: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val summary = remember(scene, config) { sceneActionSummary(scene, config) }
    WispRow(
        title = scene.name.ifBlank { scene.triggerSummary() },
        subtitle = "${scene.triggerSummary()} · $summary",
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (active) {
                    StatusPill(
                        text = if (overridden) "已覆盖" else "生效中",
                        tone = if (overridden) StatusTone.WARN else StatusTone.SUCCESS,
                    )
                }
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.padding(2.dp),
                ) {
                    WispToggle(
                        checked = scene.enabled,
                        modifier = Modifier.rowPressFeedback(
                            onClick = { onToggle(!scene.enabled) },
                            role = androidx.compose.ui.semantics.Role.Switch,
                            stateDescription = if (scene.enabled) "已开启" else "已关闭",
                        ),
                    )
                }
            }
        },
        onClick = onClick,
    )
}

private fun sceneActionSummary(scene: NetworkScene, config: WispConfig?): String {
    val parts = mutableListOf<String>()
    scene.scheme?.let { parts += Scheme.label(it) }
    when (scene.mode) {
        AppSettings.MODE_RULE -> parts += "规则模式"
        AppSettings.MODE_GLOBAL -> parts += "全局模式"
    }
    scene.targetOutbound?.let { raw ->
        val label = when {
            scene.targetProfileId != null && scene.targetProfileId != config?.id -> scene.targetLabel
            raw.startsWith("NODE:") -> config?.nodes?.firstOrNull { it.id == raw.removePrefix("NODE:") }?.name
            raw.startsWith("GROUP:") -> config?.groups?.firstOrNull { it.id == raw.removePrefix("GROUP:") }?.name
            else -> null
        } ?: scene.targetLabel ?: "指定线路"
        parts += label
    }
    if (scene.appOverrides.isNotEmpty()) parts += "${scene.appOverrides.size} 个应用例外"
    if (scene.allowLan == true) parts += "局域网共享开"
    else if (scene.allowLan == false) parts += "局域网共享关"
    return if (parts.isEmpty()) "沿用默认设置" else parts.joinToString(" · ")
}

@Composable
private fun NetworkSceneEditorSheet(
    graph: AppGraph,
    config: WispConfig?,
    currentSsid: String?,
    initial: NetworkScene,
    isNew: Boolean,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial.name) }
    var trigger by remember { mutableStateOf(initial.trigger) }
    var ssid by remember { mutableStateOf(initial.ssid.orEmpty()) }
    var scheme by remember { mutableStateOf(initial.scheme) }
    var mode by remember { mutableStateOf(initial.mode) }
    var targetOutbound by remember { mutableStateOf(initial.targetOutbound) }
    var targetProfileId by remember { mutableStateOf(initial.targetProfileId) }
    var targetHash by remember { mutableStateOf(initial.targetNodeParamHash) }
    var targetLabel by remember { mutableStateOf(initial.targetLabel) }
    var appOverrides by remember { mutableStateOf(initial.appOverrides) }
    var allowLan by remember { mutableStateOf(initial.allowLan) }
    var pickingOutbound by remember { mutableStateOf(false) }
    var pickingApp by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }

    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val attachedRefs = remember(config?.id, policyState) {
        config?.id?.let { policyState.policyFor(it).attachedNodes }.orEmpty()
    }

    if (pickingApp) {
        SceneAppOverridePicker(
            existing = appOverrides,
            attachedRefs = attachedRefs,
            customGroups = policyState.customGroups.filter { it.enabled },
            proxyChains = policyState.proxyChains.filter { it.enabled },
            onAdd = { pkg, target ->
                appOverrides = appOverrides + (pkg to target)
                pickingApp = false
            },
            onCancel = { pickingApp = false },
        )
        return
    }

    SheetHeader(title = if (isNew) "新建网络场景" else "编辑网络场景", controller = controller)

    WispTextField(
        value = name,
        onValueChange = { name = it },
        label = "场景名称",
        placeholder = "例如：家庭 Wi-Fi、公司网络",
    )
    Spacer(Modifier.height(12.dp))

    GroupTitle("触发条件", horizontal = 4.dp, top = 0.dp, bottom = 6.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip("指定 Wi-Fi", trigger == SceneTrigger.WIFI_SSID, onClick = { trigger = SceneTrigger.WIFI_SSID })
        ChoiceChip("任意 Wi-Fi", trigger == SceneTrigger.ANY_WIFI, onClick = { trigger = SceneTrigger.ANY_WIFI })
        ChoiceChip("移动数据", trigger == SceneTrigger.CELLULAR, onClick = { trigger = SceneTrigger.CELLULAR })
        ChoiceChip("其他", trigger == SceneTrigger.OTHER, onClick = { trigger = SceneTrigger.OTHER })
    }

    if (trigger == SceneTrigger.WIFI_SSID) {
        Spacer(Modifier.height(10.dp))
        WispTextField(
            value = ssid,
            onValueChange = { ssid = it },
            label = "Wi-Fi 名称",
            placeholder = "输入完整 Wi-Fi 名称",
        )
        if (!currentSsid.isNullOrBlank() && ssid != currentSsid) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                RowAction("填入当前 $currentSsid", onClick = {
                    ssid = currentSsid
                    if (name.isBlank()) name = currentSsid
                })
            }
        }
    }

    GroupTitle("自动执行动作", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
    SheetPanel {
        // Scheme
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("分流方案", style = WispType.caption, color = c.mid)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("沿用默认", scheme == null, onClick = { scheme = null })
                ChoiceChip("智能分流", scheme == Scheme.SMART, onClick = { scheme = Scheme.SMART })
                ChoiceChip("原配置", scheme == Scheme.ORIGINAL, onClick = { scheme = Scheme.ORIGINAL })
            }
        }
        InsetDivider(16.dp)
        // Mode
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("路由模式", style = WispType.caption, color = c.mid)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("沿用当前", mode == null, onClick = { mode = null })
                ChoiceChip("规则模式", mode == AppSettings.MODE_RULE, onClick = { mode = AppSettings.MODE_RULE })
                ChoiceChip("全局模式", mode == AppSettings.MODE_GLOBAL, onClick = { mode = AppSettings.MODE_GLOBAL })
            }
        }
        InsetDivider(16.dp)
        // LAN Share scene override
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("局域网共享", style = WispType.caption, color = c.mid)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("沿用全局", allowLan == null, onClick = { allowLan = null })
                ChoiceChip("开启", allowLan == true, onClick = { allowLan = true })
                ChoiceChip("关闭", allowLan == false, onClick = { allowLan = false })
            }
        }
        InsetDivider(16.dp)
        // Preferred node / policy group
        val resolvedLabel = remember(targetOutbound, targetLabel, targetProfileId, config) {
            when {
                targetOutbound == null -> "沿用默认代理"
                targetProfileId != null && targetProfileId != config?.id -> targetLabel ?: "其他配置的线路"
                targetOutbound!!.startsWith("NODE:") -> config?.nodes?.firstOrNull { it.id == targetOutbound!!.removePrefix("NODE:") }?.name ?: targetLabel ?: "已选节点"
                targetOutbound!!.startsWith("GROUP:") -> config?.groups?.firstOrNull { it.id == targetOutbound!!.removePrefix("GROUP:") }?.name ?: targetLabel ?: "已选策略组"
                else -> targetLabel ?: "沿用默认代理"
            }
        }
        SheetRow(
            title = "默认代理线路",
            value = resolvedLabel,
            onClick = if (config != null) ({ pickingOutbound = !pickingOutbound }) else null,
        )
        if (pickingOutbound && config != null) {
            InsetDivider(16.dp)
            SheetRow(title = "沿用默认代理", checked = targetOutbound == null, onClick = {
                targetOutbound = null; targetProfileId = null; targetHash = null; targetLabel = null; pickingOutbound = false
            })
            val reachable = remember(config) { NetworkSceneResolver.selectablePaths(config) }
            config.groups.filter { it.id in reachable }.forEach { g ->
                InsetDivider(16.dp)
                val raw = "GROUP:${g.id}"
                SheetRow(title = g.name, subtitle = "策略组", checked = targetOutbound == raw && (targetProfileId == null || targetProfileId == config.id), onClick = {
                    targetOutbound = raw; targetProfileId = config.id; targetHash = null; targetLabel = g.name; pickingOutbound = false
                })
            }
            val nodes = remember(config) { config.nodes.filter { it.id in reachable } }
            var limit by remember(config) { mutableStateOf(24) }
            nodes.take(limit).forEach { n ->
                InsetDivider(16.dp)
                val raw = "NODE:${n.id}"
                SheetRow(title = n.name, subtitle = n.type.uppercase(), checked = targetOutbound == raw && (targetProfileId == null || targetProfileId == config.id), onClick = {
                    targetOutbound = raw; targetProfileId = config.id; targetHash = nodeParamHash(n); targetLabel = n.name; pickingOutbound = false
                })
            }
            if (nodes.size > limit) {
                InsetDivider(16.dp)
                SheetRow(title = "显示更多节点", onClick = { limit += 24 })
            }
        }
    }

    // Per-scene app overrides (e.g. Company Wi-Fi -> UU Remote DIRECT)
    GroupTitle("场景应用例外 ${appOverrides.size}", horizontal = 4.dp, top = 14.dp, bottom = 6.dp)
    SheetPanel {
        if (appOverrides.isEmpty()) {
            SheetRow(title = "添加场景应用直连 / 代理", value = "添加", valueColor = c.accent, onClick = { pickingApp = true })
        } else {
            appOverrides.entries.forEachIndexed { idx, (pkg, tgt) ->
                if (idx > 0) InsetDivider(16.dp)
                val lbl = when {
                    tgt == Targets.DIRECT -> "直连"
                    tgt == PolicyTargets.PROXY -> "代理"
                    PolicyTargets.isCustomGroup(tgt) -> {
                        val gid = tgt.removePrefix("GROUP:")
                        policyState.customGroups.firstOrNull { it.id == gid }?.name ?: tgt
                    }
                    PolicyTargets.isChain(tgt) -> {
                        val cid = tgt.removePrefix("CHAIN:")
                        policyState.proxyChains.firstOrNull { it.id == cid }?.name ?: tgt
                    }
                    else -> {
                        val extTag = tgt.removePrefix("NODE:")
                        attachedRefs.firstOrNull { it.outboundTag == extTag }?.let { r ->
                            r.cachedNodeName.ifBlank { r.sourceNodeId }
                        } ?: tgt
                    }
                }
                SheetRow(
                    title = pkg,
                    value = "$lbl · 移除",
                    valueColor = c.mid,
                    onClick = { appOverrides = appOverrides - pkg },
                )
            }
            InsetDivider(16.dp)
            SheetRow(title = "继续添加应用例外", value = "添加", valueColor = c.accent, onClick = { pickingApp = true })
        }
    }

    Spacer(Modifier.height(16.dp))
    val canSave = trigger != SceneTrigger.WIFI_SSID || ssid.trim().isNotEmpty()
    if (saveError) Text("未能保存场景，请重试", style = WispType.caption, color = c.red)
    PrimaryButton(
        text = if (isNew) "保存场景" else "更新场景",
        enabled = canSave && !saving,
        onClick = {
            if (saving) return@PrimaryButton
            saving = true
            scope.launch {
                val saved = graph.networkSceneStore.upsert(
                    initial.copy(
                        name = name.trim(),
                        trigger = trigger,
                        ssid = if (trigger == SceneTrigger.WIFI_SSID) ssid.trim() else null,
                        scheme = scheme,
                        mode = mode,
                        targetOutbound = targetOutbound,
                        targetProfileId = targetProfileId,
                        targetNodeParamHash = targetHash,
                        targetLabel = targetLabel,
                        appOverrides = appOverrides,
                        allowLan = allowLan,
                    ),
                    enableOnSave = isNew,
                )
                saving = false
                saveError = !saved
                if (saved) controller.close()
            }
        },
    )
    if (!isNew) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
            RowAction("删除此场景", color = c.red, onClick = { confirmDelete = true })
        }
    }
    if (confirmDelete) {
        WispAlert(
            title = "删除网络场景",
            message = "删除「${initial.name.ifBlank { initial.triggerSummary() }}」后，离开或进入该网络将沿用默认设置",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    saveError = !graph.networkSceneStore.delete(initial.id)
                    if (!saveError) controller.close()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun SceneAppOverridePicker(
    existing: Map<String, String>,
    attachedRefs: List<com.wisp.core.policy.AttachedNodeRef> = emptyList(),
    customGroups: List<com.wisp.core.policy.CustomGroupDef> = emptyList(),
    proxyChains: List<com.wisp.core.policy.ProxyChainDef> = emptyList(),
    onAdd: (String, String) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalWispColors.current
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(Targets.DIRECT) }
    var apps by remember { mutableStateOf<List<AppEntry>?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) { loadInstalledApps(context) }
    }

    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("选择场景应用", style = WispType.sheetTitle, color = c.ink, modifier = Modifier.weight(1f))
        RowAction("返回", onClick = onCancel)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChoiceChip("在该场景直连", target == Targets.DIRECT, onClick = { target = Targets.DIRECT })
        ChoiceChip("在该场景代理", target == PolicyTargets.PROXY, onClick = { target = PolicyTargets.PROXY })
        proxyChains.forEach { ch ->
            val raw = PolicyTargets.chain(ch.id)
            ChoiceChip(
                text = ch.name,
                selected = target == raw,
                onClick = { target = raw },
            )
        }
        customGroups.forEach { cg ->
            val raw = PolicyTargets.group(cg.id)
            ChoiceChip(
                text = cg.name,
                selected = target == raw,
                onClick = { target = raw },
            )
        }
        attachedRefs.forEach { ref ->
            val label = ref.cachedNodeName.ifBlank { ref.sourceNodeId }
            ChoiceChip(
                text = label,
                selected = target == ref.policyTarget,
                onClick = { target = ref.policyTarget },
            )
        }
    }
    WispSearchField(value = query, onValueChange = { query = it }, placeholder = "搜索应用名称或包名", modifier = Modifier.padding(bottom = 10.dp))
    val list = apps
    if (list == null) {
        SheetPanel { WispLoadingRow("正在读取应用列表…") }
        return
    }
    val q = query.trim()
    val filtered = remember(list, q, existing) {
        list.filter { entry ->
            entry.packageName !in existing &&
                (q.isNotEmpty() || entry.launchable) &&
                (q.isEmpty() || entry.label.contains(q, ignoreCase = true) || entry.packageName.contains(q, ignoreCase = true))
        }.take(30)
    }
    SheetPanel {
        if (filtered.isEmpty()) {
            WispEmptyRow("没有可添加的应用")
        } else {
            filtered.forEachIndexed { idx, app ->
                if (idx > 0) InsetDivider(16.dp)
                SheetRow(
                    title = app.label,
                    subtitle = app.packageName,
                    leading = { AppIconBadge(icon = app.icon, size = 30.dp) },
                    onClick = { onAdd(app.packageName, target) },
                )
            }
        }
    }
}
