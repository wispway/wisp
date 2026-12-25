package com.wisp.app.feature.settings

import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisActionKind
import com.wisp.app.data.DiagnosisContext
import com.wisp.app.data.DiagnosisKind
import com.wisp.app.data.DiagnosisReport
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.ProfileSummary
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Contextual, exception-driven diagnosis sheet launched straight from Home when an issue occurs.
 * Invisible when healthy; classifies root cause into one plain-language judgment + one direct action.
 */
@Composable
fun QuickDiagnosisSheet(
    graph: AppGraph,
    config: WispConfig?,
    summary: ProfileSummary?,
    controller: SheetController,
    onSwitchNode: () -> Unit,
    onRefreshSubscription: () -> Unit,
    onRetryConnect: () -> Unit,
    onOpenProfiles: () -> Unit,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()

    var running by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf("准备检查") }
    var report by remember { mutableStateOf<DiagnosisReport?>(null) }
    var detailsExpanded by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun buildContext(): DiagnosisContext {
        val nowSec = System.currentTimeMillis() / 1000L
        val info = summary?.userinfo
        return DiagnosisContext(
            isSubscription = !summary?.sourceUrl.isNullOrBlank(),
            subscriptionExpired = info?.hasExpire == true && (info.expireEpochSec ?: Long.MAX_VALUE) <= nowSec,
            subscriptionExhausted = info?.hasQuota == true && info.exhausted,
            canSwitchNode = (config?.nodes?.size ?: 0) > 1,
        )
    }

    fun startCheck() {
        job?.cancel()
        running = true
        report = null
        progress = "检查本机网络"
        job = scope.launch {
            try {
                val st = graph.controller.state.value
                val active = graph.controller.activeProxyForDiagnostics()
                val proxy = when {
                    st.mode == ProxyMode.DIRECT -> DiagnosticsProxy.Direct
                    st.phase != ConnPhase.CONNECTED -> DiagnosticsProxy.Disconnected
                    active == null -> DiagnosticsProxy.Unknown
                    else -> DiagnosticsProxy.Node(active.nodeId, active.name)
                }
                report = graph.diagnosticsRunner.run(proxy, buildContext()) { progress = it }
            } catch (_: CancellationException) {
                // Sheet closed or restarted
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(Unit) { startCheck() }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    SheetHeader(title = "异常排查", controller = controller)

    if (running) {
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallSpinner(size = 18.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("正在定位原因", style = WispType.bodyStrong, color = c.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(progress, style = WispType.caption, color = c.mid)
                }
            }
        }
        return
    }

    val res = report ?: return
    val tone = when (res.kind) {
        DiagnosisKind.HEALTHY -> StatusTone.ACCENT
        DiagnosisKind.DISCONNECTED, DiagnosisKind.SITE_RESTRICTED -> StatusTone.WARN
        else -> StatusTone.DANGER
    }

    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tone = tone, size = 8.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    res.headline,
                    style = WispType.bodyStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
            }
            if (!res.detailLine.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(res.detailLine, style = WispType.label, color = c.mid, lineHeight = 20.sp)
            }
        }
    }

    val primaryAction: (() -> Unit)? = when (res.actionKind) {
        DiagnosisActionKind.SWITCH_NODE -> {
            { controller.close(); onSwitchNode() }
        }
        DiagnosisActionKind.REFRESH_SUBSCRIPTION -> {
            { controller.close(); onRefreshSubscription() }
        }
        DiagnosisActionKind.RETRY_CONNECT -> {
            {
                if (state.phase == ConnPhase.CONNECTED) {
                    controller.close()
                    onRetryConnect()
                } else {
                    startCheck()
                }
            }
        }
        DiagnosisActionKind.OPEN_PROFILES -> {
            { controller.close(); onOpenProfiles() }
        }
        DiagnosisActionKind.OPEN_DNS_SETTINGS -> {
            { startCheck() }
        }
        DiagnosisActionKind.NONE -> null
    }

    if (primaryAction != null && !res.actionLabel.isNullOrBlank()) {
        Spacer(Modifier.height(12.dp))
        PrimaryButton(text = res.actionLabel, onClick = primaryAction)
    }

    Spacer(Modifier.height(10.dp))
    SheetPanel {
        SheetRow(
            title = "检查明细",
            value = if (detailsExpanded) "收起" else "${res.checks.count { it.status == CheckStatus.OK }}/${res.checks.count { it.status != CheckStatus.SKIPPED }} 通过",
            trailing = {
                Icon(
                    if (detailsExpanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                    contentDescription = null,
                    tint = c.mid,
                    modifier = Modifier.size(16.dp),
                )
            },
            onClick = { detailsExpanded = !detailsExpanded },
        )
        if (detailsExpanded) {
            res.checks.filter { it.status != CheckStatus.SKIPPED }.forEach { item ->
                InsetDivider(16.dp)
                val statusColor = when (item.status) {
                    CheckStatus.OK -> c.accent
                    CheckStatus.WARN -> c.warn
                    CheckStatus.FAIL -> c.red
                    CheckStatus.SKIPPED -> c.mid
                }
                val statusText = when (item.status) {
                    CheckStatus.OK -> "正常"
                    CheckStatus.WARN -> "异常"
                    CheckStatus.FAIL -> "未通过"
                    CheckStatus.SKIPPED -> "跳过"
                }
                SheetRow(
                    title = item.label,
                    subtitle = item.detail,
                    value = statusText,
                    valueColor = statusColor,
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowAction("重新检查", onClick = { startCheck() })
        Spacer(Modifier.weight(1f))
        if (state.phase == ConnPhase.CONNECTED && res.kind == DiagnosisKind.HEALTHY) {
            RowAction("立即恢复状态", onClick = {
                graph.controller.recoverNow()
                controller.close()
            })
        }
    }
}
