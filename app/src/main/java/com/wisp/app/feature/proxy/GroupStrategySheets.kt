package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.wisp.app.data.CrossNodeHit
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.GroupStrategy
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowDivider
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
    val strategies by graph.groupStrategyStore.flow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val key = GroupStrategy.keyFor(config.id, group.id)
    val stored = strategies[key] ?: GroupStrategy()

    val nodeMembers = group.members.filter { m -> config.nodes.any { it.id == m } }
    val kernelSelected = state.groups.firstOrNull { it.tag == group.id }?.selected
    val currentNodeId = DefaultProxyResolver.resolveNodeDown(config, state.groups, emptyMap(), kernelSelected ?: group.members.firstOrNull())
    val priority = GroupStrategy.sanitizedPriority(stored.priorityIds, nodeMembers)

    fun save(next: GroupStrategy) {
        scope.launch {
            graph.groupStrategyStore.setStrategy(config.id, group.id, next)
            graph.controller.groupSelectionCoordinator?.notifyStrategyChanged()
        }
    }

    fun move(index: Int, delta: Int) {
        val to = index + delta
        if (to !in priority.indices) return
        val nextList = priority.toMutableList().apply { add(to, removeAt(index)) }
        save(stored.copy(mode = GroupStrategy.MODE_FALLBACK, priorityIds = nextList))
    }

    SheetHeader(
        title = group.name,
        subtitle = "手选节点将切回手动模式",
        controller = controller,
    )

    if (group.type != GroupType.SELECT || nodeMembers.size < 2) {
        SheetHint("只有包含多个代理节点的手选策略组需要分组策略。")
        return
    }

    SheetPanel {
        val options = listOf(
            Triple(GroupStrategy.MODE_MANUAL, "手动选择", "不自动切换"),
            Triple(GroupStrategy.MODE_FALLBACK, "优先级故障转移", "按顺序切换，恢复后优先使用靠前的节点"),
            Triple(GroupStrategy.MODE_AUTO, "延迟自动优选", "优先使用延迟更低的可用节点"),
        )
        options.forEachIndexed { i, (mode, title, sub) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = title,
                subtitle = sub,
                checked = stored.mode == mode,
                onClick = {
                    if (mode == stored.mode) return@SheetRow
                    when (mode) {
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
                if (index > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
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
    val c = LocalWispColors.current
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val fromName = state.runningProfileName ?: index.profiles.firstOrNull { it.id == (state.runningProfileId ?: index.currentId) }?.name ?: "当前未选配置"
    val live = state.phase == ConnPhase.CONNECTED

    SheetHeader(title = "切换配置", controller = controller)
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("当前配置：$fromName", style = WispType.label, color = c.mid)
            Spacer(Modifier.height(4.dp))
            Text("切换为：${hit.profileName}", style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("目标节点：${hit.node.name}", style = WispType.bodyStrong, color = c.accent)
            Spacer(Modifier.height(4.dp))
            Text(
                if (hit.targetGroupName != null) "选入策略组：${hit.targetGroupName}" else "该节点不在可手选的策略组内，仅切换配置",
                style = WispType.label,
                color = if (hit.targetGroupId != null) c.mid else c.warn,
            )
        }
    }
    if (live) SheetHint("将使用新配置的规则和 DNS，现有连接可能中断。")
    Spacer(Modifier.height(12.dp))
    PrimaryButton(
        text = if (hit.targetGroupId != null) (if (live) "切换配置并选入该节点" else "切换并保存选择") else "仅切换到此配置",
        onClick = {
            graph.controller.selectProfileWithTarget(hit.profileId, hit.targetGroupId, hit.node.id)
            controller.close()
        },
    )
}
