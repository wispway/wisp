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
    val s = com.wisp.app.ui.LocalAppStrings.current
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val state by graph.controller.state.collectAsStateWithLifecycle()

    SheetHeader(
        title = s.tr("切换配置", "Switch Profile"),
        subtitle = if (index.profiles.isEmpty()) s.tr("尚未导入配置", "No profiles yet") else s.tr("${index.profiles.size} 份配置", "${index.profiles.size} profiles"),
        controller = controller,
    )

    if (index.profiles.isEmpty()) {
        SheetPanel { WispEmptyRow(s.tr("导入订阅、节点链接或配置文件后即可在这里切换", "Import a subscription, share link, or config to switch here")) }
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
                    subtitle = quickProfileSubtitle(p, isSub, s.isEnglish),
                    checked = selected,
                    trailing = if (isSub) {
                        {
                            if (busy) {
                                SmallSpinner(size = 16.dp, color = c.accent, modifier = Modifier.padding(horizontal = 8.dp))
                            } else {
                                IconTool(
                                    icon = WispIcons.Refresh,
                                    label = s.tr("更新 ${p.name}", "Update ${p.name}"),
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
            text = s.tr("导入配置", "Import"),
            onClick = {
                controller.close()
                onManageProfiles(ImportKind.ADD)
            },
            modifier = Modifier.weight(1f),
        )
        LaterButton(
            text = s.tr("管理全部", "Manage All"),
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
    val s = com.wisp.app.ui.LocalAppStrings.current
    SheetHeader(
        title = s.tr("临时暂停", "Pause Proxy"),
        controller = controller,
    )
    SheetPanel {
        val options = listOf(
            s.tr("暂停 5 分钟", "Pause for 5 min") to 5 * 60_000L,
            s.tr("暂停 15 分钟", "Pause for 15 min") to 15 * 60_000L,
            s.tr("暂停 30 分钟", "Pause for 30 min") to 30 * 60_000L,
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

private fun quickProfileSubtitle(p: ProfileSummary, isSub: Boolean, en: Boolean = com.wisp.app.ui.AppLang.isEnglish): String {
    val parts = mutableListOf<String>()
    parts += if (en) "${p.nodes} nodes" else "${p.nodes} 个节点"
    val info = p.userinfo
    if (isSub && info != null) {
        when {
            info.hasExpire && info.expireEpochSec!! <= System.currentTimeMillis() / 1000L -> parts += if (en) "Expired" else "已到期"
            info.hasQuota && info.exhausted -> parts += if (en) "Quota exceeded" else "流量已用尽"
            info.hasQuota && info.remainingBytes != null -> parts += if (en) "${formatTrafficAmount(info.remainingBytes!!)} left" else "剩余 ${formatTrafficAmount(info.remainingBytes!!)}"
        }
    } else {
        parts += relativeTime(p.lastSuccessAt ?: p.updatedAt, en = en)
    }
    return parts.joinToString("  ")
}
