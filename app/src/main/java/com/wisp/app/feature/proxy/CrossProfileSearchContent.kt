package com.wisp.app.feature.proxy

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.CrossNodeHit
import com.wisp.app.data.CrossProfileEntry
import com.wisp.app.data.CrossProfileSearch
import com.wisp.app.ui.Chevron
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.app.ui.pressFeedback
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Unified cross-subscription search results (PRD §3.6 B). Results keep source profile labels and never
 * merge profiles; tapping a result from another profile confirms impact before switching.
 */
@Composable
fun CrossProfileSearchContent(
    graph: AppGraph,
    currentConfig: WispConfig,
    query: String,
    sheets: SheetController,
) {
    val c = LocalWispColors.current
    val index by graph.repository.index.collectAsStateWithLifecycle()

    var catalog by remember { androidx.compose.runtime.mutableStateOf<List<CrossProfileEntry>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(index.profiles, currentConfig.id) {
        catalog = withContext(Dispatchers.IO) {
            index.profiles.mapNotNull { summary ->
                if (summary.id == currentConfig.id) {
                    CrossProfileEntry(summary.id, summary.name, currentConfig, isCurrent = true)
                } else {
                    graph.repository.loadProfile(summary.id)?.config?.let { cfg ->
                        CrossProfileEntry(summary.id, summary.name, cfg, isCurrent = false)
                    }
                }
            }
        }
    }
    val hits = remember(catalog, query, index.currentId) {
        CrossProfileSearch.search(catalog, query, allProfiles = true, currentProfileId = index.currentId)
    }

    com.wisp.app.ui.GroupTitle(
        "跨订阅结果 · ${hits.size} 个（来自 ${hits.map { it.profileId }.distinct().size} 份配置）",
        Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
    )
    Panel(padding = PaddingValues(0.dp)) {
        when {
            catalog.isEmpty() && index.profiles.isNotEmpty() -> {
                Text("正在读取订阅节点…", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
            hits.isEmpty() -> {
                Text("全部配置中都没有匹配「${query.trim()}」的节点", style = WispType.label, color = c.mid, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
            else -> {
                hits.forEachIndexed { i, hit ->
                    if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                    CrossHitRow(
                        hit = hit,
                        onClick = {
                            when {
                                hit.targetGroupId == null -> sheets.open(SheetSpec("node-${hit.identityKey}") { ctl ->
                                    NodeDetailSheet(graph, hit.profileId, hit.node.id, ctl)
                                })
                                hit.isCurrentProfile -> graph.controller.selectGroupMember(hit.targetGroupId, hit.node.id)
                                else -> sheets.open(SheetSpec("cross-switch-${hit.identityKey}") { ctl ->
                                    CrossProfileSwitchSheet(graph, hit, ctl)
                                })
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CrossHitRow(hit: CrossNodeHit, onClick: () -> Unit) {
    val c = LocalWispColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .pressFeedback(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(hit.node.name, style = WispType.bodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(hit.profileName, style = WispType.caption, color = c.accent, maxLines = 1)
            }
            Spacer(Modifier.width(0.dp).heightIn(min = 3.dp))
            Text(
                buildString {
                    append(nodeProtocolLabel(hit.node))
                    append(" · ")
                    append(if (hit.targetGroupName != null) "可入组：${hit.targetGroupName}" else "仅可切配置")
                },
                style = WispType.caption,
                color = c.mid,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (hit.isCurrentProfile) {
            Text("本配置", style = WispType.caption, color = c.mid)
        } else {
            Box(contentAlignment = Alignment.CenterEnd) { Chevron() }
        }
    }
}
