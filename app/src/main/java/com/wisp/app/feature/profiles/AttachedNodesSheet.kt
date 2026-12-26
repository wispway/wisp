package com.wisp.app.feature.profiles

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AttachableSource
import com.wisp.app.ui.ChoiceChip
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
import com.wisp.app.ui.WispAlert
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.Node
import com.wisp.core.policy.AttachedMissingPolicy
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.AttachedNodeUsage
import com.wisp.core.policy.PolicyTargets
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Cross-profile attached nodes manager (v1.6.0, full lifecycle management in v1.7.0):
 * - References individual nodes from other profiles without merging DNS, rules, groups, or credentials.
 * - Supports lossless in-place rebinding (both healthy & missing) keeping all rules/apps intact.
 * - Per-attached-node fail-closed anti-leak mode (`onMissing = REJECT`, default fallback to default proxy).
 * - Reverse usage inspection (rules, apps, network scene overrides) + read-only passive latency reuse.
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
    val scenesState by graph.networkSceneStore.state.collectAsStateWithLifecycle()
    val qualityState by graph.nodeQualityStore.state.collectAsStateWithLifecycle()
    val refs = policyState.policyFor(hostProfileId).attachedNodes

    var sources by remember { mutableStateOf<List<AttachableSource>>(emptyList()) }
    var resolution by remember { mutableStateOf(AttachedNodeResolution()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var expandedUsageId by remember { mutableStateOf<String?>(null) }
    var rebindTarget by remember { mutableStateOf<AttachedNodeRef?>(null) }
    var removeConfirm by remember { mutableStateOf<Pair<AttachedNodeRef, AttachedNodeUsage>?>(null) }

    LaunchedEffect(hostProfileId, refs, index) {
        loading = true
        sources = graph.repository.listAttachableSources(excludeProfileId = hostProfileId)
        resolution = graph.repository.resolveAttachedNodes(hostProfileId, refs)
        loading = false
    }

    fun passiveHealthText(sourceProfileId: String, sourceNodeId: String): String? {
        @Suppress("UNUSED_VARIABLE")
        val observed = qualityState
        val q = graph.nodeQualityStore.summary(sourceProfileId, sourceNodeId)
        if (q.sampleCount == 0) return null
        return q.warningLabel ?: q.medianLatencyMs?.let { "$it ms" }
    }

    fun saveRefs(next: List<AttachedNodeRef>, toast: String) {
        if (busy) return
        busy = true
        scope.launch {
            val outcome = graph.controller.policyCoordinator.setAttachedNodes(hostProfileId, next, refs)
            busy = false
            if (outcome.ok) {
                Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, outcome.message ?: "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun performRebind(target: AttachedNodeRef, src: AttachableSource, node: Node) {
        if (busy) return
        busy = true
        scope.launch {
            val outcome = graph.controller.policyCoordinator.rebindAttachedNode(
                profileId = hostProfileId,
                refId = target.id,
                newSourceProfileId = src.profileId,
                newNode = node,
                newSourceName = src.profileName,
                expectedRef = target,
            )
            busy = false
            if (outcome.ok) {
                rebindTarget = null
                Toast.makeText(context, "已指向「${node.name}」，原有规则与应用关系已保留", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, outcome.message ?: "替换失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleMissingPolicy(ref: AttachedNodeRef) {
        if (busy) return
        val nextPolicy = if (ref.onMissing == AttachedMissingPolicy.REJECT) {
            AttachedMissingPolicy.FALLBACK_DEFAULT
        } else {
            AttachedMissingPolicy.REJECT
        }
        busy = true
        scope.launch {
            val outcome = graph.controller.policyCoordinator.setAttachedMissingPolicy(
                profileId = hostProfileId,
                refId = ref.id,
                policy = nextPolicy,
                expectedRef = ref,
            )
            busy = false
            if (outcome.ok) {
                val msg = if (nextPolicy == AttachedMissingPolicy.REJECT) "已开启失效时拒绝连接（防泄漏）" else "已改为失效时回退默认代理"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, outcome.message ?: "修改失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun toggleNode(source: AttachableSource, node: Node) {
        val hash = AttachedNodeResolver.nodeParamHash(node)
        val existing = refs.firstOrNull {
            it.sourceProfileId == source.profileId && (it.sourceNodeId == node.id || (it.paramHash.isNotBlank() && it.paramHash == hash))
        }
        if (existing != null) {
            val usage = graph.controller.attachedNodes.usageOf(hostProfileId, existing.id)
            if (usage.isEmpty) {
                saveRefs(refs.filterNot { it.id == existing.id }, "已移除附加节点")
            } else {
                removeConfirm = existing to usage
            }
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

    // Inline lossless rebind picker mode
    rebindTarget?.let { target ->
        val currentName = resolution.resolved.firstOrNull { it.ref.id == target.id }?.sourceNodeName
            ?: target.cachedNodeName.ifBlank { target.sourceNodeId }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("替换节点指向", style = WispType.sheetTitle, color = c.ink)
                Text("原绑定：$currentName · 保留所有规则与应用", style = WispType.caption, color = c.mid)
            }
            RowAction("返回", onClick = { rebindTarget = null })
        }
        if (sources.isEmpty()) {
            SheetHint("当前没有其他可用配置来源")
        } else {
            sources.forEach { src ->
                GroupTitle(src.profileName, horizontal = 4.dp, top = 10.dp, bottom = 6.dp)
                SheetPanel {
                    src.nodes.forEachIndexed { idx, node ->
                        if (idx > 0) InsetDivider(16.dp)
                        val isSame = target.sourceProfileId == src.profileId && target.sourceNodeId == node.id
                        val health = passiveHealthText(src.profileId, node.id)
                        val sub = listOfNotNull(nodeProtocolLabel(node), health).joinToString(" · ")
                        SheetRow(
                            title = node.name,
                            subtitle = sub,
                            value = if (isSame) "当前" else null,
                            valueColor = c.accent,
                            onClick = if (isSame || busy) null else ({ performRebind(target, src, node) }),
                        )
                    }
                }
            }
        }
        return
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

    // 1. Currently attached references with lifecycle controls
    if (refs.isNotEmpty()) {
        GroupTitle("已附加 · ${refs.size}", horizontal = 4.dp, top = 4.dp, bottom = 6.dp)
        SheetPanel {
            refs.forEachIndexed { i, ref ->
                if (i > 0) InsetDivider(16.dp)
                val resolved = resolution.resolved.firstOrNull { it.ref.id == ref.id }
                val missing = resolution.missing.firstOrNull { it.ref.id == ref.id }
                val usage = remember(ref.id, policyState, scenesState) {
                    graph.controller.attachedNodes.usageOf(hostProfileId, ref.id)
                }
                val failClosed = ref.onMissing == AttachedMissingPolicy.REJECT
                val health = resolved?.let { passiveHealthText(it.ref.sourceProfileId, it.ref.sourceNodeId) }
                val expanded = expandedUsageId == ref.id

                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            val subText = if (missing != null) {
                                val fallbackDesc = if (failClosed) "已按防泄漏拒绝连接" else "规则安全回退默认代理"
                                "${missing.reason} · $fallbackDesc"
                            } else {
                                listOfNotNull(
                                    "来源 · ${resolved?.sourceProfileName ?: ref.cachedSourceName}",
                                    health,
                                ).joinToString(" · ")
                            }
                            Text(
                                subText,
                                style = WispType.caption,
                                color = if (missing != null) c.warn else c.mid,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // Reverse usage line (expandable when referenced by rules / apps / scenes)
                    usage.conciseSummary()?.let { summary ->
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expandedUsageId = if (expanded) null else ref.id }
                                .padding(start = 17.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "已关联 $summary",
                                style = WispType.caption,
                                color = c.accent,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (expanded) WispIcons.ChevronUp else WispIcons.ChevronDown,
                                contentDescription = if (expanded) "收起引用" else "展开引用",
                                tint = c.mid,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (expanded) {
                            Column(
                                modifier = Modifier.padding(start = 17.dp, top = 4.dp, bottom = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                usage.personalRules.take(8).forEach { r ->
                                    Text("· 规则：${r.value}", style = WispType.caption, color = c.mid)
                                }
                                if (usage.personalRules.size > 8) {
                                    Text("· 另有 ${usage.personalRules.size - 8} 条规则", style = WispType.caption, color = c.quiet)
                                }
                                usage.appPackages.take(6).forEach { pkg ->
                                    Text("· 应用：$pkg", style = WispType.caption, color = c.mid)
                                }
                                if (usage.appPackages.size > 6) {
                                    Text("· 另有 ${usage.appPackages.size - 6} 个应用", style = WispType.caption, color = c.quiet)
                                }
                                usage.sceneApps.take(4).forEach { (scene, pkg) ->
                                    Text("· 场景「$scene」：$pkg", style = WispType.caption, color = c.mid)
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(9.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 17.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (sources.isNotEmpty()) {
                            ChoiceChip(
                                text = if (missing != null) "重新绑定" else "替换指向",
                                selected = missing != null,
                                onClick = { if (!busy) rebindTarget = ref },
                            )
                        }
                        ChoiceChip(
                            text = if (failClosed) "失效拒绝 · 开" else "失效拒绝",
                            selected = failClosed,
                            onClick = { if (!busy) toggleMissingPolicy(ref) },
                        )
                        Spacer(Modifier.weight(1f))
                        RowAction(
                            text = "移除",
                            color = c.red,
                            enabled = !busy,
                            onClick = {
                                if (usage.isEmpty) {
                                    saveRefs(refs.filterNot { it.id == ref.id }, "已移除附加节点")
                                } else {
                                    removeConfirm = ref to usage
                                }
                            },
                        )
                    }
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
                    val health = passiveHealthText(src.profileId, node.id)
                    val sub = listOfNotNull(nodeProtocolLabel(node), health).joinToString(" · ")
                    SheetRow(
                        title = node.name,
                        subtitle = sub,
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

    // Safe removal confirmation when rules/apps still reference this attached node
    removeConfirm?.let { (ref, usage) ->
        val name = resolution.resolved.firstOrNull { it.ref.id == ref.id }?.sourceNodeName
            ?: ref.cachedNodeName.ifBlank { ref.sourceNodeId }
        val summary = usage.conciseSummary().orEmpty()
        WispAlert(
            title = "移除附加节点",
            message = "「$name」仍关联 $summary。移除后将自动把这些规则与应用迁移为默认代理。",
            confirmText = "迁移并移除",
            danger = true,
            onConfirm = {
                removeConfirm = null
                busy = true
                scope.launch {
                    val outcome = graph.controller.policyCoordinator.migrateAndRemoveAttachedNode(
                        profileId = hostProfileId,
                        refId = ref.id,
                        replacementTarget = PolicyTargets.PROXY,
                        expectedRef = ref,
                    )
                    busy = false
                    if (outcome.ok) {
                        Toast.makeText(context, "已迁移至默认代理并移除", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, outcome.message ?: "移除失败", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = { removeConfirm = null },
        )
    }
}
