package com.wisp.app.feature.proxy

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.Pressable
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispToggle
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.IpPrefix
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.parseIpAddress
import java.util.UUID
import kotlinx.coroutines.launch

// --------------------------------------------------------------------------- helpers

/** Extracts the host (no port) from a connection destination such as `example.com:443` or `[2001:db8::1]:443`. */
fun hostFromDestination(destination: String): String? {
    var s = destination.trim()
    if (s.isEmpty() || s == "未知") return null
    if (s.contains("://")) {
        s = runCatching { java.net.URI(s).host }.getOrNull()?.trim().orEmpty()
        return s.takeIf { it.isNotEmpty() }
    }
    if (s.startsWith("[")) {
        val end = s.indexOf(']')
        if (end <= 1) return null
        return s.substring(1, end).takeIf { parseIpAddress(it) != null }
    }
    val colons = s.count { it == ':' }
    if (colons == 1) {
        val host = s.substringBefore(':')
        val port = s.substringAfter(':')
        if (host.isNotEmpty() && (port.isEmpty() || port.all { it.isDigit() })) s = host
    }
    s = s.trimEnd('.')
    if (parseIpAddress(s) != null) return s
    return PolicyQuery.normalizeQueryHost(s)
}

data class RuleDraft(val type: String, val value: String)

/** Default prefill for a connection target: exact domain, or a single-address IP prefix. */
fun ruleDraftForDestination(destination: String): RuleDraft? {
    val host = hostFromDestination(destination) ?: return null
    val ip = parseIpAddress(host)
    return if (ip != null) {
        if (PolicyQuery.isFakeIp(ip)) return null
        RuleDraft(RuleTypes.IP_CIDR, if (ip.size == 4) "$host/32" else "$host/128")
    } else {
        RuleDraft(RuleTypes.DOMAIN, host.lowercase())
    }
}

fun personalTypeLabel(type: String): String = when (type) {
    RuleTypes.DOMAIN -> "域名"
    RuleTypes.DOMAIN_SUFFIX -> "域名及子域名"
    RuleTypes.DOMAIN_KEYWORD -> "关键词"
    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> "IP / 网段"
    else -> type
}

fun ruleValueHint(type: String): String = when (type) {
    RuleTypes.DOMAIN -> "example.com"
    RuleTypes.DOMAIN_SUFFIX -> "example.com（含子域名）"
    RuleTypes.DOMAIN_KEYWORD -> "域名包含的关键词"
    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> "1.2.3.4 或 10.0.0.0/8"
    else -> ""
}

private val DOMAIN_RE = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

/** Returns normalized value or null when invalid. */
fun normalizeRuleValue(type: String, raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    return when (type) {
        RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX -> {
            val lower = value.lowercase().removePrefix("*.").trimEnd('.')
            if (!DOMAIN_RE.matches(lower)) null else lower
        }
        RuleTypes.DOMAIN_KEYWORD -> {
            val lower = value.lowercase()
            if (lower.any { it.isWhitespace() }) null else lower
        }
        RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> {
            if (value.contains('/')) {
                IpPrefix.parse(value)?.text
            } else {
                val addr = parseIpAddress(value) ?: return null
                val bits = if (addr.size == 4) 32 else 128
                IpPrefix.parse("$value/$bits")?.text
            }
        }
        else -> null
    }
}

fun policyTargetLabel(config: WispConfig?, raw: String): String {
    if (config == null) {
        return when {
            raw == "DIRECT" -> "直连"
            raw == "REJECT" -> "拒绝"
            raw == PolicyTargets.PROXY || raw.isBlank() -> "默认代理"
            raw.startsWith("NODE:") -> raw.removePrefix("NODE:")
            raw.startsWith("GROUP:") -> raw.removePrefix("GROUP:") + " · 策略组"
            else -> raw
        }
    }
    return PolicyEngine.targetLabel(config, PolicyEngine.targetForRaw(config, raw))
}

data class TargetOption(val raw: String, val label: String, val sub: String? = null)

fun policyTargetOptions(config: WispConfig?, includeFollow: Boolean, includeReject: Boolean): List<TargetOption> {
    val out = mutableListOf<TargetOption>()
    if (includeFollow) out += TargetOption("FOLLOW", "跟随规则", "按方案与其他规则决定")
    out += TargetOption(PolicyTargets.PROXY, "默认代理", config?.let { c ->
        c.groups.firstOrNull { it.id == c.defaultProxy }?.name ?: c.nodes.firstOrNull { it.id == c.defaultProxy }?.name
    })
    out += TargetOption("DIRECT", "直连")
    if (includeReject) out += TargetOption("REJECT", "拒绝")
    config?.nodes?.forEach { node ->
        out += TargetOption(PolicyTargets.node(node.id), node.name, nodeProtocolLabel(node))
    }
    config?.groups?.forEach { group ->
        out += TargetOption(PolicyTargets.group(group.id), group.name, "策略组")
    }
    return out
}

@Composable
fun ruleFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LocalWispColors.current.ink,
    unfocusedTextColor = LocalWispColors.current.ink,
    focusedContainerColor = LocalWispColors.current.panel,
    unfocusedContainerColor = LocalWispColors.current.panel,
    focusedBorderColor = LocalWispColors.current.accent,
    unfocusedBorderColor = LocalWispColors.current.edge,
    focusedLabelColor = LocalWispColors.current.accent,
    unfocusedLabelColor = LocalWispColors.current.mid,
    cursorColor = LocalWispColors.current.accent,
)

// --------------------------------------------------------------------------- rule editor

/**
 * Personal rule editor (PRD §3.5 B): exact/suffix/keyword/IP matcher, target picker, enable toggle,
 * reorder and delete. Reused from the proxy rules tab and from a connection's detail sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonalRuleSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig?,
    controller: SheetController,
    existingId: String? = null,
    prefill: RuleDraft? = null,
    fromConnection: Boolean = false,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val rules = policyState.profiles[profileId]?.personalRules.orEmpty()
    val existing = existingId?.let { id -> rules.firstOrNull { it.id == id } }
    val editing = existing != null

    var type by rememberSaveable(profileId, existingId, prefill?.type, prefill?.value) {
        mutableStateOf(existing?.type ?: prefill?.type ?: RuleTypes.DOMAIN)
    }
    var value by rememberSaveable(profileId, existingId, prefill?.type, prefill?.value) {
        mutableStateOf(existing?.value ?: prefill?.value.orEmpty())
    }
    var target by rememberSaveable(profileId, existingId) { mutableStateOf(existing?.target ?: PolicyTargets.PROXY) }
    var enabled by rememberSaveable(profileId, existingId) { mutableStateOf(existing?.enabled ?: true) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val position = if (editing) rules.indexOfFirst { it.id == existingId } else -1
    val options = remember(config) { policyTargetOptions(config, includeFollow = false, includeReject = true) }

    SheetHeader(
        title = if (editing) "编辑个人规则" else "新建个人规则",
        subtitle = if (fromConnection && !editing) "已按连接目标预填" else null,
        controller = controller,
    )
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            val ruleTypes = listOf(
                RuleTypes.DOMAIN to "域名",
                RuleTypes.DOMAIN_SUFFIX to "域名及子域名",
                RuleTypes.DOMAIN_KEYWORD to "关键词",
                RuleTypes.IP_CIDR to "IP / 网段",
            )
            var typePicking by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { typePicking = !typePicking },
                    )
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("匹配类型", style = WispType.label, color = c.mid)
                Spacer(Modifier.width(12.dp))
                Text(
                    ruleTypes.firstOrNull { it.first == type }?.second ?: "域名",
                    style = WispType.value,
                    color = c.accent,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (typePicking) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = if (typePicking) "收起匹配类型" else "选择匹配类型",
                    tint = c.mid,
                    modifier = Modifier.width(20.dp),
                )
            }
            if (typePicking) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp)
                        .clip(RoundedCornerShape(14.dp)),
                ) {
                    ruleTypes.forEachIndexed { i, (t, label) ->
                        if (i > 0) RowDivider(Modifier.padding(horizontal = 12.dp))
                        SheetRow(
                            title = label,
                            checked = type == t,
                            onClick = {
                                type = t
                                error = null
                                typePicking = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it; error = null },
                label = { Text(when (type) {
                    RuleTypes.DOMAIN -> "精确域名"
                    RuleTypes.DOMAIN_SUFFIX -> "域名与其子域名"
                    RuleTypes.DOMAIN_KEYWORD -> "域名关键词"
                    else -> "IP 或 CIDR 网段"
                }) },
                placeholder = { Text(ruleValueHint(type), style = WispType.label, color = c.quiet) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = ruleFieldColors(),
            )
            error?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = WispType.caption, color = c.red)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { picking = !picking },
                    )
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("去向", style = WispType.label, color = c.mid)
                Spacer(Modifier.width(12.dp))
                Text(
                    policyTargetLabel(config, target),
                    style = WispType.value,
                    color = c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (picking) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = if (picking) "收起去向" else "选择去向",
                    tint = c.mid,
                    modifier = Modifier.width(20.dp),
                )
            }
            if (picking) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(14.dp)),
                ) {
                    options.forEachIndexed { i, option ->
                        if (i > 0) RowDivider(Modifier.padding(horizontal = 12.dp))
                        val selected = option.raw == target
                        SheetRow(
                            title = option.label,
                            subtitle = option.sub,
                            checked = selected,
                            onClick = {
                                target = option.raw
                                picking = false
                            },
                        )
                    }
                }
            }
        }
    }

    if (editing) {
        Spacer(Modifier.height(12.dp))
        Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            ToggleRow(
                title = "启用此规则",
                checked = enabled,
                onChange = { enabled = it },
            )
            if (position >= 0 && rules.size > 1) {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RowAction("上移", onClick = {
                        scope.launch {
                            graph.policyStore.movePersonalRule(profileId, existingId!!, -1)
                            graph.controller.markPolicyChanged()
                        }
                    }, enabled = position > 0)
                    Spacer(Modifier.width(8.dp))
                    RowAction("下移", onClick = {
                        scope.launch {
                            graph.policyStore.movePersonalRule(profileId, existingId!!, 1)
                            graph.controller.markPolicyChanged()
                        }
                    }, enabled = position < rules.size - 1)
                    Spacer(Modifier.weight(1f))
                    RowAction("删除规则", onClick = { confirmDelete = true }, color = c.red)
                }
            } else {
                RowDivider(Modifier.padding(horizontal = 20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    RowAction("删除规则", onClick = { confirmDelete = true }, color = c.red)
                }
            }
        }
    }

    PrimaryButton(
        text = if (editing) "保存修改" else "保存规则",
        busy = busy,
        modifier = Modifier.padding(top = 16.dp),
        onClick = {
            val normalized = normalizeRuleValue(type, value)
            if (normalized == null) {
                error = when (type) {
                    RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6 -> "请输入有效 IP 或 CIDR 网段，如 1.2.3.4 或 10.0.0.0/8"
                    RuleTypes.DOMAIN_KEYWORD -> "关键词不能为空或包含空格"
                    else -> "请输入有效域名，如 example.com"
                }
                return@PrimaryButton
            }
            if (!PolicyTargets.isValid(target)) return@PrimaryButton
            busy = true
            scope.launch {
                val rule = com.wisp.core.policy.PersonalRule(
                    id = existing?.id ?: ("pr_" + UUID.randomUUID().toString().replace("-", "").take(10)),
                    type = type,
                    value = normalized,
                    target = target,
                    enabled = enabled,
                )
                val ok = graph.policyStore.upsertPersonalRule(profileId, rule)
                busy = false
                if (ok) {
                    graph.controller.markPolicyChanged()
                    controller.close()
                } else {
                    error = "保存失败，请检查存储空间后重试"
                }
            }
        },
    )
    if (confirmDelete) {
        WispAlert(
            title = "删除个人规则",
            message = "删除「${existing?.value.orEmpty()}」后，该目标将按方案与其他规则处理。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                scope.launch {
                    graph.policyStore.deletePersonalRule(profileId, existingId ?: return@launch)
                    graph.controller.markPolicyChanged()
                    controller.close()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
