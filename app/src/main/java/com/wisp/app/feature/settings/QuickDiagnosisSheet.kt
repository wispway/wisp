package com.wisp.app.feature.settings

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisActionKind
import com.wisp.app.data.DiagnosisKind
import com.wisp.app.data.DiagnosisReport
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
import kotlinx.coroutines.CancellationException

/**
 * Contextual, exception-driven diagnosis sheet launched straight from Home when an issue occurs.
 * Invisible when healthy; classifies root cause into one plain-language judgment + one direct action.
 */
@Composable
fun QuickDiagnosisSheet(
    graph: AppGraph,
    controller: SheetController,
    onSwitchNode: () -> Unit,
    onRefreshSubscription: () -> Unit,
    onOpenProfiles: () -> Unit,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val nodeId = graph.controller.activeProxyForDiagnostics()?.nodeId

    var running by remember { mutableStateOf(true) }
    var progress by remember { mutableStateOf("准备检查") }
    var report by remember { mutableStateOf<DiagnosisReport?>(null) }
    var detailsExpanded by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var settingsUnavailable by remember { mutableStateOf(false) }
    val window by graph.connections.window.collectAsStateWithLifecycle()
    val session = listOf(state.phase, state.runningProfileId, window, nodeId, state.activeMode)
    val openedFor = remember { session }

    LaunchedEffect(session, state.recovery.networkLabel, attempt) {
        if (session != openedFor || state.phase != ConnPhase.CONNECTED) {
            controller.close()
            return@LaunchedEffect
        }
        running = true
        report = null
        detailsExpanded = false
        settingsUnavailable = false
        progress = "检查本机网络"
        report = try {
            graph.diagnoseCurrent { progress = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        running = false
    }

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

    val res = report
    if (res == null) {
        Text("检查未完成", style = WispType.label, color = c.mid)
        RowAction("重新检查", onClick = { attempt++ })
        return
    }
    val tone = when (res.kind) {
        DiagnosisKind.HEALTHY -> StatusTone.SUCCESS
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
                controller.close()
                graph.controller.recoverNow()
            }
        }
        DiagnosisActionKind.OPEN_PROFILES -> {
            { controller.close(); onOpenProfiles() }
        }
        DiagnosisActionKind.OPEN_NETWORK_SETTINGS -> {
            {
                settingsUnavailable = runCatching { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    .recoverCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }.isFailure
            }
        }
        DiagnosisActionKind.NONE -> null
    }

    if (primaryAction != null && !res.actionLabel.isNullOrBlank()) {
        Spacer(Modifier.height(12.dp))
        PrimaryButton(text = res.actionLabel, onClick = primaryAction)
        if (settingsUnavailable) Text("请在系统设置中检查网络", style = WispType.caption, color = c.mid)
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

    RowAction("重新检查", onClick = { attempt++ })
}
