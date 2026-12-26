package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispSegment
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.policy.CompositeRuleHelper
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.LogicalMode
import com.wisp.core.policy.RuleConditionGroup
import com.wisp.core.policy.RulePredicate
import com.wisp.core.policy.RulePredicateKind

/**
 * Compact visual AND / OR / NOT composite rule builder embedded inside [PersonalRuleSheet]
 * only when the user opts into "组合条件" (v1.11.0).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompositeRuleBuilderSection(
    ruleName: String,
    onRuleNameChange: (String) -> Unit,
    group: RuleConditionGroup,
    onGroupChange: (RuleConditionGroup) -> Unit,
    availableRuleSets: List<CustomRuleSet>,
    error: String?,
    onClearError: () -> Unit,
) {
    val c = LocalWispColors.current
    val ruleSetNames = remember(availableRuleSets) { availableRuleSets.associate { it.id to it.name } }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        WispTextField(
            value = ruleName,
            onValueChange = { onRuleNameChange(it); onClearError() },
            label = "规则名称",
            placeholder = "留空自动生成，如 办公端口直连",
        )
        Spacer(Modifier.height(10.dp))
        WispSegment(
            options = listOf("全部满足 AND", "任一满足 OR"),
            selectedIndex = if (group.mode == LogicalMode.AND) 0 else 1,
            onSelect = { idx ->
                onGroupChange(group.copy(mode = if (idx == 0) LogicalMode.AND else LogicalMode.OR))
                onClearError()
            },
        )
        Spacer(Modifier.height(6.dp))
        ToggleRow(
            title = "对整条条件取反 NOT",
            checked = group.invert,
            onChange = { onGroupChange(group.copy(invert = it)); onClearError() },
        )

        if (group.predicates.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                group.predicates.forEachIndexed { idx, pred ->
                    PredicateItemRow(
                        predicate = pred,
                        ruleSetName = ruleSetNames[pred.value],
                        onToggleInvert = {
                            val next = group.predicates.toMutableList()
                            next[idx] = pred.copy(invert = !pred.invert)
                            onGroupChange(group.copy(predicates = next))
                        },
                        onRemove = {
                            onGroupChange(group.copy(predicates = group.predicates.filterIndexed { i, _ -> i != idx }))
                        },
                    )
                }
            }
        }

        // Optional nested subgroups (depth 2)
        if (group.subgroups.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            group.subgroups.forEachIndexed { sIdx, sub ->
                SubgroupEditorBox(
                    index = sIdx,
                    subgroup = sub,
                    ruleSetNames = ruleSetNames,
                    availableRuleSets = availableRuleSets,
                    onChange = { updated ->
                        val list = group.subgroups.toMutableList()
                        list[sIdx] = updated
                        onGroupChange(group.copy(subgroups = list))
                    },
                    onRemove = {
                        onGroupChange(group.copy(subgroups = group.subgroups.filterIndexed { i, _ -> i != sIdx }))
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(10.dp))
        AddPredicateComposer(
            availableRuleSets = availableRuleSets,
            onAdd = { pred ->
                onGroupChange(group.copy(predicates = group.predicates + pred))
                onClearError()
            },
        )

        if (group.subgroups.size < 2) {
            Spacer(Modifier.height(6.dp))
            RowAction(
                text = "+ 添加二级子条件组",
                onClick = {
                    val subMode = if (group.mode == LogicalMode.AND) LogicalMode.OR else LogicalMode.AND
                    onGroupChange(group.copy(subgroups = group.subgroups + RuleConditionGroup(mode = subMode)))
                },
            )
        }

        if (!group.isEmpty) {
            Spacer(Modifier.height(8.dp))
            val summary = remember(group, ruleSetNames) {
                CompositeRuleHelper.summarize(group, ruleSetName = { ruleSetNames[it] ?: it })
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(c.focus)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text("预览  $summary", style = WispType.caption, color = c.accent)
            }
        }

        error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = WispType.caption, color = c.red)
        }
    }
}

@Composable
private fun PredicateItemRow(
    predicate: RulePredicate,
    ruleSetName: String?,
    onToggleInvert: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(c.tile)
            .border(0.5.dp, c.cardBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(if (predicate.invert) c.warnBg else c.neutralBg)
                .rowPressFeedback(onClick = onToggleInvert)
                .padding(horizontal = 7.dp, vertical = 3.dp),
        ) {
            Text(
                if (predicate.invert) "非" else "匹配",
                style = WispType.caption,
                color = if (predicate.invert) c.warn else c.mid,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(RulePredicateKind.label(predicate.kind), style = WispType.caption, color = c.mid)
            Text(
                if (predicate.kind == RulePredicateKind.RULE_SET) ruleSetName ?: predicate.value else predicate.value,
                style = WispType.bodyStrong,
                color = c.ink,
            )
        }
        IconTool(WispIcons.Close, "移除条件", onClick = onRemove, tint = c.mid)
    }
}

@Composable
private fun SubgroupEditorBox(
    index: Int,
    subgroup: RuleConditionGroup,
    ruleSetNames: Map<String, String>,
    availableRuleSets: List<CustomRuleSet>,
    onChange: (RuleConditionGroup) -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalWispColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(c.neutralBg.copy(alpha = 0.55f))
            .border(0.5.dp, c.cardBorder, RoundedCornerShape(11.dp))
            .padding(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("子条件组 ${index + 1}", style = WispType.caption, color = c.mid, modifier = Modifier.weight(1f))
            RowAction(
                text = if (subgroup.mode == LogicalMode.AND) "且 AND" else "或 OR",
                onClick = { onChange(subgroup.copy(mode = if (subgroup.mode == LogicalMode.AND) LogicalMode.OR else LogicalMode.AND)) },
            )
            Spacer(Modifier.width(4.dp))
            RowAction(
                text = if (subgroup.invert) "已取反" else "取反",
                onClick = { onChange(subgroup.copy(invert = !subgroup.invert)) },
                color = if (subgroup.invert) c.warn else c.mid,
            )
            IconTool(WispIcons.Close, "移除子组", onClick = onRemove, tint = c.mid)
        }
        if (subgroup.predicates.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                subgroup.predicates.forEachIndexed { idx, p ->
                    PredicateItemRow(
                        predicate = p,
                        ruleSetName = ruleSetNames[p.value],
                        onToggleInvert = {
                            val list = subgroup.predicates.toMutableList()
                            list[idx] = p.copy(invert = !p.invert)
                            onChange(subgroup.copy(predicates = list))
                        },
                        onRemove = {
                            onChange(subgroup.copy(predicates = subgroup.predicates.filterIndexed { i, _ -> i != idx }))
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        AddPredicateComposer(
            availableRuleSets = availableRuleSets,
            onAdd = { pred -> onChange(subgroup.copy(predicates = subgroup.predicates + pred)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddPredicateComposer(
    availableRuleSets: List<CustomRuleSet>,
    onAdd: (RulePredicate) -> Unit,
) {
    val c = LocalWispColors.current
    var kind by rememberSaveable { mutableStateOf(RulePredicateKind.DOMAIN_SUFFIX) }
    var rawValue by rememberSaveable { mutableStateOf("") }
    var invert by rememberSaveable { mutableStateOf(false) }
    var inputErr by remember { mutableStateOf<String?>(null) }

    val kinds = remember(availableRuleSets) {
        buildList {
            add(RulePredicateKind.DOMAIN_SUFFIX to "域名后缀")
            add(RulePredicateKind.DOMAIN to "精确域名")
            add(RulePredicateKind.DOMAIN_KEYWORD to "关键词")
            add(RulePredicateKind.IP_CIDR to "IP 网段")
            add(RulePredicateKind.PORT to "端口")
            add(RulePredicateKind.NETWORK to "TCP/UDP")
            add(RulePredicateKind.PROTOCOL to "协议")
            add(RulePredicateKind.PACKAGE_NAME to "应用包名")
            if (availableRuleSets.isNotEmpty()) add(RulePredicateKind.RULE_SET to "规则集")
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        kinds.forEach { (k, label) ->
            val on = kind == k
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) c.focus else c.tile)
                    .border(if (on) 1.dp else 0.5.dp, if (on) c.accent else c.cardBorder, RoundedCornerShape(8.dp))
                    .rowPressFeedback(onClick = { kind = k; rawValue = ""; inputErr = null })
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            ) {
                Text(label, style = WispType.caption, color = if (on) c.accent else c.mid)
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    when (kind) {
        RulePredicateKind.NETWORK -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("tcp", "udp").forEach { net ->
                    RowAction(
                        text = (if (invert) "非 " else "+ ") + net.uppercase(),
                        onClick = { onAdd(RulePredicate(kind, net, invert)) },
                    )
                }
            }
        }
        RulePredicateKind.PROTOCOL -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("tls", "http", "quic", "dns", "bittorrent", "ssh").forEach { proto ->
                    RowAction(
                        text = (if (invert) "非 " else "+ ") + proto.uppercase(),
                        onClick = { onAdd(RulePredicate(kind, proto, invert)) },
                    )
                }
            }
        }
        RulePredicateKind.RULE_SET -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                availableRuleSets.forEach { rs ->
                    RowAction(
                        text = (if (invert) "非 " else "+ ") + rs.name,
                        onClick = { onAdd(RulePredicate(kind, rs.id, invert)) },
                    )
                }
            }
        }
        else -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) {
                    WispTextField(
                        value = rawValue,
                        onValueChange = { rawValue = it; inputErr = null },
                        label = RulePredicateKind.label(kind),
                        placeholder = when (kind) {
                            RulePredicateKind.DOMAIN -> "api.github.com"
                            RulePredicateKind.DOMAIN_SUFFIX -> "github.com"
                            RulePredicateKind.DOMAIN_KEYWORD -> "openai"
                            RulePredicateKind.IP_CIDR -> "10.0.0.0/8"
                            RulePredicateKind.PORT -> "443 或 8000:8080"
                            RulePredicateKind.PACKAGE_NAME -> "com.android.chrome"
                            else -> ""
                        },
                    )
                }
                Spacer(Modifier.width(8.dp))
                RowAction(
                    text = "添加",
                    modifier = Modifier.padding(bottom = 10.dp),
                    onClick = {
                        val norm = CompositeRuleHelper.normalizePredicate(RulePredicate(kind, rawValue, invert))
                        if (norm == null) {
                            inputErr = "${RulePredicateKind.label(kind)}格式无效"
                        } else {
                            onAdd(norm)
                            rawValue = ""
                            invert = false
                            inputErr = null
                        }
                    },
                )
            }
        }
    }
    inputErr?.let {
        Spacer(Modifier.height(4.dp))
        Text(it, style = WispType.caption, color = c.red)
    }
}
