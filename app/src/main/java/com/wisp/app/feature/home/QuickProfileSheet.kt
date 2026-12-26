package com.wisp.app.feature.home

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.ProfileSummary
import com.wisp.app.feature.profiles.ImportKind
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.IconTool
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LaterButton
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.WispEmptyRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.app.ui.relativeTime

/**
 * Lightweight Surge-inspired profile switcher sheet opened from Dashboard's top-left pill (v2.0.0).
 * Keeps daily profile switching 1-tap fast while delegating full subscription management to [AppRoute.Profiles].
 */
@Composable
fun QuickProfileSheet(
    graph: AppGraph,
    controller: SheetController,
    onManageProfiles: (ImportKind?) -> Unit,
) {
    val c = LocalWispColors.current
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val state by graph.controller.state.collectAsStateWithLifecycle()

    SheetHeader(
        title = "切换配置",
        subtitle = if (index.profiles.isEmpty()) "尚未导入配置" else "${index.profiles.size} 份配置",
        controller = controller,
    )

    if (index.profiles.isEmpty()) {
        SheetPanel { WispEmptyRow("导入订阅、节点链接或配置文件后即可在这里切换") }
    } else {
        SheetPanel {
            index.profiles.forEachIndexed { i, p ->
                if (i > 0) InsetDivider(16.dp)
                val selected = p.id == index.currentId
                val isSub = !p.sourceUrl.isNullOrBlank()
                val upd = state.updates[p.id]
                val busy = upd?.busy == true
                SheetRow(
                    title = p.name,
                    subtitle = quickProfileSubtitle(p, isSub),
                    checked = selected,
                    trailing = if (isSub) {
                        {
                            if (busy) {
                                SmallSpinner(size = 16.dp, color = c.accent, modifier = Modifier.padding(horizontal = 8.dp))
                            } else {
                                IconTool(
                                    icon = WispIcons.Refresh,
                                    label = "更新 ${p.name}",
                                    onClick = { graph.controller.updateProfileFromUi(p.id) },
                                    tint = c.mid,
                                )
                            }
                        }
                    } else null,
                    onClick = {
                        if (!selected) graph.controller.selectProfile(p.id)
                        controller.close()
                    },
                )
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PrimaryButton(
            text = "导入配置",
            onClick = {
                controller.close()
                onManageProfiles(ImportKind.ADD)
            },
            modifier = Modifier.weight(1f),
        )
        LaterButton(
            text = "管理全部",
            onClick = {
                controller.close()
                onManageProfiles(null)
            },
            modifier = Modifier.weight(1f),
        )
    }
}

/** Quick pause duration selector opened from Dashboard top bar while connected. */
@Composable
fun QuickPauseSheet(
    graph: AppGraph,
    controller: SheetController,
) {
    SheetHeader(
        title = "临时暂停",
        subtitle = "暂停期间流量直连，到期后自动恢复代理",
        controller = controller,
    )
    SheetPanel {
        val options = listOf(
            "暂停 5 分钟" to 5 * 60_000L,
            "暂停 15 分钟" to 15 * 60_000L,
            "暂停 30 分钟" to 30 * 60_000L,
        )
        options.forEachIndexed { idx, (label, ms) ->
            if (idx > 0) InsetDivider(16.dp)
            SheetRow(
                title = label,
                onClick = {
                    controller.close()
                    graph.controller.pauseConnection(ms)
                },
            )
        }
    }
}

private fun quickProfileSubtitle(p: ProfileSummary, isSub: Boolean): String {
    val parts = mutableListOf<String>()
    parts += "${p.nodes} 个节点"
    val info = p.userinfo
    if (isSub && info != null) {
        when {
            info.hasExpire && info.expireEpochSec!! <= System.currentTimeMillis() / 1000L -> parts += "已到期"
            info.hasQuota && info.exhausted -> parts += "流量已用尽"
            info.hasQuota && info.remainingBytes != null -> parts += "剩余 ${formatTrafficAmount(info.remainingBytes!!)}"
        }
    } else {
        parts += relativeTime(p.lastSuccessAt ?: p.updatedAt)
    }
    return parts.joinToString("  ")
}
