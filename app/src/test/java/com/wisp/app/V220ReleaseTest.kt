package com.wisp.app

import com.wisp.app.data.AppSettings
import com.wisp.app.data.EgressChecker
import com.wisp.app.data.LogLine
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.WispHttp
import com.wisp.app.feature.connections.DnsInsightEngine
import com.wisp.app.feature.connections.DnsRouteKind
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunState
import com.wisp.app.widget.WidgetPresentation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V220ReleaseTest {

    @Test
    fun egressChecker_normalizesAsnPrefixConsistentlyAcrossProviders() {
        val sb = EgressChecker.parseIpSb(
            """{"ip":"203.0.113.10","country":"United States","country_code":"US","city":"Los Angeles","isp":"DMIT"}""",
            45,
        )
        val ipInfo = EgressChecker.parseIpInfo(
            """{"ip":"203.0.113.10","country":"US","city":"Los Angeles","org":"AS54574 DMIT"}""",
            52,
        )
        assertNotNull(sb)
        assertNotNull(ipInfo)
        assertEquals("DMIT", sb!!.isp)
        assertEquals("DMIT", ipInfo!!.isp)
        assertEquals("Cloudflare, Inc.", EgressChecker.normalizeIsp("AS13335 Cloudflare, Inc."))
    }

    @Test
    fun dashboardOrder_normalizesDuplicatesUnknownsAndNewModules() {
        val normalized = AppSettings.normalizeDashboardOrder(
            listOf(AppSettings.MODULE_LAN_SHARE, "unknown_key", AppSettings.MODULE_SPEED, AppSettings.MODULE_LAN_SHARE),
        )
        assertEquals(AppSettings.MODULE_LAN_SHARE, normalized[0])
        assertEquals(AppSettings.MODULE_SPEED, normalized[1])
        assertEquals(AppSettings.DEFAULT_DASHBOARD_ORDER.size, normalized.size)
        assertTrue(normalized.containsAll(AppSettings.DEFAULT_DASHBOARD_ORDER))
    }

    @Test
    fun wispHttp_customUaAndProxyOnlyGuard() = runBlocking {
        assertEquals("MyCustomUA/1.0", WispHttp.subscriptionUserAgent(WispHttp.UA_MODE_RAW, "MyCustomUA/1.0"))
        val http = WispHttp()
        val err = runCatching {
            http.fetchSubscriptionWithHeader(
                url = "https://example.com/sub",
                fetchProxyMode = WispHttp.FETCH_PROXY_ONLY,
            )
        }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err!!.message!!.contains("请先启动代理连接"))
    }

    @Test
    fun dnsInsightEngine_parsesKernelLogsAndObservedFlowsHonestly() {
        val logs = listOf(
            LogLine(1L, 5, "debug", "dns: exchanged api.openai.com. A 198.18.0.12 dns-fakeip", 1_000L),
            LogLine(2L, 5, "debug", "dns: exchanged github.com. A 140.82.121.3 dns-remote", 2_000L),
            LogLine(3L, 5, "debug", "dns: rejected ads.tracker.example.", 3_000L),
        )
        val conns = listOf(
            ConnectionUi(
                id = "c1",
                destination = "www.baidu.com:443",
                network = "tcp",
                protocol = "tls",
                outbound = "direct",
                rule = "geosite:cn",
                chain = listOf("direct"),
                upload = 128L,
                download = 512L,
                createdAtMs = 4_000L,
                domain = "www.baidu.com",
                destinationAddress = "110.242.68.66:443",
            ),
        )
        val records = DnsInsightEngine.buildRecords(logs, conns, config = null)
        assertEquals(4, records.size)
        assertEquals(DnsRouteKind.DIRECT, records.first { it.domain == "www.baidu.com" }.kind)
        assertEquals(DnsRouteKind.BLOCKED, records.first { it.domain == "ads.tracker.example" }.kind)
        assertEquals(DnsRouteKind.REMOTE, records.first { it.domain == "github.com" }.kind)
        assertEquals(DnsRouteKind.FAKE_IP, records.first { it.domain == "api.openai.com" }.kind)
    }

    @Test
    fun widgetPresentation_includesQuotaProgressWhenAvailable() {
        val snap = WidgetPresentation.build(
            state = RunState(phase = ConnPhase.CONNECTED),
            profileName = "主力机场",
            activeNodeName = "东京 01",
            downBytesPerSec = 1024L * 1024L,
            upBytesPerSec = 512L * 1024L,
            userinfo = SubscriptionUserinfo(upload = 10L * 1024 * 1024 * 1024, download = 15L * 1024 * 1024 * 1024, total = 100L * 1024 * 1024 * 1024),
        )
        assertEquals(75, snap.quotaRemainingPercent)
        assertTrue(snap.quotaLabel!!.startsWith("余 "))
        assertEquals("规则", snap.modeShortLabel)
    }

    @Test
    fun v220UiInvariants_routingRenameAndInspectorCopyClean() {
        val root = findRepoRoot()
        val servicesSrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/ServicesTab.kt").readText()
        assertFalse("分流过滤芯片应重命名为 '自定义' 而非 '已自定义'", servicesSrc.contains("\"已自定义"))
        assertTrue(servicesSrc.contains("\"自定义\""))

        val inspectorSrc = File(root, "app/src/main/java/com/wisp/app/feature/connections/AppInspectorSheet.kt").readText()
        assertFalse("专项排查不应包含多余的 '仅内存观察' 注释", inspectorSrc.contains("仅内存观察"))
        assertFalse("专项排查不应包含多余的 '关闭即清空记录' 注释", inspectorSrc.contains("关闭即清空记录"))
    }

    private fun findRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").isFile) return cur
            cur = cur.parentFile
        }
        return File(".").canonicalFile
    }
}
