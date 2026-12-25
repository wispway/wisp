package com.wisp.app

import com.wisp.app.feature.connections.appSourceText
import com.wisp.app.feature.connections.connectionMatchesQuery
import com.wisp.app.feature.connections.connectionSecondaryLine
import com.wisp.app.feature.connections.ConnectionFilterState
import com.wisp.app.feature.connections.filterConnections
import com.wisp.app.feature.connections.outboundKind
import com.wisp.app.feature.connections.resolveOutboundName
import com.wisp.app.feature.connections.singleAppPackage
import com.wisp.app.service.ConnectionUi
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionDisplayTest {
    private val config = WispConfig(nodes = listOf(Node(id = "n1", name = "香港节点"), Node(id = "n2", name = "日本节点")))

    private fun conn(
        id: String,
        dest: String,
        pkgs: List<String>,
        outbound: String = "n1",
        chain: List<String> = emptyList(),
        rule: String = "match",
    ) = ConnectionUi(
        id = id, destination = dest, network = "tcp", protocol = "tls",
        rule = rule, outbound = outbound, chain = chain, upload = 0, download = 0, createdAtMs = 1000L - id.toLong(),
        packageNames = pkgs,
    )

    @Test
    fun appSourceNeverGuessesForUnknownOrMultiPackageAndNeverCallsItDirect() {
        val unknown = conn("1", "example.com", emptyList(), outbound = "direct")
        assertEquals("未知应用", appSourceText(unknown))
        assertEquals("未知应用 · 直连", connectionSecondaryLine(appSourceText(unknown), resolveOutboundName(config, unknown)))
        assertNull(singleAppPackage(unknown))

        val multi = conn("2", "shared.com", listOf("com.a", "com.b"))
        assertEquals("2 个应用", appSourceText(multi))
        assertNull(singleAppPackage(multi))

        val single = conn("3", "app.com", listOf("com.browser"))
        assertEquals("com.browser", appSourceText(single, emptyMap()))
        assertEquals("浏览器", appSourceText(single, mapOf("com.browser" to "浏览器")))
        assertEquals("com.browser", singleAppPackage(single))
    }

    @Test
    fun searchMatchesAppLabelPackageTargetAndExit() {
        val c = conn("1", "api.example.com:443", listOf("org.mozilla.firefox"), outbound = "n2")
        val labels = mapOf("org.mozilla.firefox" to "Firefox")
        assertTrue(connectionMatchesQuery(c, labels, resolveOutboundName(config, c), "Firefox"))
        assertTrue(connectionMatchesQuery(c, labels, resolveOutboundName(config, c), "firefox"))
        assertTrue(connectionMatchesQuery(c, labels, resolveOutboundName(config, c), "example.com"))
        assertTrue(connectionMatchesQuery(c, labels, resolveOutboundName(config, c), "日本节点"))
        assertFalse(connectionMatchesQuery(c, labels, resolveOutboundName(config, c), "香港"))

        // Unknown-source rows remain searchable by target and exit.
        val unk = conn("2", "10.0.0.5:8080", emptyList(), outbound = "direct")
        assertTrue(connectionMatchesQuery(unk, emptyMap(), resolveOutboundName(config, unk), "10.0.0.5"))
        assertTrue(connectionMatchesQuery(unk, emptyMap(), resolveOutboundName(config, unk), "直连"))
    }

    @Test
    fun sameAppDifferentRequestsKeepPerConnectionExitAndFilterPreservesOrder() {
        val a1 = conn("1", "a.com", listOf("com.demo"), outbound = "n1")
        val b1 = conn("2", "b.com", listOf("com.other"), outbound = "n2")
        val a2 = conn("3", "c.com", listOf("com.demo"), outbound = "direct")
        val aUnknown = conn("4", "d.com", listOf("com.demo"), outbound = "group") // unreported exit stays 未知
        val list = listOf(a1, b1, a2, aUnknown)
        val labels = mapOf("com.demo" to "演示")

        // Same app has different exits per connection; never flatten into one fixed app route.
        val secondaries = list.map { connectionSecondaryLine(appSourceText(it, labels), resolveOutboundName(config, it)) }
        assertEquals(
            listOf("演示 · 香港节点", "com.other · 日本节点", "演示 · 直连", "演示 · 未知"),
            secondaries,
        )

        val onlyDemo = filterConnections(
            list, ConnectionFilterState(onlyPackage = "com.demo"), labels,
            kindOf = { outboundKind(config, it) }, exitLabel = { resolveOutboundName(config, it) },
        )
        assertEquals(listOf("1", "3", "4"), onlyDemo.map { it.id })
        // Direct filter inside only-this-app never reorders and keeps only recorded direct rows.
        val demoDirect = filterConnections(
            list, ConnectionFilterState(kind = 2, onlyPackage = "com.demo"), labels,
            kindOf = { outboundKind(config, it) }, exitLabel = { resolveOutboundName(config, it) },
        )
        assertEquals(listOf("3"), demoDirect.map { it.id })

        // Unknown exit (kind 0) is NOT swept into proxy (1) filter.
        val proxyOnly = filterConnections(
            list, ConnectionFilterState(kind = 1), labels,
            kindOf = { outboundKind(config, it) }, exitLabel = { resolveOutboundName(config, it) },
        )
        assertEquals(listOf("1", "2"), proxyOnly.map { it.id })
    }

    @Test
    fun oneTapClearResetsEveryFilterDimensionAndNeverMutatesConfigOrRules() {
        val active = ConnectionFilterState(query = "foo", kind = 3, onlyPackage = "com.demo")
        assertTrue(active.isActive)
        val cleared = active.cleared()
        assertEquals(ConnectionFilterState(), cleared)
        assertFalse(cleared.isActive)
    }

    @Test
    fun onlyAppRequiresUniqueAttributionEvenWhenSharedConnectionListsItFirst() {
        val all = listOf(
            conn("1", "shared", listOf("com.a", "com.b")),
            conn("2", "single", listOf("", "com.a", "com.a")),
            conn("3", "unknown", emptyList()),
        )
        val shown = filterConnections(all, ConnectionFilterState(onlyPackage = "com.a"), emptyMap(), { 1 }, { "代理" })
        assertEquals(listOf("2"), shown.map { it.id })
    }

    @Test
    fun emptySearchDoesNotResolveEveryExitOnEveryUpdate() {
        val all = listOf(conn("1", "app.com", listOf("com.a")))
        val shown = filterConnections(all, ConnectionFilterState(kind = 1), emptyMap(), { 1 }, { error("unused exit") })
        assertEquals(all, shown)
    }
}
