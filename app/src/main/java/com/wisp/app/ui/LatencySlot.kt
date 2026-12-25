package com.wisp.app.ui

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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.SpeedState

/**
 * Single latency control shared by home, node rows and default proxy picker (PRD §3.7 A).
 * Reads unified manual connectivity results and works whether or not the VPN is connected.
 * Untested → gauge; testing → spinner; success → `86 ms`; failed → `失败`; cancelled → `已取消`.
 * Tapping only tests one entry; it never selects a node or switches profiles.
 */
@Composable
fun LatencySlot(
    state: SpeedState?,
    onTest: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 48.dp,
    alignStart: Boolean = false,
) {
    val c = LocalWispColors.current
    val testing = state is SpeedState.Testing
    val label = when (state) {
        is SpeedState.Testing -> "正在测速"
        is SpeedState.Success -> "${state.delayMs} 毫秒，点击重测"
        is SpeedState.Failed -> "测速失败，点击重试"
        is SpeedState.Cancelled -> "上次测速已取消，点击重测"
        else -> "测试延迟"
    }
    Pressable(
        onClick = onTest,
        enabled = enabled && !testing,
        role = Role.Button,
        modifier = modifier
            .heightIn(min = minHeight)
            .widthIn(min = if (alignStart) 44.dp else 64.dp)
            .semantics {
                contentDescription = if (enabled) label else label.substringBefore("，")
                stateDescription = when (state) {
                    is SpeedState.Testing -> "测速中"
                    is SpeedState.Success -> "已测速"
                    is SpeedState.Failed -> "失败"
                    is SpeedState.Cancelled -> "已取消"
                    else -> "未测速"
                }
            },
    ) {
        Box(
            Modifier
                .heightIn(min = minHeight)
                .padding(horizontal = if (alignStart) 0.dp else 4.dp),
            contentAlignment = if (alignStart) Alignment.CenterStart else Alignment.Center,
        ) {
            when (state) {
                is SpeedState.Testing -> SmallSpinner(color = c.accent, size = 18.dp)
                is SpeedState.Success -> {
                    val delayColor = when {
                        state.delayMs < 200 -> c.accent
                        state.delayMs <= 500 -> c.ink
                        else -> c.warn
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            state.delayMs.toString(),
                            style = WispType.stat,
                            color = delayColor,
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
                }
                is SpeedState.Failed -> Text(
                    "失败",
                    style = WispType.label,
                    fontWeight = FontWeight.Medium,
                    color = c.warn,
                    maxLines = 1,
                )
                is SpeedState.Cancelled -> Text(
                    "已取消",
                    style = WispType.label,
                    fontWeight = FontWeight.Medium,
                    color = c.mid,
                    maxLines = 1,
                )
                else -> Icon(
                    WispIcons.Gauge,
                    contentDescription = null,
                    tint = if (enabled) c.accent else c.quiet,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}
