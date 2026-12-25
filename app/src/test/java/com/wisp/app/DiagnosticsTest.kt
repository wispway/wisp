package com.wisp.app

import com.wisp.app.data.CheckStatus
import com.wisp.app.data.DiagnosisReport
import com.wisp.app.data.DiagnosticCheck
import com.wisp.app.data.DiagnosticsIo
import com.wisp.app.data.DiagnosticsProxy
import com.wisp.app.data.DiagnosticsRunner
import com.wisp.app.data.DnsResult
import com.wisp.app.data.LocalNetworkState
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    private fun ok(body: String = "", status: Int = 204, elapsedMs: Long = 30L) =
        ProbeOutcome.Ok(ProbeHttpResponse(status, emptyMap(), body, elapsedMs))

    private val traceBody = "fl=123f45\nh=www.cloudflare.com\nip=203.0.113.7\nts=1\nloc=JP\n"

    private open class FakeIo : DiagnosticsIo {
        var net = LocalNetworkState(true, "Wi‑Fi")
        var dns = DnsResult(true, "104.16.132.229", 12)
        var directRoute: suspend (String) -> ProbeOutcome = { ProbeOutcome.Failed("unset") }
        var proxyRoute: suspend (String, String) -> ProbeOutcome = { _, _ -> ProbeOutcome.Failed("unset") }
        val directCalls = mutableListOf<String>()
        val proxyCalls = mutableListOf<String>()

        override suspend fun localNetwork(): LocalNetworkState = net
        override suspend fun resolve(host: String, timeoutMs: Long): DnsResult = dns
        override suspend fun direct(url: String, timeoutMs: Long, maxBodyBytes: Int): ProbeOutcome {
            directCalls += url
            return directRoute(url)
        }
        override suspend fun viaProxy(nodeId: String, url: String, timeoutMs: Long, maxBodyBytes: Int): ProbeOutcome {
            proxyCalls += "$nodeId $url"
            return proxyRoute(nodeId, url)
        }
    }

    private fun FakeIo.defaultDirect() {
        directRoute = { url ->
            when {
                url.contains("generate_204") -> ok()
                url.contains("baidu.com") -> ok("<html>baidu</html>", 200, 40)
                url.contains("github.com") -> ok("<html>github</html>", 200, 55)
                else -> ProbeOutcome.Failed("no route")
            }
        }
    }

    private fun FakeIo.defaultProxy() {
        proxyRoute = { _, url ->
            when {
                url == DiagnosticsRunner.EXIT_TRACE_URL -> ok(traceBody, 200, 80)
                url.contains("generate_204") -> ok(elapsedMs = 45)
                url.contains("baidu.com") -> ok("<html>baidu</html>", 200, 60)
                url.contains("github.com") -> ok("<html>github</html>", 200, 70)
                else -> ProbeOutcome.Failed("no route")
            }
        }
    }

    private fun report(io: FakeIo, proxy: DiagnosticsProxy = DiagnosticsProxy.Node("n1", "东京 01")): DiagnosisReport =
        runBlocking { DiagnosticsRunner(io).run(proxy) }

    private fun DiagnosisReport.check(id: String): DiagnosticCheck = checks.first { it.id == id }

    @Test
    fun workingProxyShowsExitIpAndRegion() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val r = report(io)
        assertTrue(r.proxyTested)
        assertTrue(r.proxyReachable)
        assertEquals("203.0.113.7", r.exitIp)
        assertEquals("JP", r.exitRegion)
        assertEquals("代理可用，出口 203.0.113.7（日本）；常用站点均正常", r.conclusion)
        assertTrue(r.actions.isEmpty())
        assertEquals(CheckStatus.OK, r.check("local").status)
        assertEquals(CheckStatus.OK, r.check("dns").status)
        assertEquals(CheckStatus.OK, r.check("proxy").status)
        assertEquals("203.0.113.7 · 日本（JP）", r.check("exit").detail)
        assertTrue(r.check("site-cn").detail.contains("经代理"))
        assertTrue(io.directCalls.none { it.contains("baidu.com") })
    }

    @Test
    fun localOkButProxyDeadIsActionable() {
        val io = FakeIo()
        io.defaultDirect()
        io.proxyRoute = { _, _ -> ProbeOutcome.Failed("超时") }
        val r = report(io)
        assertTrue(r.proxyTested)
        assertFalse(r.proxyReachable)
        assertEquals("本机网络正常，代理连接待确认", r.conclusion)
        assertTrue(r.actions.any { it.contains("测延迟") || it.contains("切换节点") })
        assertEquals(CheckStatus.FAIL, r.check("proxy").status)
        assertEquals(CheckStatus.WARN, r.check("exit").status)
        assertEquals(CheckStatus.SKIPPED, r.check("site-cn").status)
    }

    @Test
    fun offlineOrPortalSkipsAllNetworkRequestsAndDoesNotBlameNode() {
        val io = FakeIo()
        for (net in listOf(LocalNetworkState(false, "无网络"), LocalNetworkState(true, "Wi-Fi", captivePortal = true))) {
            io.net = net
            val r = report(io)
            assertFalse(r.proxyTested)
            assertEquals(CheckStatus.FAIL, r.check("local").status)
            assertEquals(CheckStatus.SKIPPED, r.check("dns").status)
            assertEquals(CheckStatus.SKIPPED, r.check("proxy").status)
            assertTrue(io.directCalls.isEmpty() && io.proxyCalls.isEmpty())
        }
    }

    @Test fun failedTestSitesDoNotDisproveAWorkingProxy() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val route = io.proxyRoute
        io.proxyRoute = { id, url ->
            if (url.contains("generate_204")) ProbeOutcome.Failed("timeout") else route(id, url)
        }
        val r = report(io)
        assertTrue(r.proxyReachable)
        assertEquals(CheckStatus.OK, r.check("site-dev").status)
        assertEquals(CheckStatus.OK, r.check("proxy").status)
    }

    @Test
    fun exitServiceUnavailableDoesNotInvalidateProxy() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val baseline = io.proxyRoute
        io.proxyRoute = { node, url ->
            if (url == DiagnosticsRunner.EXIT_TRACE_URL || url == DiagnosticsRunner.EXIT_IPINFO_URL) {
                ProbeOutcome.Failed("超时")
            } else baseline(node, url)
        }
        val r = report(io)
        assertTrue(r.proxyReachable)
        assertEquals(null, r.exitIp)
        assertEquals(CheckStatus.WARN, r.check("exit").status)
        assertEquals("代理可用；常用站点均正常", r.conclusion)
    }

    @Test
    fun exitFallsBackToIpinfoWhenTraceFails() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val baseline = io.proxyRoute
        io.proxyRoute = { node, url ->
            when {
                url == DiagnosticsRunner.EXIT_TRACE_URL -> ok("<html>captive portal</html>", 200)
                url == DiagnosticsRunner.EXIT_IPINFO_URL -> ok("{\"ip\":\"198.51.100.9\",\"country\":\"SG\"}", 200, 90)
                else -> baseline(node, url)
            }
        }
        val r = report(io)
        assertEquals("198.51.100.9", r.exitIp)
        assertEquals("SG", r.exitRegion)
        assertEquals("代理可用，出口 198.51.100.9（新加坡）；常用站点均正常", r.conclusion)
        assertTrue(io.proxyCalls.any { it.endsWith(DiagnosticsRunner.EXIT_IPINFO_URL) })
    }

    @Test
    fun singleSiteFailureIsNotReportedAsNodeFailure() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val baseline = io.proxyRoute
        io.proxyRoute = { node, url ->
            if (url.contains("google.com")) ProbeOutcome.Failed("超时") else baseline(node, url)
        }
        val r = report(io)
        assertTrue(r.proxyReachable)
        assertEquals("代理可用，出口 203.0.113.7（日本）；有 1 个站点未通过", r.conclusion)
        assertTrue(r.actions.any { it.contains("不代表节点失效") })
        assertEquals(CheckStatus.FAIL, r.check("site-global").status)
        assertEquals(CheckStatus.OK, r.check("site-cn").status)
    }

    @Test
    fun allSitesFailingStillReportsProxyUsable() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val baseline = io.proxyRoute
        io.proxyRoute = { node, url ->
            if (url.contains("baidu.com") || url.contains("google.com") || url.contains("github.com")) {
                ProbeOutcome.Failed("拒绝连接")
            } else baseline(node, url)
        }
        val r = report(io)
        assertEquals("代理可用，出口 203.0.113.7（日本）；但常用站点均未通过", r.conclusion)
        assertEquals(3, r.checks.count { it.id.startsWith("site-") && it.status == CheckStatus.FAIL })
    }

    @Test
    fun disconnectedOnlyChecksDirectPath() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val r = report(io, DiagnosticsProxy.Disconnected)
        assertFalse(r.proxyTested)
        assertTrue(io.proxyCalls.isEmpty())
        assertEquals("本机网络正常；未连接代理，仅完成本机检查", r.conclusion)
        assertEquals(CheckStatus.SKIPPED, r.check("proxy").status)
        assertTrue(r.check("site-cn").detail.contains("直连"))
    }

    @Test
    fun directModeSkipsProxyChecks() {
        val io = FakeIo()
        io.defaultDirect()
        val r = report(io, DiagnosticsProxy.Direct)
        assertFalse(r.proxyTested)
        assertEquals(CheckStatus.SKIPPED, r.check("proxy").status)
        assertEquals("当前为直连模式，未测试", r.check("proxy").detail)
        assertTrue(io.proxyCalls.isEmpty())
    }

    @Test
    fun localDirectFailureWithoutProxyIsReported() {
        val io = FakeIo()
        io.directRoute = { ProbeOutcome.Failed("超时") }
        val r = report(io, DiagnosticsProxy.Disconnected)
        assertEquals("本机网络已连接，但直连测试未通过", r.conclusion)
        assertTrue(r.actions.isNotEmpty())
        assertEquals(CheckStatus.FAIL, r.check("local").status)
    }

    @Test
    fun proxyWorksWhileLocalDirectFails() {
        val io = FakeIo()
        io.directRoute = { ProbeOutcome.Failed("超时") }
        io.defaultProxy()
        val r = report(io)
        assertTrue(r.proxyReachable)
        assertTrue(r.conclusion.startsWith("代理可用，出口 203.0.113.7"))
        assertTrue(r.actions.any { it.contains("本机直连异常") })
    }

    @Test
    fun dnsFailureIsReportedSeparatelyFromProxy() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        io.dns = DnsResult(false, elapsedMs = 50, error = "无响应")
        val r = report(io)
        assertEquals(CheckStatus.FAIL, r.check("dns").status)
        assertTrue(r.check("dns").detail.contains("无响应"))
        assertTrue(r.proxyReachable)
        assertTrue(r.actions.any { it.contains("DNS") })
        val direct = report(io, DiagnosticsProxy.Direct)
        assertTrue(direct.conclusion.contains("DNS 测试失败"))
        assertFalse(direct.conclusion.contains("本机网络正常"))
    }

    @Test
    fun validationRejectsPortalsAndBadPositions() {
        // Captive portal / HTML is not an exit-IP response.
        assertEquals(null, DiagnosticsRunner.parseCloudflareTrace("<html><body>login</body></html>"))
        // A redirect page that happens to contain ip= somewhere is not accepted unless fields parse cleanly.
        assertEquals(null, DiagnosticsRunner.parseCloudflareTrace("ip=not-an-ip\nloc=US\n"))
        val parsed = DiagnosticsRunner.parseCloudflareTrace("ip=2001:db8::1\nloc=HK\n")
        assertEquals("2001:db8::1" to "HK", parsed)
        assertEquals("中国香港（HK）", DiagnosticsRunner.regionLabel("HK"))
        assertEquals("中国台湾（TW）", DiagnosticsRunner.regionLabel("tw"))
        assertEquals("ZZ", DiagnosticsRunner.regionLabel("ZZ"))
        assertEquals("日本", DiagnosticsRunner.regionName("jp"))
    }

    @Test
    fun cancellationPropagatesAndStopsFurtherChecks() {
        val io = object : FakeIo() {
            override suspend fun viaProxy(nodeId: String, url: String, timeoutMs: Long, maxBodyBytes: Int): ProbeOutcome {
                throw CancellationException("cancelled by user")
            }
        }
        io.defaultDirect()
        var caught = false
        try {
            runBlocking { DiagnosticsRunner(io).run(DiagnosticsProxy.Node("n1", "节点")) }
        } catch (ce: CancellationException) {
            caught = true
        }
        assertTrue(caught)
    }

    @Test
    fun progressReportsStepsInOrder() {
        val io = FakeIo()
        io.defaultDirect()
        io.defaultProxy()
        val steps = mutableListOf<String>()
        runBlocking { DiagnosticsRunner(io).run(DiagnosticsProxy.Node("n1", "节点")) { steps += it } }
        assertEquals(
            listOf("检查本机网络", "检查本机 DNS", "检查代理可达性", "检测出口 IP 与地区", "检查常用站点连通性"),
            steps,
        )
    }

    @Test fun oneBlockedLocalEndpointDoesNotMeanOffline() {
        val io = FakeIo()
        io.directRoute = { url ->
            if (url.contains("baidu.com")) ok("<html>baidu</html>", 200) else ProbeOutcome.Failed("timeout")
        }
        val r = report(io, DiagnosticsProxy.Unknown)
        assertEquals(CheckStatus.OK, r.check("local").status)
        assertTrue(r.conclusion.contains("无法确认代理节点"))
        assertEquals(com.wisp.app.data.DiagnosisKind.UNKNOWN_NODE, r.kind)
        assertTrue(io.proxyCalls.isEmpty())
        assertEquals(null, r.exitIp)
    }

    @Test fun dnsCancellationStopsBeforeProxyChecks() {
        val io = object : FakeIo() {
            override suspend fun resolve(host: String, timeoutMs: Long): DnsResult = throw CancellationException()
        }
        io.defaultDirect()
        assertTrue(runCatching { report(io) }.exceptionOrNull() is CancellationException)
        assertTrue(io.proxyCalls.isEmpty())
    }

    @Test fun malformedExitResultsAreNotReportedAsRealAddresses() {
        assertEquals(null, DiagnosticsRunner.parseCloudflareTrace("ip=999.999.999.999"))
        assertEquals(null, DiagnosticsRunner.parseIpinfo("""<html>{"ip":"203.0.113.2"}</html>"""))
        assertEquals(null, DiagnosticsRunner.parseIpinfo("""{"ip":"1.2.3.888"}"""))
    }
}
