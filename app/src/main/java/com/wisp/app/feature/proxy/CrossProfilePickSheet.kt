package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.MemberPick
import com.wisp.app.data.NodePickResult
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.WispType
import com.wisp.core.compile.ProxyMode
import kotlinx.coroutines.launch

/** Cross-source target confirmed once before switching source (PRD §3.8 A, CONTRACT §13.1–13.2). */
data class CrossPickTarget(
    val profileId: String,
    val profileName: String,
    val groupId: String,
    val groupName: String,
    val nodeId: String,
    val nodeName: String,
    val paramHash: String,
    val requireDefault: Boolean = true,
)

/** Pure impact wording for the one-time cross-source confirmation (also unit-tested). */
fun crossPickImpactText(live: Boolean, directMode: Boolean): String = buildString {
    if (live) {
        append("将切换规则与 DNS，现有连接可能中断。")
    } else {
        append("仅保存选择，不会自动连接。")
    }
    if (directMode) append("保持直连模式。")
}

/**
 * Single confirmation sheet for choosing a node from another source. Awaits [RunController.pickGroupMember]
 * so checkmarks, persistent selection and source identity only change on real success; failures stay
 * in place with an inline reason and never drop the user into a half-switched state.
 */
@Composable
fun CrossProfilePickSheet(
    graph: AppGraph,
    target: CrossPickTarget,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val fromId = remember(target) { index.currentId }
    val fromName = state.runningProfileName
        ?: index.profiles.firstOrNull { it.id == index.currentId }?.name
        ?: "未选配置"
    val live = state.phase == ConnPhase.CONNECTED
    val directMode = (state.activeMode ?: state.mode) == ProxyMode.DIRECT
    val sourceStillExists = index.profiles.any { it.id == target.profileId }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = "切换来源", controller = controller)
    SheetPanel {
        SheetRow(title = "当前来源", value = fromName)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "新来源", value = target.profileName)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(
            title = "选择",
            subtitle = target.nodeName,
            value = target.groupName,
        )
    }
    SheetHint(crossPickImpactText(live, directMode))
    val stale = !sourceStillExists || index.currentId != fromId
    val failText = when {
        !sourceStillExists -> "来源已删除，请重选"
        !busy && stale -> "当前配置已变更，请重选"
        else -> error
    }
    if (failText != null) {
        Text(
            failText,
            style = WispType.label,
            color = c.warn,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        )
    }
    Spacer(Modifier.height(12.dp))
    PrimaryButton(
        text = when {
            busy -> if (live) "切换中…" else "保存中…"
            stale -> "返回重选"
            else -> if (live) "切换并选择" else "确认切换"
        },
        busy = busy,
        enabled = !busy,
        onClick = {
            if (stale) controller.close() else if (!busy) scope.launch {
                busy = true
                error = null
                val result = graph.controller.pickGroupMember(
                    MemberPick(
                        target.profileId, target.groupId, target.nodeId, target.paramHash,
                        requireDefault = target.requireDefault, fromProfileId = fromId,
                    ),
                )
                busy = false
                when (result) {
                    is NodePickResult.Success -> controller.close()
                    is NodePickResult.Failed -> error = result.reason
                }
            }
        },
    )
}
