package com.wisp.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.corebridge.CoreStatus
import com.wisp.app.data.SpeedState
import com.wisp.app.data.NodeProbeClient
import com.wisp.app.data.SpeedTester
import com.wisp.app.data.TestTarget
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.SubscriptionUserinfo
import com.wisp.app.data.TrafficSampler
import com.wisp.app.data.resourceWarnings
import com.wisp.app.data.warningPath
import com.wisp.app.feature.connections.displayRule
import com.wisp.app.feature.connections.routeLine
import com.wisp.app.feature.profiles.QrDecoder
import com.wisp.app.feature.profiles.packLuma
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.ImportOutcomeMapper
import com.wisp.app.service.UpdateUi
import com.wisp.app.service.ErrorCatalog
import com.wisp.app.ui.expireLabel
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.ImportReport
import com.wisp.core.model.Node
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.ResourceNeed
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseRegressionTest {
    @Test
    fun latencyRequiresFreshResultsAndClearsOnReconnect() = runBlocking {
        val probe = object : NodeProbeClient {
            override suspend fun testNode(nodeId: String, targets: List<TestTarget>, timeoutMs: Long): Int = 43
        }
        val tester = SpeedTester(this, probe)
        tester.beginSession()
        tester.testNodes(listOf("n"))
        val measured = withTimeout(2_000L) { tester.results.first { it["n"] is SpeedState.Success } }
        assertEquals(43, (measured["n"] as SpeedState.Success).delayMs)
        tester.beginSession()
        assertTrue(tester.results.value.isEmpty())
    }

    @Test
    fun rectangularCameraFrameWithRowPaddingAndOffset() {
        val text = "Wisp camera test"
        val width = 400
        val height = 240
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, width, height)
        val stride = 416
        val start = 3
        val frame = ByteBuffer.allocate(start + stride * (height - 1) + width)
        frame.position(start)
        for (y in 0 until height) for (x in 0 until width) {
            frame.put(start + y * stride + x, if (bits[x, y]) 0 else 255.toByte())
        }
        val pixels = packLuma(frame, width, height, stride, 1)!!
        assertEquals(start, frame.position())
        for (angle in listOf(0, 90, 180, 270)) {
            assertEquals(text, QrDecoder.decodeLuminance(pixels, width, height, angle))
        }
    }

    @Test
    fun stridedPixelsAndShortFrames() {
        val frame = ByteBuffer.wrap(byteArrayOf(1, 0, 2, 0, 0, 3, 0, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), packLuma(frame, 2, 2, 5, 2))
        assertNull(packLuma(frame, 2, 2, 6, 2))
        assertNull(packLuma(frame, 2, 2, 2, 2))
    }

    @Test
    fun repeatedAndStaleReadingsNeverShowPreviousSpeed() {
        fun status(bytes: Long) = CoreStatus(
            memory = 0, goroutines = 0, connectionsIn = 0, connectionsOut = 0,
            trafficAvailable = true, uplink = 0, downlink = bytes, uplinkTotal = 0, downlinkTotal = bytes,
        )
        val sampler = TrafficSampler()
        sampler.tick(1_000, status(0), 900)
        assertEquals(400L, sampler.tick(2_200, status(480), 2_100).latestDown)
        assertFalse(sampler.tick(3_200, status(480), 2_100).hasMeasurement)
        assertEquals(200L, sampler.tick(4_200, status(880), 4_100).latestDown)
        assertFalse(sampler.tick(7_200, status(880), 4_100).hasMeasurement)
        assertNull(sampler.snapshot().down.last())
    }

    @Test
    fun invalidQuotaAndExpirationAreNotDisplayed() {
        val invalid = SubscriptionUserinfo.parse("upload=9223372036854775807; download=1; total=100; expire=9223372036854775807")!!
        assertFalse(invalid.hasQuota)
        assertNull(invalid.remainingBytes)
        assertFalse(invalid.hasExpire)
    }

    @Test
    fun expiryIsEffectiveAtTheExactSecond() {
        val expiry = 1_800_000_000L
        assertFalse(expireLabel(expiry, expiry * 1000 - 1).startsWith("已于"))
        assertTrue(expireLabel(expiry, expiry * 1000).startsWith("已于"))
    }
    @Test
    fun summaryReadsOlderIndexAndPersistsOnlyResourceLocations() {
        val old = WispJson.json.decodeFromString<ProfileSummary>(
            """{"id":"p","name":"Solo","updatedAt":"t","sourceKind":"local","revision":"1"}""",
        )
        assertTrue(old.resourceWarnings.isEmpty())
        val need = ResourceNeed(ResourceKind.RULE_SET, "rs_123", displayName = "工作")
        val warnings = listOf(
            Diagnostic(Codes.W_IMPORT_GROUP_ADDED, "groups"),
            Diagnostic(Codes.W_IMPORT_RESOURCE_CACHED, need.warningPath, "not-for-index"),
        )
        val encoded = WispJson.json.encodeToString(old.copy(resourceWarnings = warnings.resourceWarnings()))
        assertFalse(encoded.contains("not-for-index"))
        val restored = WispJson.json.decodeFromString<ProfileSummary>(encoded)
        val issue = ImportOutcomeMapper.map(ImportReport(true, warnings = restored.resourceWarnings)).resourceIssues.single()
        assertEquals("规则集 工作", issue.label)
        assertTrue(issue.reusedCache)
    }

    @Test
    fun routeUsesTheRecordedExitInsteadOfTheCurrentModeOrSelection() {
        val config = WispConfig(nodes = listOf(Node(id = "n1", name = "A"), Node(id = "n2", name = "B")))
        val event = ConnectionUi("1", "test", "tcp", "http", "未知", "g", listOf("n1", "g"), 0L, 0L, 0L)
        assertEquals("A", routeLine(config, event))
        assertEquals("未知", routeLine(config, event.copy(chain = emptyList())))
        assertEquals("MATCH → B", routeLine(config, event.copy(rule = "match", outbound = "n2")))
        assertEquals("直连", routeLine(config, event.copy(outbound = "direct")))
        assertEquals(
            "应用 com.android.shell → A",
            routeLine(config, event.copy(rule = "package_name=com.android.shell", outbound = "n1")),
        )
        assertEquals("进程 curl", displayRule("process_name=curl"))
        assertEquals("IP 10.0.2.2/32", displayRule("ip_cidr=10.0.2.2/32"))
        assertEquals("域名后缀 example.com", displayRule("domain_suffix=example.com"))
        assertEquals("自定义规则", displayRule("自定义规则"))
    }

    @Test
    fun failedRecoveryDoesNotClaimTheOldSessionIsRunning() {
        val result = UpdateUi("1", ok = false, error = ErrorCatalog.describe(Codes.E_APP_004))
        assertTrue(result.failureText.contains("已断开"))
        assertFalse(result.failureText.contains("已保留"))
    }
}
