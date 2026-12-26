package com.wisp.app.feature.connections

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wisp.app.data.LogLine
import com.wisp.app.service.ConnectionUi
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.GroupedCardRow
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.formatTime
import com.wisp.app.ui.rowPressFeedback
import com.wisp.core.compile.Compiler
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.TemporaryRules
import com.wisp.core.policy.parseIpAddress

enum class DnsRouteKind(val label: String) {
    FAKE_IP("Fake-IP"),
    REMOTE("远程 DNS"),
    DIRECT("直连 DNS"),
    HOSTS("本机 Hosts"),
    BLOCKED("已拦截"),
}

data class DnsInsightRecord(
    val id: String,
    val domain: String,
    val kind: DnsRouteKind,
    val detail: String,
    val qType: String,
    val timestampMs: Long,
    val fromKernelLog: Boolean,
)

/**
 * Extracts real DNS resolution insight records from sing-box kernel logs (`LogStore`)
 * and live/recent kernel connections (`ConnectionStore`) without fabricating queries.
 */
object DnsInsightEngine {
    private val exchangedRegex = Regex(
        """dns:\s*(?:exchanged|cached|lookup\s+succeed\s+for|lookup)\s+([a-zA-Z0-9._-]+\.?)\s*(?:IN\s+)?(A|AAAA|HTTPS|SVCB|CNAME|TXT|MX)?(?:\s+(.*))?$""",
        RegexOption.IGNORE_CASE,
    )
    private val rejectedRegex = Regex(
        """dns:\s*(?:rejected|blocked)\s+([a-zA-Z0-9._-]+\.?)""",
        RegexOption.IGNORE_CASE,
    )
    private val serverTagRegex = Regex("""\b(dns-fakeip|dns-remote|dns-direct|dns-hosts|dns-bootstrap|policy-ad-block)\b""", RegexOption.IGNORE_CASE)
    private val answerTokenRegex = Regex("""\b(?:\d{1,3}(?:\.\d{1,3}){3}|[0-9a-fA-F:]{3,}:[0-9a-fA-F:]+|NOERROR|NXDOMAIN|REFUSED)\b""")

    fun parseLogLine(line: LogLine): DnsInsightRecord? {
        val msg = line.message
        if (!msg.contains("dns", ignoreCase = true)) return null

        val rej = rejectedRegex.find(msg)
        if (rej != null) {
            val domain = cleanDomain(rej.groupValues[1]) ?: return null
            return DnsInsightRecord(
                id = "log-${line.id}",
                domain = domain,
                kind = DnsRouteKind.BLOCKED,
                detail = "规则拦截",
                qType = "DNS",
                timestampMs = line.timestampMs,
                fromKernelLog = true,
            )
        }

        val m = exchangedRegex.find(msg) ?: return null
        val domain = cleanDomain(m.groupValues[1]) ?: return null
        val qType = m.groupValues.getOrNull(2)?.uppercase()?.ifBlank { "A" } ?: "A"
        val rest = m.groupValues.getOrNull(3).orEmpty().trim()
        val tag = serverTagRegex.find(msg)?.groupValues?.getOrNull(1)?.lowercase()
        val answers = answerTokenRegex.findAll(rest).map { it.value }.distinct().take(2).toList()
        val firstIp = answers.firstOrNull { parseIpAddress(it) != null }
        val kind = when {
            tag == Compiler.POLICY_AD_BLOCK_TAG || rest.contains("REFUSED", true) || firstIp == "0.0.0.0" || firstIp == "::" -> DnsRouteKind.BLOCKED
            tag == Compiler.DNS_FAKEIP || (firstIp != null && TemporaryRules.isFakeIpHost(firstIp)) -> DnsRouteKind.FAKE_IP
            tag == Compiler.DNS_HOSTS -> DnsRouteKind.HOSTS
            tag == Compiler.DNS_REMOTE -> DnsRouteKind.REMOTE
            tag == Compiler.DNS_DIRECT || tag == Compiler.DNS_BOOTSTRAP -> DnsRouteKind.DIRECT
            rest.contains("fakeip", true) -> DnsRouteKind.FAKE_IP
            else -> DnsRouteKind.DIRECT
        }
        val detail = when {
            answers.isNotEmpty() -> answers.joinToString(", ")
            tag != null -> tag
            else -> "已解析"
        }
        return DnsInsightRecord(
            id = "log-${line.id}",
            domain = domain,
            kind = kind,
            detail = detail,
            qType = qType,
            timestampMs = line.timestampMs,
            fromKernelLog = true,
        )
    }

    fun buildRecords(
        logLines: List<LogLine>,
        connections: List<ConnectionUi>,
        config: WispConfig?,
        limit: Int = 200,
    ): List<DnsInsightRecord> {
        val out = ArrayList<DnsInsightRecord>()
        val seenLogDomains = HashSet<String>()

        for (i in logLines.lastIndex downTo 0) {
            val rec = parseLogLine(logLines[i]) ?: continue
            out += rec
            seenLogDomains += rec.domain
            if (out.size >= limit) break
        }

        // Supplement with real observed domain resolution facts from active & recent kernel flows
        // (e.g., Fake-IP mappings & ad-blocked domains when kernel log level is `info`).
        val connSeen = HashSet<String>()
        val sortedConns = connections.sortedByDescending { it.createdAtMs }
        for (conn in sortedConns) {
            val domain = cleanDomain(conn.domain) ?: continue
            if (domain in connSeen) continue
            connSeen += domain
            val destHost = TemporaryRules.extractHost(conn.destinationAddress)
            val isFake = destHost != null && TemporaryRules.isFakeIpHost(destHost)
            val isReject = conn.outbound.equals(Targets.REJECT, true) ||
                conn.rule.contains(Compiler.POLICY_AD_BLOCK_TAG, true) ||
                conn.rule.contains("reject", true)
            val isDirect = conn.outbound.equals(Targets.DIRECT, true)
            val kind = when {
                isReject -> DnsRouteKind.BLOCKED
                isFake -> DnsRouteKind.FAKE_IP
                isDirect -> DnsRouteKind.DIRECT
                else -> DnsRouteKind.REMOTE
            }
            if (domain in seenLogDomains && !isFake && !isReject) continue
            val detail = when {
                isReject -> "广告 / 规则拦截"
                destHost != null && (isFake || parseIpAddress(destHost) != null) -> destHost
                else -> config?.let { resolveOutboundName(it, conn) } ?: conn.outbound
            }
            out += DnsInsightRecord(
                id = "flow-${conn.id}-${conn.createdAtMs}",
                domain = domain,
                kind = kind,
                detail = detail,
                qType = if (isFake) "Fake-IP" else "流观测",
                timestampMs = conn.createdAtMs,
                fromKernelLog = false,
            )
            if (out.size >= limit) break
        }
        return out.sortedByDescending { it.timestampMs }.take(limit)
    }

    internal fun cleanDomain(raw: String?): String? {
        val d = raw.orEmpty().trim().trimEnd('.').lowercase()
        if (d.isEmpty() || '.' !in d || parseIpAddress(d) != null) return null
        if (d.length > 253 || d.any { it.isWhitespace() || it == '/' || it == ':' }) return null
        return d
    }
}

internal fun LazyListScope.inlineDnsInsightItems(
    records: List<DnsInsightRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    kindFilter: DnsRouteKind?,
    onSelectKind: (DnsRouteKind?) -> Unit,
    live: Boolean,
    debugDnsEnabled: Boolean,
    onToggleDebugDns: () -> Unit,
    onInspectDomain: (String) -> Unit,
) {
    val fakeCount = records.count { it.kind == DnsRouteKind.FAKE_IP }
    val directCount = records.count { it.kind == DnsRouteKind.DIRECT || it.kind == DnsRouteKind.HOSTS }
    val remoteCount = records.count { it.kind == DnsRouteKind.REMOTE }
    val blockCount = records.count { it.kind == DnsRouteKind.BLOCKED }

    val q = query.trim().lowercase()
    val shown = records.filter { rec ->
        val passKind = kindFilter == null || rec.kind == kindFilter
        val passQuery = q.isEmpty() ||
            rec.domain.contains(q) ||
            rec.detail.lowercase().contains(q) ||
            rec.kind.label.lowercase().contains(q)
        passKind && passQuery
    }

    item(key = "dns-controls") {
        val c = LocalWispColors.current
        Column(Modifier.fillMaxWidth()) {
            WispSearchField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "搜索域名或解析结果",
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChoiceChip("全部 ${records.size}", selected = kindFilter == null, onClick = { onSelectKind(null) })
                ChoiceChip("Fake-IP $fakeCount", selected = kindFilter == DnsRouteKind.FAKE_IP, onClick = { onSelectKind(DnsRouteKind.FAKE_IP) })
                ChoiceChip("直连 $directCount", selected = kindFilter == DnsRouteKind.DIRECT, onClick = { onSelectKind(DnsRouteKind.DIRECT) })
                ChoiceChip("远程 $remoteCount", selected = kindFilter == DnsRouteKind.REMOTE, onClick = { onSelectKind(DnsRouteKind.REMOTE) })
                if (blockCount > 0 || kindFilter == DnsRouteKind.BLOCKED) {
                    ChoiceChip("拦截 $blockCount", selected = kindFilter == DnsRouteKind.BLOCKED, onClick = { onSelectKind(DnsRouteKind.BLOCKED) })
                }
            }
            if (live) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (debugDnsEnabled) "详细 DNS 内核日志已开启" else "当前展示连接观测与已记录解析",
                        style = WispType.caption,
                        color = c.mid,
                        modifier = Modifier.weight(1f),
                    )
                    RowAction(
                        text = if (debugDnsEnabled) "恢复精简" else "记录完整 DNS",
                        onClick = onToggleDebugDns,
                    )
                }
            }
        }
    }

    if (shown.isEmpty()) {
        item(key = "dns-empty") {
            val c = LocalWispColors.current
            Panel(padding = PaddingValues(0.dp)) {
                Text(
                    if (records.isEmpty()) {
                        if (live) "暂无 DNS 解析记录，访问网页后将自动汇总" else "连接后可实时查看域名解析与拦截情况"
                    } else "没有匹配的 DNS 记录",
                    style = WispType.label,
                    color = c.mid,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    itemsIndexed(shown, key = { _, r -> r.id }) { idx, rec ->
        GroupedCardRow(index = idx, count = shown.size) {
            DnsRecordRow(record = rec, onClick = { onInspectDomain(rec.domain) })
        }
    }
}

@Composable
private fun DnsRecordRow(
    record: DnsInsightRecord,
    onClick: () -> Unit,
) {
    val c = LocalWispColors.current
    val tone = when (record.kind) {
        DnsRouteKind.FAKE_IP -> StatusTone.ACCENT
        DnsRouteKind.REMOTE -> StatusTone.ACCENT
        DnsRouteKind.DIRECT, DnsRouteKind.HOSTS -> StatusTone.NEUTRAL
        DnsRouteKind.BLOCKED -> StatusTone.DANGER
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .rowPressFeedback(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                record.domain,
                style = WispType.bodyStrong.copy(fontSize = 14.5.sp),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    record.detail,
                    style = WispType.caption.copy(fontSize = 11.5.sp),
                    color = c.mid,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatTime(record.timestampMs),
                    style = WispType.caption.copy(fontSize = 11.sp),
                    color = c.quiet,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        StatusPill(text = record.kind.label, tone = tone)
    }
}
