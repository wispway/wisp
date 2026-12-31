package com.wisp.app.feature.proxy

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.CustomRuleSetService
import com.wisp.app.data.hostOfUrl
import com.wisp.app.service.formatBytes
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispInlineError
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.relativeTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * Secondary sheet for independently managed remote rule-sets (v1.0.0).
 * Hidden behind one quiet row on the Rules tab so casual users never have to interact with it.
 */
@Composable
fun CustomRuleSetsSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val items = remember(policyState.customRuleSets, profileId) {
        policyState.customRuleSetsFor(profileId)
    }
    var refreshingAll by remember { mutableStateOf(false) }

    SheetHeader(
        title = "外部规则集",
        subtitle = if (items.isEmpty()) "支持 SRS 二进制与 Clash 规则" else "${items.size} 个规则集",
        controller = controller,
    )

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        if (items.isNotEmpty()) {
            if (refreshingAll) {
                SmallSpinner(size = 16.dp, modifier = Modifier.padding(end = 12.dp))
            } else {
                RowAction(
                    text = "全部更新",
                    onClick = {
                        refreshingAll = true
                        scope.launch {
                            val (ok, fail) = graph.controller.refreshCustomRuleSets(profileId = profileId)
                            refreshingAll = false
                            val msg = when {
                                fail == 0 && ok > 0 -> "已更新 $ok 个规则集"
                                ok > 0 && fail > 0 -> "已更新 $ok 个，$fail 个沿用缓存"
                                fail > 0 -> "更新失败，已保留原缓存"
                                else -> "没有可更新的规则集"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
        }
        RowAction(
            text = "添加规则集",
            onClick = {
                controller.open(SheetSpec("custom-rs-add-$profileId") { ctl ->
                    CustomRuleSetEditSheet(graph, profileId, config, null, ctl)
                })
            },
        )
    }

    SheetPanel {
        if (items.isEmpty()) {
            WispEmptyRow("尚未添加外部规则集，日常使用内置智能分流即可")
        } else {
            items.forEachIndexed { idx, rs ->
                if (idx > 0) InsetDivider(16.dp)
                CustomRuleSetRow(
                    rs = rs,
                    config = config,
                    customGroups = policyState.customGroups,
                    proxyChains = policyState.proxyChains,
                    onEdit = {
                        controller.open(SheetSpec("custom-rs-edit-${rs.id}") { ctl ->
                            CustomRuleSetEditSheet(graph, profileId, config, rs, ctl)
                        })
                    },
                    onToggle = {
                        scope.launch {
                            val out = graph.controller.policyCoordinator.toggleCustomRuleSet(rs.id)
                            if (!out.ok) Toast.makeText(context, out.message ?: "切换失败", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomRuleSetRow(
    rs: CustomRuleSet,
    config: WispConfig,
    customGroups: List<com.wisp.core.policy.CustomGroupDef> = emptyList(),
    proxyChains: List<com.wisp.core.policy.ProxyChainDef> = emptyList(),
    onEdit: () -> Unit,
    onToggle: () -> Unit,
) {
    val c = LocalWispColors.current
    val host = remember(rs.url) { hostOfUrl(rs.url) ?: "远程地址" }
    val targetLabel = remember(com.wisp.app.ui.LocalAppStrings.current.isEnglish, config, rs.target, customGroups, proxyChains) {
        policyTargetLabel(config, rs.target, customGroups = customGroups, proxyChains = proxyChains)
    }
    val metaLine = remember(rs, host, targetLabel) {
        buildList {
            add(targetLabel)
            add(host)
            when {
                rs.entryCount > 0 -> add("${rs.entryCount} 条")
                rs.format == CustomRuleSetService.FORMAT_SRS && rs.sizeBytes > 0 -> add(formatBytes(rs.sizeBytes))
            }
            if (rs.updatedAtMs > 0L) add(relativeTime(Instant.ofEpochMilli(rs.updatedAtMs).toString()))
        }.joinToString("  ")
    }

    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = WispRowMinHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = WispRowMinHeight)
                .rowPressFeedback(onClick = onEdit)
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    rs.name,
                    style = WispType.bodyStrong,
                    color = if (rs.enabled) c.ink else c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                StatusPill(
                    text = if (rs.scope == PolicyScope.GLOBAL) "通用" else "当前",
                    tone = if (rs.scope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                metaLine,
                style = WispType.caption,
                color = if (rs.enabled) c.mid else c.quiet,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!rs.lastError.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    "更新失败，已沿用缓存",
                    style = WispType.caption,
                    color = c.warn,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Pressable(
            onClick = onToggle,
            role = Role.Switch,
            checked = rs.enabled,
            stateDescription = if (rs.enabled) "已启用" else "已停用",
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Box(
                Modifier.heightIn(min = 48.dp).padding(start = 6.dp, end = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                WispToggle(checked = rs.enabled)
            }
        }
    }
}

@Composable
private fun CustomRuleSetEditSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    existing: CustomRuleSet?,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val isEdit = existing != null

    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var url by remember(existing?.id) { mutableStateOf(existing?.url.orEmpty()) }
    var format by remember(existing?.id) { mutableStateOf(existing?.format ?: CustomRuleSetService.FORMAT_SRS) }
    var behavior by remember(existing?.id) { mutableStateOf(existing?.behavior ?: "domain") }
    var target by remember(existing?.id) { mutableStateOf(existing?.target ?: PolicyTargets.PROXY) }
    var ruleScope by remember(existing?.id) { mutableStateOf(existing?.scope ?: PolicyScope.GLOBAL) }
    var autoUpdate by remember(existing?.id) { mutableStateOf(existing?.autoUpdate ?: true) }
    var formatTouched by remember(existing?.id) { mutableStateOf(isEdit) }
    var targetExpanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val targetOptions = remember(config, ruleScope, policyState.customGroups, policyState.proxyChains) {
        val base = listOf(
            Targets.DIRECT to "直连",
            PolicyTargets.PROXY to "默认代理",
            Targets.REJECT to "拒绝",
        )
        val chainOpts = policyState.proxyChains.filter { it.enabled }.map {
            PolicyTargets.chain(it.id) to "${it.name}（链式代理）"
        }
        val customOpts = policyState.customGroups.filter { it.enabled }.map {
            PolicyTargets.group(it.id) to "${it.name}（自建策略组）"
        }
        if (ruleScope == PolicyScope.GLOBAL) base + chainOpts + customOpts
        else base + chainOpts + customOpts + config.groups.map { PolicyTargets.group(it.id) to it.name }
    }

    val urlTrimmed = url.trim()
    val urlValid = urlTrimmed.startsWith("https://", true) || urlTrimmed.startsWith("http://", true)
    val effectiveName = name.trim().ifBlank {
        urlTrimmed.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').take(28)
    }

    SheetHeader(
        title = if (isEdit) "编辑规则集" else "添加规则集",
        controller = controller,
    )

    if (errorMsg != null) {
        WispInlineError(text = errorMsg!!, modifier = Modifier.padding(bottom = 10.dp))
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        WispTextField(
            value = url,
            onValueChange = { next ->
                url = next
                errorMsg = null
                if (!formatTouched) {
                    val (f, b) = CustomRuleSetService.inferFormatAndBehavior(next)
                    format = f
                    if (b.isNotEmpty()) behavior = b
                }
            },
            label = "规则集地址",
            placeholder = "https://… (.srs / .yaml / .txt)",
        )
        Spacer(Modifier.height(10.dp))
        WispTextField(
            value = name,
            onValueChange = { name = it },
            label = "名称",
            placeholder = effectiveName.ifBlank { "可选，留空自动命名" },
        )
    }

    GroupTitle("格式", top = 14.dp, bottom = 6.dp)
    val formats = listOf(
        CustomRuleSetService.FORMAT_SRS to "SRS",
        CustomRuleSetService.FORMAT_YAML to "YAML",
        CustomRuleSetService.FORMAT_TEXT to "文本",
    )
    WispSegment(
        options = formats.map { it.second },
        selectedIndex = formats.indexOfFirst { it.first == format }.coerceAtLeast(0),
        onSelect = { idx ->
            formatTouched = true
            format = formats[idx].first
            if (format != CustomRuleSetService.FORMAT_SRS && behavior !in setOf("domain", "ipcidr", "classical")) {
                behavior = if (format == CustomRuleSetService.FORMAT_YAML) "classical" else "domain"
            }
        },
    )

    if (format != CustomRuleSetService.FORMAT_SRS) {
        GroupTitle("匹配类型", top = 12.dp, bottom = 6.dp)
        val behaviors = listOf("domain" to "域名", "ipcidr" to "IP 段", "classical" to "混合")
        WispSegment(
            options = behaviors.map { it.second },
            selectedIndex = behaviors.indexOfFirst { it.first == behavior }.coerceAtLeast(0),
            onSelect = { behavior = behaviors[it].first },
        )
    }

    Spacer(Modifier.height(14.dp))
    SheetPanel {
        WispRow(
            title = "命中去向",
            value = policyTargetLabel(config, target, customGroups = policyState.customGroups, proxyChains = policyState.proxyChains),
            valueColor = c.accent,
            chevron = !targetExpanded,
            onClick = { targetExpanded = !targetExpanded },
        )
        if (targetExpanded) {
            targetOptions.forEach { (raw, label) ->
                InsetDivider(16.dp)
                SheetRow(
                    title = label,
                    checked = target == raw,
                    onClick = {
                        target = raw
                        targetExpanded = false
                    },
                )
            }
        }
        InsetDivider(16.dp)
        SheetRow(
            title = "生效范围",
            value = if (ruleScope == PolicyScope.GLOBAL) "全部配置通用" else "仅当前配置",
            onClick = {
                val nextScope = if (ruleScope == PolicyScope.GLOBAL) PolicyScope.PROFILE else PolicyScope.GLOBAL
                ruleScope = nextScope
                if (nextScope == PolicyScope.GLOBAL && !PolicyTargets.isGlobalAllowed(target)) {
                    target = PolicyTargets.PROXY
                }
            },
        )
        InsetDivider(16.dp)
        ToggleRow(
            title = "随后台自动更新",
            checked = autoUpdate,
            onChange = { autoUpdate = it },
        )
    }

    if (existing != null) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            SheetRow(title = "来源", value = hostOfUrl(existing.url) ?: "远程地址")
            InsetDivider(16.dp)
            SheetRow(
                title = "内容规模",
                value = when {
                    existing.entryCount > 0 -> "${existing.entryCount} 条"
                    existing.sizeBytes > 0 -> formatBytes(existing.sizeBytes)
                    else -> "未下载"
                },
            )
            InsetDivider(16.dp)
            SheetRow(
                title = "上次更新",
                value = if (existing.updatedAtMs > 0L) relativeTime(Instant.ofEpochMilli(existing.updatedAtMs).toString()) else "未更新",
            )
            if (!existing.lastError.isNullOrBlank()) {
                InsetDivider(16.dp)
                WispRow(title = "上次失败", value = existing.lastError, valueColor = c.warn, chevron = false)
            }
        }
    }

    PrimaryButton(
        text = if (busy) "正在下载并校验…" else if (isEdit) "保存并更新" else "下载并添加",
        enabled = !busy && urlValid,
        busy = busy,
        onClick = {
            busy = true
            errorMsg = null
            val candidate = (existing ?: CustomRuleSet(
                id = "crs_" + UUID.randomUUID().toString().replace("-", "").take(10),
                name = effectiveName.ifBlank { "外部规则集" },
                url = urlTrimmed,
            )).copy(
                name = effectiveName.ifBlank { "外部规则集" },
                url = urlTrimmed,
                format = format,
                behavior = if (format == CustomRuleSetService.FORMAT_SRS) "" else behavior,
                target = target,
                profileId = if (ruleScope == PolicyScope.GLOBAL) null else profileId,
                autoUpdate = autoUpdate,
            )
            scope.launch {
                val (ok, note) = graph.controller.saveAndUpdateCustomRuleSet(profileId, candidate, existing)
                busy = false
                if (ok) {
                    if (!note.isNullOrBlank()) Toast.makeText(context, note, Toast.LENGTH_SHORT).show()
                    controller.close()
                } else {
                    errorMsg = note ?: "添加失败，请检查地址与格式"
                }
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )

    if (existing != null) {
        LaterButton(
            text = "删除规则集",
            onClick = { confirmDelete = true },
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    if (confirmDelete && existing != null) {
        WispAlert(
            title = "删除规则集",
            message = "确认删除「${existing.name}」并清理本地缓存？",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    val out = graph.controller.deleteCustomRuleSet(existing.id)
                    if (out.ok) controller.close()
                    else errorMsg = out.message ?: "删除失败"
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
