package com.wisp.app.feature.connections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTime
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Create a temporary exception from a confirmed connection target (PRD §3.6 C).
 * Only commits after kernel applyReload succeeds; failure keeps the original rule and shows inline reason.
 */
@Composable
fun TemporaryExceptionSheet(
    graph: AppGraph,
    profileId: String,
    config: WispConfig?,
    hostValue: String,
    initialTarget: String,
    actualRouteLabel: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    var target by remember { mutableStateOf(initialTarget) }
    var durationMs by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val liveRule = state.phase == ConnPhase.CONNECTED && (state.activeMode ?: state.mode) == ProxyMode.RULE &&
        state.runningProfileId == profileId
    val hostOnly = TemporaryRules.extractHost(hostValue)
    val preview = hostOnly?.let { h ->
        val isIp = com.wisp.core.policy.parseIpAddress(h) != null
        when {
            isIp && !TemporaryRules.isFakeIpHost(h) -> {
                val b = com.wisp.core.policy.parseIpAddress(h)!!
                val cidr = runCatching { java.net.InetAddress.getByAddress(b).hostAddress }.getOrNull()
                (if (b.size == 4) "$cidr/32" else "$cidr/128") to "精确 IP（单个地址）"
            }
            !isIp -> (h.lowercase().removeSuffix(".") to "精确域名（不含子域名）")
            else -> null
        }
    }
    val previewValue = preview?.first.orEmpty()

    SheetHeader(
        title = "新建临时例外",
        subtitle = preview?.second ?: "目标不可用于建规则",
        controller = controller,
    )
    SheetPanel {
        SheetRow(title = "精确匹配", value = preview?.first ?: "无效目标")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "生效配置", value = config?.name ?: state.runningProfileName ?: "当前配置")
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "当前实际走向", value = actualRouteLabel)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "匹配顺序", value = "广告过滤后 · 个人规则前")
    }

    GroupTitle("临时走向", Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            Targets.DIRECT to "直连",
            PolicyTargets.PROXY to "代理",
            Targets.REJECT to "拒绝",
        ).forEach { (v, label) ->
            ChoiceChip(text = label, selected = target == v, onClick = { target = v }, enabled = !busy)
        }
    }
    Text(
        if (target == PolicyTargets.PROXY) "代理指向默认代理（按当前分组选择出站），不改你的持久手选。" else "只改变该精确目标的新建连接去向。",
        style = WispType.caption,
        color = c.mid,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp),
    )

    GroupTitle("有效期", Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        listOf<Pair<String, Long?>>(
            "本次会话" to null,
            "1 分钟" to 60_000L,
            "10 分钟" to 600_000L,
            "30 分钟" to 1_800_000L,
        ).forEach { (label, dur) ->
            ChoiceChip(text = label, selected = durationMs == dur, onClick = { durationMs = dur }, enabled = !busy)
        }
    }
    SheetHint(
        "默认限本次 VPN 会话：切网恢复、策略调整等内部重载不会清除，手动断开或重新连接后失效；限时项按到期时间失效，重启不延长。" +
            "临时例外只作用于新建连接，不会自动断开你正在看的这条连接；如需立即重连可在详情里手动关闭原连接。" +
            (if (!liveRule) "\n当前未处于已连接的规则模式：临时例外只在规则模式下创建并生效。" else ""),
    )
    if (error != null) {
        Text(
            error!!,
            style = WispType.label,
            color = c.red,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        )
    }
    Spacer(Modifier.height(10.dp))
    PrimaryButton(
        text = if (busy) "正在应用…" else "确认并应用到新连接",
        enabled = !busy && liveRule && preview != null,
        onClick = {
            if (busy) return@PrimaryButton
            busy = true
            error = null
            scope.launch {
                val res = graph.controller.temporaryCoordinator?.create(
                    profileId = profileId,
                    hostValue = hostOnly.orEmpty(),
                    target = target,
                    durationMs = durationMs,
                )
                busy = false
                if (res?.ok == true) controller.close() else error = res?.message ?: "操作失败"
            }
        },
    )
}

/**
 * Active temporary rules for a profile (or matching a specific target value), with revoke and
 * convert-to-permanent. Shown on both the rules tab and connection detail.
 */
@Composable
fun TemporaryRuleListPanel(
    graph: AppGraph,
    profileId: String,
    config: WispConfig?,
    modifier: Modifier = Modifier,
    onlyValue: String? = null,
    showTitle: Boolean = true,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val rawItems by graph.temporaryRuleStore.items.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(2_000L)
        }
    }
    var busyId by remember { mutableStateOf<String?>(null) }
    var opError by remember { mutableStateOf<String?>(null) }

    val token = graph.temporaryRuleStore.currentSessionToken()
    val active = remember(rawItems, profileId, token, now / 2000, onlyValue) {
        rawItems.filter { item ->
            item.profileId == profileId && !item.isExpired(now) &&
                (item.expiresAtMs != null || item.sessionId == token) &&
                (onlyValue == null || item.value.equals(onlyValue, ignoreCase = true))
        }
    }
    if (active.isEmpty() && onlyValue != null) return

    if (showTitle) {
        GroupTitle("临时例外 · ${active.size}", modifier = modifier.padding(start = 0.dp, top = 14.dp, bottom = 6.dp))
    }
    if (active.isEmpty()) {
        Text(
            "当前没有生效中的临时例外。可在「连接 → 活动连接」点开一条连接后临时改一次。",
            style = WispType.caption,
            color = c.mid,
            modifier = modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
        return
    }
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(0.dp), modifier = modifier.padding(top = 4.dp)) {
        active.forEachIndexed { idx, item ->
            if (idx > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(item.value, style = WispType.bodyStrong.copy(fontWeight = FontWeight.Medium), color = c.ink, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text("临时${TemporaryRules.targetLabel(item.target)}", style = WispType.label, color = c.accent)
                }
                Spacer(Modifier.height(4.dp))
                val scopeText = when (val exp = item.expiresAtMs) {
                    null -> "本次 VPN 会话"
                    else -> "限时 · ${formatTime(exp)} 到期"
                }
                Text(
                    "$scopeText · ${if (item.type == RuleTypes.DOMAIN) "精确域名" else "精确 IP"}",
                    style = WispType.caption,
                    color = c.mid,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RowAction(
                        "撤销",
                        onClick = {
                            if (busyId != null) return@RowAction
                            busyId = item.id
                            opError = null
                            scope.launch {
                                val r = graph.controller.temporaryCoordinator?.revoke(item.id)
                                if (r?.ok != true) opError = r?.message ?: "撤销失败"
                                busyId = null
                            }
                        },
                        enabled = busyId == null,
                    )
                    Spacer(Modifier.width(20.dp))
                    RowAction(
                        if (busyId == item.id) "处理中…" else "转永久",
                        onClick = {
                            if (busyId != null) return@RowAction
                            busyId = item.id
                            opError = null
                            scope.launch {
                                val r = graph.controller.temporaryCoordinator?.convertToPermanent(item.id)
                                if (r?.ok != true) opError = r?.message ?: "转永久失败"
                                busyId = null
                            }
                        },
                        enabled = busyId == null && item.port == null,
                    )
                    Spacer(Modifier.weight(1f))
                    Text("仅规则模式", style = WispType.caption, color = c.quiet)
                }
            }
        }
    }
    if (opError != null) {
        Text(opError!!, style = WispType.label, color = c.red, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
    }
}
