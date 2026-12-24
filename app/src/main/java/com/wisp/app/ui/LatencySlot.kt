package com.wisp.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.SpeedState

/**
 * The single latency control shared by home and node rows (PRD §3.5 A):
 * gauge when untested → in-place progress while testing → `86 ms` on success → `重试` when
 * every built-in source failed. Tapping it only tests; it never selects a node.
 */
@Composable
fun LatencySlot(
    state: SpeedState?,
    live: Boolean,
    onTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val testing = state is SpeedState.Testing
    val label = when {
        state is SpeedState.Testing -> "正在测速"
        state is SpeedState.Success -> "${state.delayMs} 毫秒，点击重测"
        state is SpeedState.Failed -> "测速失败，点击重试"
        else -> "测试延迟"
    }
    Pressable(
        onClick = onTest,
        enabled = live && !testing,
        role = Role.Button,
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 58.dp)
            .semantics {
                contentDescription = label
                stateDescription = when {
                    testing -> "测速中"
                    state is SpeedState.Success -> "已测速"
                    state is SpeedState.Failed -> "失败"
                    else -> "未测速"
                }
            },
    ) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            when {
                testing -> SmallSpinner(color = c.accent, size = 18.dp)
                state is SpeedState.Success -> Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        state.delayMs.toString(),
                        style = WispType.stat,
                        color = c.ink,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        "ms",
                        style = WispType.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = c.mid,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                state is SpeedState.Failed -> Text(
                    "重试",
                    style = WispType.label,
                    fontWeight = FontWeight.Medium,
                    color = if (live) c.warn else c.quiet,
                    maxLines = 1,
                )
                else -> Icon(
                    WispIcons.Gauge,
                    contentDescription = null,
                    tint = if (live) c.accent else c.quiet,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}
