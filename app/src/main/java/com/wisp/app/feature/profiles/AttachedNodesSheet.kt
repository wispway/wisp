package com.wisp.app.feature.profiles

import android.widget.Toast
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AttachableSource
import com.wisp.app.ui.GroupTitle
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.Node
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeResolver
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Cross-profile attached nodes manager (v1.6.0):
 * References individual nodes from other stored profiles without merging DNS, rules, groups,
 * or duplicating credentials. Attached nodes become selectable targets in personal rules and app routing.
 */
@Composable
fun AttachedNodesSheet(
    graph: AppGraph,
    hostProfileId: String,
    hostProfileName: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val policyState by graph.policyStore.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val refs = policyState.policyFor(hostProfileId).attachedNodes

    var sources by remember { mutableStateOf<List<AttachableSource>>(emptyList()) }
    var resolution by remember { mutableStateOf(AttachedNodeResolution()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(hostProfileId, refs, index) {
        loading = true
        sources = graph.repository.listAttachableSources(excludeProfileId = hostProfileId)
        resolution = graph.repository.resolveAttachedNodes(hostProfileId, refs)
        loading = false
    }

    fun saveRefs(next: List<AttachedNodeRef>, toast: String) {
        if (busy) return
        busy = true
        scope.launch {
            val outcome = graph.controller.policyCoordinator.setAttachedNodes(hostProfileId, next)
            busy = false
            if (outcome.ok) {
                Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, outcome.message ?: "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleNode(source: AttachableSource, node: Node) {
        val hash = AttachedNodeResolver.nodeParamHash(node)
        val existing = refs.firstOrNull {
            it.sourceProfileId == source.profileId && (it.sourceNodeId == node.id || (it.paramHash.isNotBlank() && it.paramHash == hash))
        }
        if (existing != null) {
            saveRefs(refs.filterNot { it.id == existing.id }, "已移除附加节点")
        } else {
            val newRef = AttachedNodeRef(
                id = UUID.randomUUID().toString().replace("-", "").take(10),
                sourceProfileId = source.profileId,
                sourceNodeId = node.id,
                paramHash = hash,
                cachedNodeName = node.name,
                cachedSourceName = source.profileName,
            )
            saveRefs(refs + newRef, "已附加「${node.name}」")
        }
    }

    SheetHeader(
        title = "附加节点",
        subtitle = hostProfileName,
        controller = controller,
    )

    if (loading && refs.isEmpty() && sources.isEmpty()) {
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallSpinner(size = 16.dp)
                Spacer(Modifier.width(10.dp))
                Text("正在读取可用来源…", style = WispType.label, color = c.mid)
            }
        }
        return
    }

    // 1. Currently attached references
    if (refs.isNotEmpty()) {
        GroupTitle("已附加 · ${refs.size}", horizontal = 4.dp, top = 4.dp, bottom = 6.dp)
        SheetPanel {
            refs.forEachIndexed { i, ref ->
                if (i > 0) InsetDivider(16.dp)
                val resolved = resolution.resolved.firstOrNull { it.ref.id == ref.id }
                val missing = resolution.missing.firstOrNull { it.ref.id == ref.id }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(
                        tone = if (missing != null) StatusTone.WARN else StatusTone.ACCENT,
                        size = 7.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            resolved?.sourceNodeName ?: ref.cachedNodeName.ifBlank { ref.sourceNodeId },
                            style = WispType.bodyStrong,
                            color = c.ink,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (missing != null) "${missing.reason} · 规则安全回退默认代理"
                            else "来源 · ${resolved?.sourceProfileName ?: ref.cachedSourceName}",
                            style = WispType.caption,
                            color = if (missing != null) c.warn else c.mid,
                        )
                    }
                    RowAction(
                        text = "移除",
                        color = c.red,
                        enabled = !busy,
                        onClick = { saveRefs(refs.filterNot { it.id == ref.id }, "已移除附加节点") },
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    } else {
        SheetHint("仅引用节点，不引入对方规则与 DNS")
    }

    // 2. Available other profiles & nodes
    if (sources.isEmpty()) {
        SheetHint("当前没有其他可用配置来源")
    } else {
        sources.forEach { src ->
            GroupTitle(src.profileName, horizontal = 4.dp, top = 12.dp, bottom = 6.dp)
            SheetPanel {
                src.nodes.forEachIndexed { idx, node ->
                    if (idx > 0) InsetDivider(16.dp)
                    val hash = remember(node) { AttachedNodeResolver.nodeParamHash(node) }
                    val attached = refs.any {
                        it.sourceProfileId == src.profileId &&
                            (it.sourceNodeId == node.id || (it.paramHash.isNotBlank() && it.paramHash == hash))
                    }
                    SheetRow(
                        title = node.name,
                        subtitle = nodeProtocolLabel(node),
                        trailing = {
                            Icon(
                                imageVector = if (attached) WispIcons.Check else WispIcons.PlusSmall,
                                contentDescription = if (attached) "已附加" else "附加",
                                tint = if (attached) c.accent else c.mid,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = { if (!busy) toggleNode(src, node) },
                    )
                }
            }
        }
    }
}
