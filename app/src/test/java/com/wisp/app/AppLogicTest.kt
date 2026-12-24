package com.wisp.app

import com.wisp.app.data.AppSettings
import com.wisp.app.data.LogStore
import com.wisp.app.data.Redactor
import com.wisp.app.data.SettingsResolver
import com.wisp.core.compile.PerAppMode
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogicTest {
    @Test
    fun redactorRemovesCredentialsAndLinkPaths() {
        val raw = "connect vless://11111111-2222-3333-4444-555555555555@example.com:443?security=reality&pbk=ABCD#node password=hunter2 https://user:pass@sub.example.com/api?token=secret"
        val clean = Redactor.sanitize(raw)
        assertFalse(clean.contains("11111111-2222"))
        assertFalse(clean.contains("ABCD"))
        assertFalse(clean.contains("hunter2"))
        assertFalse(clean.contains("secret"))
        assertFalse(clean.contains("user:pass"))
        assertTrue(clean.contains("example.com"))
    }

    @Test
    fun logStoreKeepsAtMost2000LinesAndAppliesFilter() {
        val store = LogStore()
        for (i in 1..2100) store.add(LogStore.LEVEL_INFO, "line-$i")
        store.add(LogStore.LEVEL_ERROR, "boom")
        val lines = store.lines.value
        assertEquals(2000, lines.size)
        val text = store.exportText(LogStore.LEVEL_ERROR)
        assertTrue(text.contains("boom"))
        assertFalse(text.contains("line-"))
        assertTrue(store.exportText(null, "line-2100").contains("line-2100"))
    }

    @Test
    fun effectiveSettingsOverridesAndFiltersPackages() {
        val config = WispConfig(
            dns = DnsConfig(fakeIp = true, directDns = "223.5.5.5", remoteDoh = "https://1.1.1.1/dns-query"),
        )
        val installed = setOf("com.browser.a", "com.browser.b", "com.wisp.app")
        val settings = AppSettings(
            perAppMode = PerAppMode.ALLOW,
            allowPackages = setOf("com.browser.a", "com.wisp.app", "com.uninstalled"),
            disallowPackages = setOf("com.browser.b"),
            dnsDirect = "10.0.0.1",
            fakeIpOverride = false,
        )
        val eff = SettingsResolver.effectiveSettings(config, settings, { it in installed }, "com.wisp.app")
        assertEquals("10.0.0.1", eff.directDns)
        assertEquals("https://1.1.1.1/dns-query", eff.remoteDoh)
        assertFalse(eff.fakeIp)
        assertEquals(listOf("com.browser.a"), eff.allowPackages)
        assertTrue(eff.disallowPackages.isEmpty())
    }

    @Test
    fun cleanSelectionsDropsInvalidAndNonSelectEntries() {
        val config = WispConfig(
            groups = listOf(
                Group(id = "g_select", name = "手选", type = GroupType.SELECT, members = listOf("n1", "n2")),
                Group(id = "g_auto", name = "自动", type = GroupType.URL_TEST, members = listOf("n1", "n2")),
            ),
        )
        val res = SettingsResolver.cleanSelections(config, mapOf("g_select" to "n2", "g_auto" to "n1", "ghost" to "n1"))
        assertEquals(mapOf("g_select" to "n2"), res.selections)
        assertTrue(res.changed)
        assertEquals(2, res.warnings.size)
        assertTrue(res.warnings.any { "已移除" in it })
        assertTrue(res.warnings.any { "不是手选组" in it })
    }

    @Test
    fun logStoreStripsDuplicateCoreLevelPrefix() {
        val store = LogStore()
        store.addCore(
            listOf(
                com.wisp.app.corebridge.CoreLogLine(level = 4, message = "INFO[0036] dns: exchange example.com", timestampMs = 1L),
            ),
        )
        assertEquals("[0036] dns: exchange example.com", store.lines.value.first().message)
        store.addCore(
            listOf(
                com.wisp.app.corebridge.CoreLogLine(level = 5, message = "\u001B[35mTRACE\u001B[0m[0288] connection: closed", timestampMs = 2L),
                com.wisp.app.corebridge.CoreLogLine(level = 4, message = "\u001B[36mINFO\u001B[0m [0099] router: matched", timestampMs = 3L),
            ),
        )
        assertEquals("[0288] connection: closed", store.lines.value.drop(1).first().message)
        assertEquals("[0099] router: matched", store.lines.value[2].message)
        store.add(4, "已保存配置：测试")
        assertEquals("已保存配置：测试", store.lines.value.last().message)
    }
}
