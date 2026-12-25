package com.wisp.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.SpeedState
import com.wisp.app.data.TrafficHistory
import com.wisp.app.data.TrafficSnapshot

/**
 * Surge 6-inspired live network activity dashboard card (v1.2.0):
 * - Bold tabular throughput counters paired with crisp uppercase small-caps units (KB/S, MB/S).
 * - Bidirectional vertical-bar pulse waveform (blue down up, warm orange upload down).
 * - Clean three-column session metrics footer (Duration, Connections, Current-Node Latency).
 */
@Composable
fun ActivityCard(
    traffic: TrafficSnapshot,
    elapsedMs: Long,
    connections: Int,
    latency: SpeedState?,
    showStrip: Boolean,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    onOpenConnections: (() -> Unit)? = null,
    onTestLatency: (() -> Unit)? = null,
    canTestLatency: Boolean = true,
) {
    val c = LocalWispColors.current
    val pad = LocalPageHorizontalPadding.current
    val peakDown = traffic.down.maxOfOrNull { it ?: 0L } ?: 0L
    val peakUp = traffic.up.maxOfOrNull { it ?: 0L } ?: 0L
    val peak = maxOf(peakDown, peakUp)
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            if (showStrip && onOpenConnections != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .rowPressFeedback(onOpenConnections)
                        .padding(horizontal = pad),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("网络活动", style = WispType.bodyStrong.copy(fontWeight = FontWeight.SemiBold), color = c.ink, modifier = Modifier.weight(1f))
                    if (peak > 0L) {
                        val (dn, du) = TrafficHistory.formatRate(peakDown)
                        val (un, uu) = TrafficHistory.formatRate(peakUp)
                        Text(
                            "峰值 ↓$dn$du  ↑$un$uu",
                            style = WispType.caption.copy(fontSize = 11.sp),
                            color = c.quiet,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Chevron()
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = pad)
                    .padding(top = if (showStrip) 2.dp else 14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    RateColumn(
                        label = "↓ 下载",
                        labelColor = c.accent,
                        bytesPerSec = traffic.latestDown,
                        modifier = Modifier.weight(1f),
                    )
                    RateColumn(
                        label = "↑ 上传",
                        labelColor = c.uploadLabel,
                        bytesPerSec = traffic.latestUp,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                TrafficGraph(
                    up = traffic.up,
                    down = traffic.down,
                    maxBytesPerSec = peak,
                )
                Spacer(Modifier.height(5.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("-60 s", style = WispType.caption.copy(fontSize = 11.sp), color = c.quiet)
                    Text("现在", style = WispType.caption.copy(fontSize = 11.sp), color = c.quiet)
                }
                Spacer(Modifier.height(10.dp))
            }
            RowDivider(indent = pad)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1.25f)) {
                    StatLabel("运行时间")
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.height(25.dp), contentAlignment = Alignment.CenterStart) {
                        Text(formatDurationHms(elapsedMs), style = WispType.duration, color = c.ink)
                    }
                }
                val openConnMod = if (onOpenConnections != null) {
                    Modifier.pressFeedback(onClick = onOpenConnections)
                } else Modifier
                Column(Modifier.weight(0.95f).then(openConnMod)) {
                    StatLabel("活动连接")
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.height(25.dp), contentAlignment = Alignment.CenterStart) {
                        Text(connections.toString(), style = WispType.stat, color = c.ink)
                    }
                }
                val test = onTestLatency
                val testing = latency is SpeedState.Testing
                val action = if (test != null) Modifier.pressFeedback(
                    onClick = test, enabled = canTestLatency && !testing,
                ).semantics { contentDescription = "测试当前节点延迟" } else Modifier
                Column(Modifier.weight(0.95f).then(action)) {
                    StatLabel("当前延迟")
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.heightIn(min = 25.dp), contentAlignment = Alignment.CenterStart) {
                        if (test == null) Text("—", style = WispType.stat, color = c.mid)
                        else if (latency == null || latency is SpeedState.Untested || latency is SpeedState.Cancelled) {
                            Icon(
                                WispIcons.Gauge,
                                contentDescription = null,
                                modifier = Modifier.size(19.dp),
                                tint = if (canTestLatency) c.accent else c.quiet,
                            )
                        } else LatencyValue(latency, prominent = true)
                    }
                }
            }
        }
    }
    if (embedded) {
        Box(modifier = modifier.fillMaxWidth()) { body() }
    } else {
        Panel(modifier = modifier, padding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { body() }
    }
}

@Composable
private fun StatLabel(text: String) {
    val c = LocalWispColors.current
    Text(text, style = WispType.caption.copy(fontSize = 11.5.sp), color = c.mid)
}

@Composable
private fun RateColumn(
    label: String,
    labelColor: Color,
    bytesPerSec: Long?,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    Column(modifier = modifier) {
        Text(label, style = WispType.caption.copy(fontWeight = FontWeight.SemiBold), color = labelColor)
        Spacer(Modifier.height(2.dp))
        Box(Modifier.height(32.dp), contentAlignment = Alignment.CenterStart) {
            if (bytesPerSec == null) {
                Text("—", style = WispType.rate, color = c.mid)
            } else {
                val (num, unit) = TrafficHistory.formatRate(bytesPerSec)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(num, style = WispType.rate, color = c.ink)
                    Spacer(Modifier.width(4.dp))
                    Text(unit.uppercase(), style = WispType.unit, color = c.mid, modifier = Modifier.padding(bottom = 4.dp))
                }
            }
        }
    }
}

/** Manual test result for a node; kernel history is not mixed into manual latency state. */
fun latencyFor(state: com.wisp.app.service.RunState, speed: Map<String, SpeedState>, tag: String?): Int? =
    (tag?.let { speed[it] } as? SpeedState.Success)?.delayMs
