package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.CoreStatus
import com.wisp.app.data.AppSettings
import com.wisp.app.data.DefaultProxyResolver
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.TrafficHistory
import com.wisp.app.data.TrafficSampler
import com.wisp.app.feature.profiles.ImportRecognizer
import com.wisp.app.feature.profiles.PreviewPlan
import com.wisp.app.service.ErrorCatalog
import com.wisp.app.service.ImportOutcomeMapper
import com.wisp.app.ui.expireLabel
import com.wisp.app.ui.formatDurationHms
import com.wisp.app.ui.formatTrafficAmount
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.ImportReport
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseCLogicTest {

    // ------------------------------------------------------------------ ImportRecognizer

    @Test
    fun httpLinkIsPreviewedAsSubscriptionWithRedactedDomain() {
        val plan = ImportRecognizer.plan("扫码结果", "  https://sub.example.com/api/v1/client?token=SECRET  ")
        assertTrue(plan is PreviewPlan.Subscription)
        plan as PreviewPlan.Subscription
        assertEquals("https://sub.example.com  路径与令牌已隐藏", plan.summary)
        assertFalse(plan.summary.contains("SECRET"))
        assertFalse(plan.summary.contains("api"))
        assertEquals("确认并下载", plan.confirmLabel)
        assertEquals("https://sub.example.com/api/v1/client?token=SECRET", plan.rawUrl)
    }

    @Test
    fun httpWithoutHostIsInvalidAndNeverOpened() {
        val plan = ImportRecognizer.plan("扫码结果", "http://")
        assertTrue(plan is PreviewPlan.Invalid)
    }

    @Test
    fun shareLinkIsPreviewedAsContentNotSubscription() {
        val link = "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=reality&pbk=KEY#node"
        val plan = ImportRecognizer.plan("扫码结果", link)
        assertTrue(plan is PreviewPlan.Content)
        plan as PreviewPlan.Content
        assertEquals("节点链接", plan.typeTitle)
        assertEquals("确认导入", plan.confirmLabel)
        assertEquals(link, plan.text)
        assertFalse(plan.summary.contains("11111111"))
        assertFalse(plan.summary.contains("KEY"))
    }

    @Test
    fun multipleShareLinksShowCountAndSkipBlankLines() {
        val text = "vless://a@example.com:443#one\n\n  \ntrojan://pass@example.org:443#two\n"
        val plan = ImportRecognizer.plan("剪贴板", text) as PreviewPlan.Content
        assertEquals("2 个节点链接", plan.typeTitle)
    }

    @Test
    fun clashYamlAndWispJsonAreClassified() {
        val yaml = "proxies:\n  - {name: A, type: ss, server: 1.1.1.1, port: 1, cipher: aes-128-gcm, password: x}\n  - name: B\nrules:\n  - MATCH,DIRECT\n"
        val yamlPlan = ImportRecognizer.plan("剪贴板", yaml) as PreviewPlan.Content
        assertEquals("配置文件 · 约 2 个节点", yamlPlan.typeTitle)
        assertEquals(yaml.trim(), yamlPlan.text)

        val json = "{\"version\":1}"
        val jsonPlan = ImportRecognizer.plan("剪贴板", json) as PreviewPlan.Content
        assertEquals("Wisp 配置文件", jsonPlan.typeTitle)
    }

    @Test
    fun base64ShareLinkIsDecodedLocally() {
        val link = "trojan://pass@example.org:443#two"
        val encoded = java.util.Base64.getEncoder().encodeToString(link.toByteArray(Charsets.UTF_8))
        val plan = ImportRecognizer.plan("剪贴板", encoded)
        assertTrue(plan is PreviewPlan.Content)
        plan as PreviewPlan.Content
        assertEquals("节点链接", plan.typeTitle)
        assertEquals(link, plan.text)
    }

    @Test
    fun unknownTextIsInvalidAndShowsNothingSensitive() {
        val plan = ImportRecognizer.plan("扫码结果", "just some random words that are not a config")
        assertTrue(plan is PreviewPlan.Invalid)
        assertEquals("无法识别该内容", plan.typeTitle)
    }

    @Test
    fun emptyInputIsInvalid() {
        assertTrue(ImportRecognizer.plan("剪贴板", "   ") is PreviewPlan.Invalid)
    }

    @Test
    fun safeSummaryStripsCredentialsAndTruncatesLines() {
        val raw = listOf(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?pbk=KEY#n",
            "password=hunter2",
            "https://example.com/path?token=abc",
            "fourth line",
        ).joinToString("\n")
        val summary = ImportRecognizer.safeSummary(raw)
        assertFalse(summary.contains("11111111"))
        assertFalse(summary.contains("KEY"))
        assertFalse(summary.contains("hunter2"))
        assertFalse(summary.contains("token=abc"))
        assertFalse(summary.contains("fourth line"))
        assertEquals(3, summary.lines().size)
    }

    // ------------------------------------------------------------------ Import stages & resources

    @Test
    fun stagesIdentifyWhereImportStopped() {
        val downloadFail = ImportOutcomeMapper.stagesOf(
            ImportReport(false, errors = listOf(Diagnostic(Codes.E_SUB_001, "subscription", "timeout", Diagnostic.SEV_ERROR))),
        )
        assertFalse(downloadFail.downloaded)
        assertFalse(downloadFail.validated)
        assertFalse(downloadFail.applied)

        val parseFail = ImportOutcomeMapper.stagesOf(
            ImportReport(false, errors = listOf(Diagnostic(Codes.E_IMPORT_001, "input", "bad", Diagnostic.SEV_ERROR))),
        )
        assertTrue(parseFail.downloaded)
        assertFalse(parseFail.validated)
        assertFalse(parseFail.applied)

        val validateFail = ImportOutcomeMapper.stagesOf(
            ImportReport(false, errors = listOf(Diagnostic(Codes.E_VALIDATE_002, "nodes", "bad", Diagnostic.SEV_ERROR))),
        )
        assertTrue(validateFail.downloaded)
        assertFalse(validateFail.validated)

        val kernelFail = ImportOutcomeMapper.stagesOf(
            ImportReport(false, errors = listOf(Diagnostic(Codes.E_CORE_002, "kernel", "bad", Diagnostic.SEV_ERROR))),
        )
        assertEquals(true, kernelFail.downloaded)
        assertFalse(kernelFail.validated)

        val applyFail = ImportOutcomeMapper.stagesOf(
            ImportReport(false, errors = listOf(Diagnostic(Codes.E_APP_003, "storage", "disk", Diagnostic.SEV_ERROR))),
        )
        assertTrue(applyFail.downloaded)
        assertTrue(applyFail.validated)
        assertFalse(applyFail.applied)

        val ok = ImportOutcomeMapper.stagesOf(ImportReport(true, profileId = "p1"))
        assertTrue(ok.downloaded && ok.validated && ok.applied)
    }

    @Test
    fun geositeCnMissingMapsToDomesticDnsImpact() {
        val outcome = ImportOutcomeMapper.map(
            ImportReport(
                true,
                warnings = listOf(
                    Diagnostic(Codes.W_COMPILE_GEOSITE_CN_MISSING, "resources.geosite.cn", "missing", Diagnostic.SEV_WARNING),
                ),
            ),
        )
        assertEquals(1, outcome.resourceIssues.size)
        val issue = outcome.resourceIssues[0]
        assertEquals("geosite-cn", issue.label)
        assertTrue(issue.isDomesticDns)
        assertFalse(issue.reusedCache)
        assertTrue(issue.impact.contains("国内域名"))
        assertTrue(outcome.hasDomesticDnsIssue)
        assertTrue(outcome.stages!!.applied)
    }

    @Test
    fun cachedResourceKeepsCacheExplanationAndDeduplicates() {
        val warnings = listOf(
            Diagnostic(Codes.W_IMPORT_RESOURCE_CACHED, "resources.geosite.cn", "cached", Diagnostic.SEV_WARNING),
            Diagnostic(Codes.W_IMPORT_RESOURCE_CACHED, "resources.geosite.cn", "cached again", Diagnostic.SEV_WARNING),
            Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources.geoip.private", "skipped", Diagnostic.SEV_WARNING),
            Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "proxy-providers.sub", "provider", Diagnostic.SEV_WARNING),
            Diagnostic(Codes.W_IMPORT_GROUP_ADDED, "groups", "added", Diagnostic.SEV_WARNING),
            Diagnostic(Codes.W_IMPORT_MATCH_ADDED, "rules", "added", Diagnostic.SEV_WARNING),
        )
        val outcome = ImportOutcomeMapper.map(ImportReport(true, warnings = warnings))
        assertEquals(3, outcome.resourceIssues.size)
        val cn = outcome.resourceIssues[0]
        assertTrue(cn.reusedCache)
        assertTrue(cn.impact.contains("沿用本机缓存"))
        val geoip = outcome.resourceIssues[1]
        assertEquals("geoip-private", geoip.label)
        assertFalse(geoip.reusedCache)
        assertTrue(geoip.impact.contains("geoip-private"))
        val provider = outcome.resourceIssues[2]
        assertEquals("provider", provider.kind)
        assertEquals("sub", provider.label)
        assertTrue(outcome.autoAddedGroups && outcome.autoAddedMatch)
    }

    @Test
    fun resourceLabelFormatsEachKind() {
        assertEquals("geosite-cn", ImportOutcomeMapper.resourceLabel("geosite", "cn"))
        assertEquals("geoip-cn", ImportOutcomeMapper.resourceLabel("geoip", "cn"))
        assertEquals("规则集 adblock", ImportOutcomeMapper.resourceLabel("ruleset", "adblock"))
    }

    // ------------------------------------------------------------------ TrafficSampler

    private fun status(upTotal: Long, downTotal: Long, up: Long = 0, down: Long = 0, available: Boolean = true) =
        CoreStatus(
            memory = 0, goroutines = 0, connectionsIn = 0, connectionsOut = 0,
            trafficAvailable = available, uplink = up, downlink = down,
            uplinkTotal = upTotal, downlinkTotal = downTotal,
        )

    @Test
    fun samplerLeavesGapsWhenMissingOrStale() {
        val sampler = TrafficSampler()
        sampler.tick(1_000L, null, null)
        sampler.tick(2_000L, status(100, 200), 500L) // stale: older than 2.5 s
        sampler.tick(3_000L, status(100, 200, available = false), 3_000L)
        val snap = sampler.snapshot()
        assertEquals(3, snap.up.size)
        assertTrue(snap.up.all { it == null })
        assertFalse(snap.hasMeasurement)
    }

    @Test
    fun samplerComputesRatesFromTotalsAndActualDt() {
        val sampler = TrafficSampler()
        assertFalse(sampler.tick(10_000L, status(1_000, 2_000), 10_000L).hasMeasurement) // first sample only sets baseline
        val snap = sampler.tick(12_000L, status(1_400, 5_000), 12_000L)
        assertEquals(listOf<Long?>(null, 200L), snap.up)
        assertEquals(listOf<Long?>(null, 1500L), snap.down)
        assertTrue(snap.hasMeasurement)
        assertEquals(200L, snap.latestUp)
        assertEquals(1500L, snap.latestDown)
    }

    @Test
    fun samplerTreatsCounterResetAsGap() {
        val sampler = TrafficSampler()
        sampler.tick(1_000L, status(10_000, 20_000), 1_000L)
        sampler.tick(2_000L, status(11_000, 21_000), 2_000L)
        val reset = sampler.tick(3_000L, status(100, 50), 3_000L)
        assertNull(reset.up.last())
        assertNull(reset.down.last())
        // next tick measures against the new baseline
        val after = sampler.tick(4_000L, status(600, 1_050), 4_000L)
        assertEquals(500L, after.up.last())
        assertEquals(1000L, after.down.last())
    }

    @Test
    fun samplerUsesMeasuredRatesWhenOnlyPerIntervalProvided() {
        val sampler = TrafficSampler()
        sampler.tick(1_000L, status(0, 0), 1_000L)
        val snap = sampler.tick(2_000L, status(0, 0, up = 300, down = 700), 2_000L)
        assertEquals(300L, snap.up.last())
        assertEquals(700L, snap.down.last())
    }

    @Test
    fun samplerResetClearsHistoryForReconnect() {
        val sampler = TrafficSampler()
        sampler.tick(1_000L, status(100, 200), 1_000L)
        sampler.tick(2_000L, status(400, 800), 2_000L)
        sampler.reset()
        val snap = sampler.snapshot()
        assertTrue(snap.up.isEmpty() && snap.down.isEmpty())
        assertFalse(snap.hasMeasurement)
    }

    @Test
    fun trafficHistoryKeepsSharedScaleAndLatest() {
        val history = TrafficHistory(capacity = 3)
        history.push(1, 10)
        history.push(null, null)
        history.push(2, 20)
        history.push(3, 30)
        assertEquals(listOf<Long?>(null, 2L, 3L), history.upSeries())
        assertEquals(30L, history.maxBytesPerSec())
        assertEquals(3L to 30L, history.latest())
    }

    // ------------------------------------------------------------------ DefaultProxyResolver

    private fun node(id: String, name: String) = Node(id = id, name = name, type = "vless")

    private fun baseConfig(groups: List<Group>, nodes: List<Node>, defaultProxy: String = "proxy") = WispConfig(
        nodes = nodes,
        groups = groups,
        rules = emptyList(),
        dns = DnsConfig(fakeIp = true, directDns = "223.5.5.5", remoteDoh = "https://1.1.1.1/dns-query"),
        defaultProxy = defaultProxy,
    )

    @Test
    fun defaultProxyPrefersSavedSelectionAndFallsBackToFirstMember() {
        val nodes = listOf(node("n1", "A"), node("n2", "B"))
        val group = Group(id = "proxy", name = "节点选择", type = GroupType.SELECT, members = listOf("n1", "n2"))
        val config = baseConfig(listOf(group), nodes)

        val fallback = DefaultProxyResolver.view(config)
        assertEquals("n1", fallback.selectedId)
        assertEquals("A", fallback.label)
        assertEquals("n1", fallback.selectedNodeId)
        assertFalse(fallback.complex)
        assertEquals(listOf("n1", "n2"), fallback.choices.map { it.id })
        assertFalse(fallback.singleNodeId != null)

        val saved = DefaultProxyResolver.view(config, saved = mapOf("proxy" to "n2"))
        assertEquals("n2", saved.selectedId)
        assertEquals("B", saved.label)

        val stale = DefaultProxyResolver.view(config, saved = mapOf("proxy" to "gone"))
        assertEquals("n1", stale.selectedId)
    }

    @Test
    fun defaultProxyAutoChoiceUsesKernelSelectedNode() {
        val nodes = listOf(node("n1", "A"), node("n2", "B"))
        val auto = Group(id = "auto", name = "自动优选", type = GroupType.URL_TEST, members = listOf("n1", "n2"))
        val proxy = Group(id = "proxy", name = "节点选择", type = GroupType.SELECT, members = listOf("auto", "n1"))
        val config = baseConfig(listOf(proxy, auto), nodes)
        val kernel = listOf(CoreGroup(tag = "auto", type = "urltest", selectable = false, selected = "n2", isExpand = false, items = emptyList()))
        val view = DefaultProxyResolver.view(config, kernel, saved = mapOf("proxy" to "auto"))
        assertTrue(view.isAuto)
        assertEquals("自动 · B", view.label)
        assertEquals("n2", view.selectedNodeId)
        assertEquals(listOf("auto", "n1"), view.choices.map { it.id })
        assertTrue(view.choices.first().isAuto)
    }

    @Test
    fun complexDefaultResolvesSelectedNodeWithoutGuessingAutomaticChoice() {
        val nodes = listOf(node("n1", "A"), node("n2", "B"))
        val auto = Group(id = "auto", type = GroupType.URL_TEST, members = listOf("n1", "n2"))
        val inner = Group(id = "inner", type = GroupType.SELECT, members = listOf("auto", "n1"))
        val proxy = Group(id = "proxy", type = GroupType.SELECT, members = listOf("inner"))
        val cfg = baseConfig(listOf(proxy, inner, auto), nodes)
        assertEquals(null, DefaultProxyResolver.resolveNodeDown(cfg, emptyList(), emptyMap(), cfg.defaultProxy))
        val live = listOf(CoreGroup("auto", "urltest", false, "n2", false, emptyList()))
        assertEquals("n2", DefaultProxyResolver.resolveNodeDown(cfg, live, emptyMap(), cfg.defaultProxy))
    }

    @Test
    fun defaultProxyComplexGroupIsNotQuickPickable() {
        val nodes = listOf(node("n1", "A"))
        val sub = Group(id = "inner", name = "内层", type = GroupType.SELECT, members = listOf("n1"))
        val proxy = Group(id = "proxy", name = "节点选择", type = GroupType.SELECT, members = listOf("inner", "n1"))
        val config = baseConfig(listOf(proxy, sub), nodes)
        val view = DefaultProxyResolver.view(config)
        assertTrue(view.complex)
        assertFalse(view.canQuickPick)
        assertEquals("节点选择", view.label)
        assertTrue(view.choices.isEmpty())
    }

    @Test
    fun singleNodeGroupReportsSingleNodeId() {
        val nodes = listOf(node("n1", "A"))
        val proxy = Group(id = "proxy", name = "节点选择", type = GroupType.SELECT, members = listOf("n1"))
        val config = baseConfig(listOf(proxy), nodes)
        val view = DefaultProxyResolver.view(config)
        assertEquals("n1", view.singleNodeId)
        assertFalse(view.canQuickPick)
    }

    @Test
    fun unknownDefaultProxyIsReportedSafely() {
        val config = baseConfig(emptyList(), listOf(node("n1", "A")), defaultProxy = "missing")
        val view = DefaultProxyResolver.view(config)
        assertEquals("未知", view.label)
        assertTrue(view.complex)
    }

    // ------------------------------------------------------------------ SubscriptionUserinfo

    @Test
    fun userinfoNeedsAllThreeTrafficFieldsForQuota() {
        assertNull(SubscriptionUserinfo.parse(null))
        assertNull(SubscriptionUserinfo.parse(""))
        val partial = SubscriptionUserinfo.parse("upload=10; download=20")
        assertNotNull(partial)
        assertNull(partial!!.usedBytes)
        assertFalse(partial.hasQuota)
        assertNull(partial.remainingBytes)
        assertFalse(partial.exhausted)

        val zeroTotal = SubscriptionUserinfo.parse("upload=10; download=20; total=0")
        assertFalse(zeroTotal!!.hasQuota)
    }

    @Test
    fun userinfoComputesRemainingAndExhausted() {
        val ok = SubscriptionUserinfo.parse("upload=100; download=200; total=1000")!!
        assertEquals(300L, ok.usedBytes)
        assertEquals(700L, ok.remainingBytes)
        assertFalse(ok.exhausted)

        val over = SubscriptionUserinfo.parse("upload=700; download=500; total=1000")!!
        assertTrue(over.exhausted)
        assertEquals(0L, over.remainingBytes)
    }

    @Test
    fun userinfoExpireIsIndependentAndNormalizesMillis() {
        val sec = SubscriptionUserinfo.parse("expire=1700000000")!!
        assertEquals(1700000000L, sec.expireEpochSec)
        assertTrue(sec.hasExpire)
        assertFalse(sec.hasQuota)

        val millis = SubscriptionUserinfo.parse("expire=1700000000000")!!
        assertEquals(1700000000L, millis.expireEpochSec)
    }

    @Test
    fun userinfoIgnoresInvalidAndNegativeValues() {
        assertNull(SubscriptionUserinfo.parse("upload=-1; download=abc; total=1.5; expire=0"))
        val mixed = SubscriptionUserinfo.parse("upload=-1; download=50; total=100; foo=bar")!!
        assertNull(mixed.upload)
        assertNull(mixed.usedBytes)
        assertEquals(100L, mixed.total)
    }

    // ------------------------------------------------------------------ Formatting & errors

    @Test
    fun formatHelpersAreStable() {
        assertEquals("00:00:00", formatDurationHms(0))
        assertEquals("01:01:01", formatDurationHms(3_661_000))
        assertEquals("1.0 KB", formatTrafficAmount(1024))
        assertTrue(formatTrafficAmount(2L * 1024 * 1024).contains("MB"))
        assertNotNull(expireLabel(1_700_000_000L, nowMs = 1_800_000_000_000L))
        assertTrue(expireLabel(1_700_000_000L, nowMs = 1_800_000_000_000L).contains("已"))
    }

    @Test
    fun errorCatalogDescribesSubscriptionAndAppFailures() {
        assertEquals("订阅更新超时", ErrorCatalog.describe(Codes.E_SUB_001).title)
        assertTrue(ErrorCatalog.describe(Codes.E_SUB_005).title.isNotBlank())
        assertTrue(ErrorCatalog.describe(Codes.E_APP_003).title.isNotBlank())
        assertTrue(ErrorCatalog.describe(Codes.E_APP_001).title.isNotBlank())
        assertTrue(ErrorCatalog.describe("E-UNKNOWN-XYZ").title.isNotBlank())
    }
}
