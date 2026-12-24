package com.wisp.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.TrafficHistory
import com.wisp.app.data.TrafficSnapshot
import com.wisp.app.data.SpeedState
import com.wisp.app.service.formatDuration

/**
 * Live network activity card shared by home and the connections page (PRD §3.3).
 * Rates, the 60-second chart and the session stats all come from the same running session.
 * When the kernel provides no measurement the readout shows "—" instead of zero.
 */
@Composable
fun ActivityCard(
    traffic: TrafficSnapshot,
    elapsedMs: Long,
    connections: Int,
    delayMs: Int?,
    testing: Boolean,
    showStrip: Boolean,
    modifier: Modifier = Modifier,
    onOpenConnections: (() -> Unit)? = null,
    onTestLatency: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    Panel(modifier = modifier, padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = pad).padding(top = if (showStrip) 6.dp else 16.dp)) {
            if (showStrip && onOpenConnections != null) {
                Pressable(onClick = onOpenConnections, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("网络活动", style = WispType.body.copy(fontWeight = FontWeight.Medium), color = c.mid)
                        Icon(WispIcons.Right, contentDescription = null, tint = c.mid, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RateColumn(
                    label = "下载",
                    icon = WispIcons.Down,
                    labelColor = c.accent,
                    bytesPerSec = traffic.latestDown,
                    modifier = Modifier.weight(1f),
                )
                RateColumn(
                    label = "上传",
                    icon = WispIcons.Up,
                    labelColor = c.uploadLabel,
                    bytesPerSec = traffic.latestUp,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            TrafficGraph(
                up = traffic.up,
                down = traffic.down,
                maxBytesPerSec = maxOf(
                    traffic.up.maxOfOrNull { it ?: 0L } ?: 0L,
                    traffic.down.maxOfOrNull { it ?: 0L } ?: 0L,
                ),
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(7.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("60 秒前", style = WispType.caption.copy(fontSize = 12.sp), color = c.mid)
                Text("现在", style = WispType.caption.copy(fontSize = 12.sp), color = c.mid)
            }
            Spacer(Modifier.height(11.dp))
            RowDivider()
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1.3f)) {
                StatLabel("运行时间")
                Text(formatDurationHms(elapsedMs), style = WispType.duration, color = c.ink)
            }
            Column(Modifier.weight(1f)) {
                StatLabel("连接数")
                Text(connections.toString(), style = WispType.stat, color = c.ink)
            }
            Column(Modifier.weight(0.95f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = if (onTestLatency != null) {
                        Modifier.height(48.dp)
                    } else Modifier,
                ) {
                    if (onTestLatency != null) {
                        Pressable(
                            onClick = onTestLatency,
                            enabled = !testing,
                            modifier = Modifier,
                        ) {
                            Column(Modifier.padding(top = 4.dp)) {
                                LatencyLabel(testing)
                                LatencyValue(delayMs, testing)
                            }
                        }
                    } else {
                        Column {
                            StatLabel("延迟")
                            LatencyValue(delayMs, testing)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatLabel(text: String) {
    val c = LocalWispColors.current
    Text(text, style = WispType.caption, color = c.mid, lineHeight = 20.sp)
}

@Composable
private fun LatencyLabel(testing: Boolean) {
    val c = LocalWispColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("延迟", style = WispType.caption, color = c.mid, lineHeight = 20.sp)
        Icon(WispIcons.Refresh, contentDescription = "测试当前节点延迟", tint = c.accent, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun LatencyValue(delayMs: Int?, testing: Boolean) {
    val c = LocalWispColors.current
    when {
        testing -> Text("测速中", style = WispType.duration.copy(fontSize = 15.sp), color = c.mid)
        delayMs != null && delayMs > 0 -> Row(verticalAlignment = Alignment.Bottom) {
            Text(delayMs.toString(), style = WispType.stat, color = c.ink)
            Spacer(Modifier.width(3.dp))
            Text("ms", style = WispType.caption.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = c.ink)
        }
        else -> Text("测速", style = WispType.duration.copy(fontSize = 15.sp), color = c.mid)
    }
}

@Composable
private fun RateColumn(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    labelColor: Color,
    bytesPerSec: Long?,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(icon, contentDescription = null, tint = labelColor, modifier = Modifier.size(16.dp))
            Text(label, style = WispType.label.copy(fontWeight = FontWeight.Medium), color = labelColor)
        }
        Spacer(Modifier.height(1.dp))
        Box(Modifier.height(35.dp), contentAlignment = Alignment.CenterStart) {
            if (bytesPerSec == null) {
                Text("—", style = WispType.rate, color = c.mid)
            } else {
                val (num, unit) = TrafficHistory.formatRate(bytesPerSec)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(num, style = WispType.rate, color = c.ink)
                    Spacer(Modifier.width(5.dp))
                    Text(unit, style = WispType.unit, color = c.ink, modifier = Modifier.padding(bottom = 3.dp))
                }
            }
        }
    }
}

/** Delay of a node for display: manual test result first, then kernel url-test history. */
fun latencyFor(state: com.wisp.app.service.RunState, speed: Map<String, SpeedState>, tag: String?): Int? =
    delayForNode(tag, state.outbounds, state.groups, tag?.let { speed[it] })
