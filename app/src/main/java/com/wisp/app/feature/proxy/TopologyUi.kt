package com.wisp.app.feature.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispType
import com.wisp.core.policy.HopRole
import com.wisp.core.policy.RouteTopology
import com.wisp.core.policy.TopologyHop

/**
 * Compact Surge-style multi-hop path strip (v1.11.0).
 * Clearly distinguishes live kernel picks ("实时路径") from offline previews ("预计路径")
 * without noisy graph canvases or decorative clutter.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TopologyTrail(
    topology: RouteTopology,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
) {
    if (topology.hops.isEmpty()) return
    val c = LocalWispColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (showHeader) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 6.dp),
            ) {
                StatusDot(
                    tone = if (topology.hops.any { it.warning }) StatusTone.WARN
                    else if (topology.isLive) StatusTone.ACCENT else StatusTone.NEUTRAL,
                    size = 6.dp,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (topology.isLive) "实时路径" else "预计路径",
                    style = WispType.caption,
                    color = if (topology.isLive) c.accent else c.mid,
                )
            }
        }
        val hasRelay = topology.hops.any { it.role == HopRole.RELAY_FRONT }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            topology.hops.forEachIndexed { idx, hop ->
                if (idx == 0) {
                    TopologyHopChip(hop = hop, hasRelay = hasRelay)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            WispIcons.Right,
                            contentDescription = null,
                            tint = c.quiet,
                            modifier = Modifier.size(12.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        TopologyHopChip(hop = hop, hasRelay = hasRelay)
                    }
                }
            }
        }
    }
}

@Composable
private fun TopologyHopChip(hop: TopologyHop, hasRelay: Boolean) {
    val c = LocalWispColors.current
    val rolePrefix = when (hop.role) {
        HopRole.RELAY_FRONT -> "中转"
        HopRole.EXIT_NODE -> if (hasRelay) "落地" else null
        else -> null
    }
    val bg = when {
        hop.warning -> c.warnBg
        hop.role == HopRole.EXIT_NODE && hop.isLive -> c.focus
        hop.role == HopRole.RELAY_FRONT -> c.tile
        hop.role == HopRole.CHAIN -> c.focus
        hop.role == HopRole.REJECT -> c.redBg
        else -> c.neutralBg
    }
    val borderColor = when {
        hop.warning -> c.warn.copy(alpha = 0.4f)
        hop.role == HopRole.CHAIN || (hop.role == HopRole.EXIT_NODE && hop.isLive) -> c.accent.copy(alpha = 0.35f)
        else -> c.cardBorder
    }
    val textColor = when {
        hop.warning -> c.warn
        hop.role == HopRole.REJECT -> c.red
        hop.role == HopRole.CHAIN || (hop.role == HopRole.EXIT_NODE && hop.isLive) -> c.accent
        hop.role == HopRole.EXIT_NODE -> c.ink
        else -> c.ink
    }
    Row(
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(0.5.dp, borderColor, RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rolePrefix != null) {
            Text(
                text = rolePrefix,
                style = WispType.caption.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                color = if (hop.role == HopRole.EXIT_NODE) c.accent else c.mid,
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = hop.label,
            style = WispType.caption.copy(
                fontSize = 11.5.sp,
                fontWeight = if (hop.role == HopRole.EXIT_NODE) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        hop.subLabel?.takeIf { it.isNotBlank() }?.let { sub ->
            Spacer(Modifier.width(4.dp))
            Text(
                text = sub,
                style = WispType.caption.copy(fontSize = 10.sp),
                color = c.quiet,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
