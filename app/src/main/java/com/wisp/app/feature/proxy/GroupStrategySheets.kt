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
        subtitle = "分组选择策略 · 仅当前运行生效，不改订阅本身",
        controller = controller,
    )

    if (group.type != GroupType.SELECT || nodeMembers.size < 2) {
        SheetHint("只有包含多个代理节点的手选策略组需要分组策略。")
        return
    }

    SheetPanel {
        val options = listOf(
            Triple(GroupStrategy.MODE_MANUAL, "手动选择", "完全按你的选择，不做后台自动切换"),
            Triple(GroupStrategy.MODE_FALLBACK, "优先级故障转移", "按优先级顺序使用；当前节点连续 2 轮失败才切走，高优先级连续 2 轮恢复后切回"),
            Triple(GroupStrategy.MODE_AUTO, "延迟自动优选", "多目标延迟优选，新节点需领先超过 ${GroupStrategy.DEFAULT_TOLERANCE_MS}ms 容差才切换，减少来回抖动"),
        )
        options.forEachIndexed { i, (mode, title, sub) ->
            if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = title,
                subtitle = sub,
                checked = stored.mode == mode,
                onClick = {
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
        SheetHint("优先级按节点身份保存：重命名或同名节点重排不会串位；已删除节点会自动跳过。恢复后切回高优先级需连续 2 轮探测成功。")
    }

    SheetHint(
        "手动点选任意成员会切回「手动选择」并作为持久手选保存；优先级与自动优选切换只改运行时选择，内部重载后仍保持，重连应用时恢复你保存的手选或上次持久手选。若全部成员暂时不可达，保持当前选择绝不改走直连。" +
            (if (state.phase == ConnPhase.CONNECTED) "" else "\n当前未连接：分组策略已保存，连接后将按策略确认健康状态。"),
    )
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

    SheetHeader(title = "跨订阅切换确认", subtitle = "确认后再切换，不会静默替换你的当前配置", controller = controller)
    SheetPanel {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("来源影响", style = WispType.caption, color = c.quiet)
            Spacer(Modifier.height(8.dp))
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
    SheetHint(
        if (live) {
            "切换影响：当前 VPN 保持开启，但运行配置会从「$fromName」切换到「${hit.profileName}」，业务规则、DNS 与默认代理由新配置接管。事务会先编译并检查新配置再提交；若新配置失败会自动恢复原配置，不会留下半截切换。"
        } else {
            "当前未连接：将把当前配置设为「${hit.profileName}」并保存目标节点选择，下次手动连接时生效。"
        },
    )
    Spacer(Modifier.height(12.dp))
    PrimaryButton(
        text = if (hit.targetGroupId != null) (if (live) "切换配置并选入该节点" else "切换并保存选择") else "仅切换到此配置",
        onClick = {
            graph.controller.selectProfileWithTarget(hit.profileId, hit.targetGroupId, hit.node.id)
            controller.close()
        },
    )
}
