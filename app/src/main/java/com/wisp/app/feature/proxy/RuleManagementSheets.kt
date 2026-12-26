package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispInlineError
import com.wisp.app.ui.WispLoadingRow
import com.wisp.app.ui.WispRowMinHeight
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AuditIssueKind
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyAuditor
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import kotlinx.coroutines.launch

/**
 * Silent-until-needed rule anomaly sheet (v0.8.0): lists concrete invalid, duplicate and
 * shadowed policy items with 1-tap transactional fixes.
 */
@Composable
fun PolicyAuditSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val profilePolicy = policyState.profiles[profileId] ?: ProfilePolicy()
    val globalPolicy = policyState.global
    val attached = rememberAttachedResolution(graph, profileId, profilePolicy.attachedNodes)
    if (attached == null) {
        SheetHeader(title = "规则检查", controller = controller)
        SheetPanel { WispLoadingRow("正在核对附加节点…") }
        return
    }
    val runState by graph.controller.state.collectAsStateWithLifecycle()
    val live = runState.phase == com.wisp.app.service.ConnPhase.CONNECTED && runState.runningProfileId == profileId
    var previewChains by remember(profileId, config.id) { mutableStateOf(com.wisp.core.policy.ProxyChainResolution()) }
    LaunchedEffect(profileId, config, policyState.customGroups, policyState.proxyChains, live) {
        if (!live) {
            previewChains = graph.repository.resolveOrchestration(
                profileId, config, policyState.customGroups, policyState.proxyChains,
            ).second
        }
    }
    val activeChainsRes = if (live) runState.activeProxyChains else previewChains
    val issues = remember(config, profilePolicy, globalPolicy, attached, policyState.customGroups, policyState.proxyChains, activeChainsRes) {
        PolicyAuditor.audit(config, profilePolicy, globalPolicy, attached, policyState.customGroups, policyState.proxyChains, activeChainsRes)
    }

    val pkgs = remember(issues) { issues.mapNotNull { it.packageName }.distinct() }
    var appLabels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(pkgs) {
        if (pkgs.isNotEmpty()) {
            appLabels = graph.appLabels.resolveIdentities(pkgs).mapValues { it.value.label }
        }
    }

    var busyId by remember { mutableStateOf<String?>(null) }
    var fixingAll by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    SheetHeader(
        title = "规则检查",
        subtitle = if (issues.isEmpty()) "全部正常" else "${issues.size} 项异常",
        controller = controller,
    )

    if (issues.isEmpty()) {
        SheetPanel {
            WispEmptyRow("当前个人规则与应用分流没有异常项")
        }
        return
    }

    SheetPanel {
        issues.forEachIndexed { idx, issue ->
            if (idx > 0) InsetDivider(16.dp)
            val displayTitle = issue.packageName?.let { appLabels[it] ?: it } ?: issue.title
            val (kindText, kindTone) = when (issue.kind) {
                AuditIssueKind.INVALID_TARGET -> "失效" to StatusTone.DANGER
                AuditIssueKind.DUPLICATE_RULE, AuditIssueKind.REDUNDANT_APP_POLICY -> "重复" to StatusTone.WARN
                AuditIssueKind.SHADOWED_RULE -> "被遮蔽" to StatusTone.WARN
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = WispRowMinHeight)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            displayTitle,
                            style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        StatusPill(kindText, kindTone)
                        StatusPill(
                            text = if (issue.scope == PolicyScope.GLOBAL) "通用" else "当前",
                            tone = if (issue.scope == PolicyScope.GLOBAL) StatusTone.ACCENT else StatusTone.NEUTRAL,
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(issue.reason, style = WispType.caption, color = c.mid)
                }
                if (issue.fixAction != null && issue.fixLabel != null) {
                    Spacer(Modifier.width(10.dp))
                    RowAction(
                        text = issue.fixLabel!!,
                        busy = busyId == issue.id,
                        enabled = busyId == null && !fixingAll,
                        onClick = {
                            busyId = issue.id
                            opError = null
                            scope.launch {
                                val res = graph.controller.policyCoordinator.applyAuditFix(profileId, issue)
                                busyId = null
                                if (!res.ok) opError = res.message ?: "修复失败"
                            }
                        },
                    )
                }
            }
        }
    }

    opError?.let {
        WispInlineError(text = it, modifier = Modifier.padding(top = 10.dp))
    }

    val fixableCount = issues.count { it.fixAction != null }
    if (fixableCount >= 2) {
        PrimaryButton(
            text = "一键修复全部 $fixableCount 项",
            busy = fixingAll,
            enabled = busyId == null && !fixingAll,
            modifier = Modifier.padding(top = 14.dp),
            onClick = {
                fixingAll = true
                opError = null
                scope.launch {
                    val result = graph.controller.policyCoordinator.applyAllAuditFixes(profileId, issues)
                    if (!result.ok) opError = result.message ?: "未能应用修复"
                    fixingAll = false
                }
            },
        )
    }
}

/**
 * Secondary power-user rule management sheet (v0.8.0):
 * Supports switching between GLOBAL and PROFILE tiers, searching, multi-select batch
 * enable/disable/delete/promote-to-global, and priority reordering — committed in a single reload.
 */
@Composable
fun RuleManageSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val original = remember(profileId) { policyState }
    val origGlobal = original.global.personalRules
    val origProfile = original.policyFor(profileId).personalRules
    val attachedRefs = policyState.policyFor(profileId).attachedNodes

    var draftGlobal by remember(profileId) { mutableStateOf(origGlobal) }
    var draftProfile by remember(profileId) { mutableStateOf(origProfile) }
    var tab by rememberSaveable(profileId) { mutableIntStateOf(if (origGlobal.isNotEmpty() || origProfile.isEmpty()) 0 else 1) }
    var query by rememberSaveable(profileId) { mutableStateOf("") }
    var selectedIds by remember(profileId) { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    val activeList = if (tab == 0) draftGlobal else draftProfile
    val dirty = draftGlobal != origGlobal || draftProfile != origProfile

    val filtered = remember(activeList, query, config, attachedRefs, policyState.customGroups) {
        val q = query.trim()
        if (q.isEmpty()) activeList
        else activeList.filter { r ->
            r.value.contains(q, ignoreCase = true) ||
                personalTypeLabel(r.type).contains(q, ignoreCase = true) ||
                policyTargetLabel(config, r.target, attachedRefs, policyState.customGroups).contains(q, ignoreCase = true)
        }
    }

    fun updateActiveList(transform: (List<PersonalRule>) -> List<PersonalRule>) {
        if (tab == 0) draftGlobal = transform(draftGlobal) else draftProfile = transform(draftProfile)
    }

    fun moveRule(ruleId: String, delta: Int) {
        updateActiveList { list ->
            val m = list.toMutableList()
            val idx = m.indexOfFirst { it.id == ruleId }
            val to = idx + delta
            if (idx < 0 || to !in m.indices) return@updateActiveList list
            val item = m.removeAt(idx)
            m.add(to, item)
            m
        }
    }

    SheetHeader(
        title = "管理个人规则",
        subtitle = "当前配置规则优先于通用规则，同层按顺序匹配",
        controller = controller,
    )

    WispSegment(
        options = listOf("通用 · ${draftGlobal.size}", "当前配置 · ${draftProfile.size}"),
        selectedIndex = tab,
        onSelect = {
            if (tab != it) {
                tab = it
                selectedIds = emptySet()
            }
        },
        modifier = Modifier.padding(bottom = 10.dp),
    )

    WispSearchField(
        value = query,
        onValueChange = { query = it },
        placeholder = "筛选域名、关键词、IP 或去向",
        modifier = Modifier.padding(bottom = 8.dp),
    )

    // Selection & batch toolbar
    val visibleIds = remember(filtered) { filtered.map { it.id }.toSet() }
    val selectedInTab = remember(selectedIds, visibleIds) { selectedIds.intersect(visibleIds) }
    val allSelected = visibleIds.isNotEmpty() && selectedInTab.size == visibleIds.size

    if (filtered.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowAction(
                text = if (allSelected) "取消全选" else "全选",
                enabled = !busy,
                onClick = {
                    selectedIds = if (allSelected) selectedIds - visibleIds else selectedIds + visibleIds
                },
            )
            Spacer(Modifier.weight(1f))
            if (selectedInTab.isNotEmpty()) {
                val chosenRules = activeList.filter { it.id in selectedInTab }
                val anyDisabled = chosenRules.any { !it.enabled }
                RowAction(
                    text = if (anyDisabled) "启用" else "停用",
                    enabled = !busy,
                    onClick = {
                        updateActiveList { list ->
                            list.map { if (it.id in selectedInTab) it.copy(enabled = anyDisabled) else it }
                        }
                    },
                )
                if (tab == 1 && chosenRules.any { PolicyTargets.isGlobalAllowed(it.target) }) {
                    Spacer(Modifier.width(12.dp))
                    RowAction(
                        text = "设为通用",
                        enabled = !busy,
                        onClick = {
                            val promotable = chosenRules.filter { PolicyTargets.isGlobalAllowed(it.target) }
                            val promoteIds = promotable.map { it.id }.toSet()
                            draftProfile = draftProfile.filterNot { it.id in promoteIds }
                            draftGlobal = promotable + draftGlobal.filterNot { it.id in promoteIds }
                            selectedIds = selectedIds - promoteIds
                        },
                    )
                }
                Spacer(Modifier.width(12.dp))
                RowAction(
                    text = "删除(${selectedInTab.size})",
                    color = c.red,
                    enabled = !busy,
                    onClick = {
                        updateActiveList { list -> list.filterNot { it.id in selectedInTab } }
                        selectedIds = selectedIds - selectedInTab
                    },
                )
            }
        }
    }

    SheetPanel {
        if (filtered.isEmpty()) {
            WispEmptyRow(
                if (activeList.isEmpty()) {
                    if (tab == 0) "暂无通用个人规则" else "暂无仅当前配置的规则"
                } else "没有匹配的规则",
            )
        } else {
            val allowReorder = query.isBlank() && activeList.size > 1
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                itemsIndexed(filtered, key = { _, r -> r.id }) { idx, rule ->
                    if (idx > 0) InsetDivider(48.dp)
                    val checked = rule.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = WispRowMinHeight)
                            .rowPressFeedback(
                                role = Role.Checkbox,
                                checked = checked,
                                onClick = {
                                    selectedIds = if (checked) selectedIds - rule.id else selectedIds + rule.id
                                },
                            )
                            .padding(start = 14.dp, end = if (allowReorder) 4.dp else 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(if (checked) c.accent else c.fieldBg)
                                .then(if (!checked) Modifier.border(1.dp, c.edge, CircleShape) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (checked) {
                                Icon(WispIcons.Check, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(12.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                rule.displayTitle(),
                                style = WispType.body,
                                color = if (rule.enabled) c.ink else c.mid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                buildString {
                                    append(personalTypeLabel(rule.type))
                                    append("  ")
                                    append(policyTargetLabel(config, rule.target, attachedRefs, policyState.customGroups, policyState.proxyChains))
                                    if (!rule.enabled) append("  已停用")
                                },
                                style = WispType.caption,
                                color = if (rule.enabled) c.mid else c.quiet,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (allowReorder) {
                            IconTool(
                                icon = WispIcons.ChevronUp,
                                label = "上移 ${rule.value}",
                                enabled = !busy && idx > 0,
                                tint = if (idx > 0) c.mid else c.quiet.copy(alpha = 0.3f),
                                onClick = { moveRule(rule.id, -1) },
                            )
                            IconTool(
                                icon = WispIcons.ChevronDown,
                                label = "下移 ${rule.value}",
                                enabled = !busy && idx < activeList.lastIndex,
                                tint = if (idx < activeList.lastIndex) c.mid else c.quiet.copy(alpha = 0.3f),
                                onClick = { moveRule(rule.id, 1) },
                            )
                        }
                    }
                }
            }
        }
    }

    opError?.let {
        WispInlineError(text = it, modifier = Modifier.padding(top = 10.dp))
    }

    PrimaryButton(
        text = if (dirty) "保存并应用" else "完成",
        busy = busy,
        modifier = Modifier.padding(top = 14.dp),
        onClick = {
            if (!dirty) {
                controller.close()
                return@PrimaryButton
            }
            busy = true
            opError = null
            scope.launch {
                val res = graph.controller.policyCoordinator.commitRuleLists(profileId, draftGlobal, draftProfile, original)
                busy = false
                if (res.ok) controller.close() else opError = res.message ?: "应用失败"
            }
        },
    )
    if (tab == 1 && draftProfile.any { !PolicyTargets.isGlobalAllowed(it.target) }) {
        SheetHint("绑定节点或策略组的规则仅保留在当前配置", top = 2)
    }
}
