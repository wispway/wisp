package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.CrossNodeHit
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.GroupStrategy
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetHint
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.launch

/**
 * Strategy chooser for multi-node SELECT groups (PRD §3.6 B). Single-node groups and kernel
 * url-test groups never open this sheet; strategy state is separate from group membership.
 */
@Composable
fun GroupStrategySheet(
    graph: AppGraph,
    config: WispConfig,
    group: Group,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val strategies by graph.groupStrategyStore.flow.collectAsStateWithLifecycle<Map<String, GroupStrategy>?>(initialValue = null)
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle<AppSettings?>(initialValue = null)
    val state by graph.controller.state.collectAsStateWithLifecycle()
    SheetHeader(
        title = group.name,
        subtitle = "优先级或优选模式下，手选节点将切回手动模式",
        controller = controller,
    )

    val nodeMembers = group.members.filter { m -> config.nodes.any { it.id == m } }.distinct()
    if (group.type != GroupType.SELECT || nodeMembers.size < 2) {
        SheetHint("仅包含多个节点的策略组支持分组策略")
        return
    }

    // Do not display a checked inherited strategy while DataStore is still loading an explicit override.
    val globalEnabled = settings?.autoFailover ?: return
    val key = GroupStrategy.keyFor(config.id, group.id)
    val stored = (strategies ?: return)[key] ?: GroupStrategy()

    val kernelSelected = state.groups.firstOrNull { it.tag == group.id }?.selected
    val currentNodeId = DefaultProxyResolver.resolveNodeDown(config, state.groups, emptyMap(), kernelSelected ?: group.members.firstOrNull())
    val priority = GroupStrategy.sanitizedPriority(stored.priorityIds, nodeMembers)

    fun save(next: GroupStrategy) {
        scope.launch {
            graph.controller.setGroupStrategy(config.id, group.id, next)
        }
    }

    fun move(index: Int, delta: Int) {
        val to = index + delta
        if (to !in priority.indices) return
        val nextList = priority.toMutableList().apply { add(to, removeAt(index)) }
        save(stored.copy(mode = GroupStrategy.MODE_FALLBACK, priorityIds = nextList))
    }

    SheetPanel {
        val options = listOf(
            GroupStrategy.MODE_INHERIT to if (globalEnabled) "节点异常自动切换已开启，失联时切换到实测可用的备用节点"
                else "节点异常自动切换已关闭，此组不会自动切换",
            GroupStrategy.MODE_MANUAL to "不自动切换，不受全局开关影响",
            GroupStrategy.MODE_FALLBACK to "按顺序切换，恢复后优先切回靠前节点",
            GroupStrategy.MODE_AUTO to "优先使用延迟更低的可用节点",
        )
        options.forEachIndexed { i, (mode, sub) ->
            if (i > 0) InsetDivider(16.dp)
            SheetRow(
                title = GroupStrategy.label(mode),
                subtitle = sub,
                checked = stored.mode == mode,
                onClick = {
                    if (mode == stored.mode) return@SheetRow
                    when (mode) {
                        GroupStrategy.MODE_INHERIT -> save(GroupStrategy())
                        GroupStrategy.MODE_MANUAL -> save(GroupStrategy.manual())
                        GroupStrategy.MODE_FALLBACK -> {
                            // Seed priority with the current node first so enabling fallback never jumps unexpectedly.
                            val seed = GroupStrategy.sanitizedPriority(listOfNotNull(currentNodeId) + stored.priorityIds, nodeMembers)
                            save(stored.copy(mode = mode, priorityIds = seed))
                        }
                        else -> save(stored.copy(mode = mode))
                    }
                },
            )
        }
    }

    if (stored.mode == GroupStrategy.MODE_FALLBACK) {
        Spacer(Modifier.height(12.dp))
        Text("切换优先级顺序", style = WispType.bodyStrong, color = c.ink, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        SheetPanel {
            priority.forEachIndexed { index, nodeId ->
                val node = config.nodes.firstOrNull { it.id == nodeId } ?: return@forEachIndexed
                if (index > 0) InsetDivider(16.dp)
                SheetRow(
                    title = "${index + 1}. ${node.name}",
                    subtitle = node.server,
                    trailing = {
                        IconTool(
                            WispIcons.Up,
                            "上移 ${node.name}",
                            onClick = { move(index, -1) },
                            enabled = index > 0,
                            tint = if (index > 0) c.mid else c.quiet,
                        )
                        IconTool(
                            WispIcons.Down,
                            "下移 ${node.name}",
                            onClick = { move(index, 1) },
                            enabled = index < priority.lastIndex,
                            tint = if (index < priority.lastIndex) c.mid else c.quiet,
                        )
                    },
                )
            }
        }
    }
}

@Composable
fun CrossProfileSwitchSheet(
    graph: AppGraph,
    hit: CrossNodeHit,
    controller: SheetController,
) {
    val groupId = hit.targetGroupId
    if (groupId == null) {
        // Nodes outside any direct SELECT group never promise an ineffective switch-only choice.
        NodeDetailSheet(graph, hit.profileId, hit.node.id, controller)
        return
    }
    CrossProfilePickSheet(
        graph = graph,
        target = CrossPickTarget(
            profileId = hit.profileId,
            profileName = hit.profileName,
            groupId = groupId,
            groupName = hit.targetGroupName ?: groupId,
            requireDefault = hit.targetsDefault,
            nodeId = hit.node.id,
            nodeName = hit.node.name,
            paramHash = com.wisp.app.data.nodeParamHash(hit.node),
        ),
        controller = controller,
    )
}
