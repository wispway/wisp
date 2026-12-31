package com.wisp.app

import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.ConnectivityUiState
import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.ProbeCatalog
import com.wisp.app.data.ProbeNodeKey
import com.wisp.app.data.SpeedState
import com.wisp.app.data.buildProbeCatalog
import com.wisp.app.ui.ConnectivityRowDisplay
import com.wisp.app.ui.addressCheckLabel
import com.wisp.app.ui.connectivityRowDisplay
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityPresentationTest {
    private fun catalog(count: Int): ProbeCatalog {
        val s = ProfileSummary(
            id = "p1", name = "A", updatedAt = "2026-12-24T00:00:00Z",
            sourceKind = "share_links", sourceUrl = "http://example.com/sub", nodes = count, revision = "r1",
        )
        val nodes = (0 until count).map { i ->
            Node(
                id = "n$i", name = "节点$i", type = NodeTypes.SHADOWSOCKS,
                server = "10.0.2.2", port = 2000 + i, params = NodeParams(method = "aes-128-gcm", password = "p"),
            )
        }
        return buildProbeCatalog(listOf(s), mapOf("p1" to WispConfig(id = "p1", name = "A", nodes = nodes)), 1L)
    }

    private fun keyed(cat: ProbeCatalog, i: Int) = ProbeNodeKey("p1", "n$i", cat.entries[i].key.paramHash)

    @Test
    fun homeRowMapsGaugeProgressResultAndPartialWithoutMixingDenominator() {
        val cat = catalog(24)
        val untested = connectivityRowDisplay(ConnectivityUiState(catalog = cat))
        assertEquals(ConnectivityRowDisplay.Kind.UNTESTED, untested.kind)
        assertNull(untested.text)

        val results = (0 until 8).associate { keyed(cat, it) to SpeedState.Success(80 + it, 1L) } +
            (8 until 24).associate { keyed(cat, it) to SpeedState.Testing }
        val running = connectivityRowDisplay(ConnectivityUiState(catalog = cat, results = results, running = true))
        assertTrue(running.running)
        assertEquals("8/24", running.text)

        val finishedResults = (0 until 21).associate { keyed(cat, it) to SpeedState.Success(86, 1L) } +
            (21 until 24).associate { keyed(cat, it) to SpeedState.Failed }
        val done = connectivityRowDisplay(ConnectivityUiState(catalog = cat, results = finishedResults, running = false))
        assertEquals(ConnectivityRowDisplay.Kind.COMPLETED, done.kind)
        assertEquals("21/24 可用", done.text)
        assertFalse(done.running)

        val partial = connectivityRowDisplay(
            ConnectivityUiState(catalog = cat, results = mapOf(keyed(cat, 0) to SpeedState.Success(86, 1L))),
        )
        assertEquals(ConnectivityRowDisplay.Kind.PARTIAL, partial.kind)
        assertEquals("1/24 已测", partial.text)
    }

    @Test
    fun addressLabelsKeepReachabilitySeparateFromNodeResults() {
        assertEquals("未测", addressCheckLabel(null))
        assertEquals("未测", addressCheckLabel(AddressCheckState.Untested))
        assertEquals("检查中", addressCheckLabel(AddressCheckState.Checking))
        assertEquals("可达", addressCheckLabel(AddressCheckState.Reachable))
        assertEquals("不可达", addressCheckLabel(AddressCheckState.Failed("HTTP 403")))
        assertEquals("已取消", addressCheckLabel(AddressCheckState.Cancelled))
    }

    @Test
    fun cancelledRowsAreNotFailedOrTestedAndSingleNodeHasARealResult() {
        val cat = catalog(3)
        val cancelled = cat.entries.associate { it.key to SpeedState.Cancelled }
        val state = ConnectivityUiState(catalog = cat, results = cancelled, lastRunCancelled = true)
        assertEquals(0, state.summary.completed)
        assertFalse(state.summary.hasFailures)
        assertEquals("已取消", connectivityRowDisplay(state).text)
        val partial = state.copy(results = cancelled + (keyed(cat, 0) to SpeedState.Success(84, 1L)))
        assertEquals("1/3 已测", connectivityRowDisplay(partial).text)
        val single = catalog(1)
        val done = ConnectivityUiState(catalog = single, results = mapOf(keyed(single, 0) to SpeedState.Success(84, 1L)))
        assertEquals("84 ms", connectivityRowDisplay(done).text)
        assertEquals("查看结果", connectivityRowDisplay(done, latencyVisible = true).text)
        val failed = done.copy(results = mapOf(keyed(single, 0) to SpeedState.Failed))
        assertEquals("未测得", connectivityRowDisplay(failed, en = false).text)
        assertEquals("No reply", connectivityRowDisplay(failed, en = true).text)
        for (en in listOf(false, true)) {
            assertTrue(connectivityRowDisplay(failed, en = en).noReply)
            assertFalse(connectivityRowDisplay(failed, latencyVisible = true, en = en).noReply)
            assertFalse(connectivityRowDisplay(done, en = en).noReply)
        }
    }
}
