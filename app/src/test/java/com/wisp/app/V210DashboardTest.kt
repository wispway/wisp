package com.wisp.app

import com.wisp.app.data.AppSettings
import com.wisp.app.data.EgressChecker
import com.wisp.app.data.EgressInfo
import com.wisp.app.data.HeroEgressCache
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class V210DashboardTest {

    @Test
    fun egressParsers_extractCountryCodeAndShortCode() {
        val sbRaw = """{"ip":"203.0.113.42","country":"Japan","country_code":"JP","city":"Tokyo","isp":"Cloudflare"}"""
        val sb = EgressChecker.parseIpSb(sbRaw, 48)
        assertNotNull(sb)
        assertEquals("JP", sb!!.countryCode)
        assertEquals("JP", sb.shortCode)
        assertEquals("Japan · Tokyo", sb.locationLabel)

        val ipInfoRaw = """{"ip":"198.51.100.7","country":"SG","city":"Singapore","org":"AS13335 Cloudflare"}"""
        val info = EgressChecker.parseIpInfo(ipInfoRaw, 62)
        assertNotNull(info)
        assertEquals("SG", info!!.countryCode)
        assertEquals("SG", info.shortCode)

        val fallback = EgressInfo("192.0.2.1", "", "", "", 10)
        assertEquals("IP", fallback.shortCode)
    }

    @Test
    fun heroEgressCache_fetchesOncePerKeyAndClearsCleanly() = runBlocking {
        val calls = AtomicInteger(0)
        val cache = HeroEgressCache { _, _ ->
            calls.incrementAndGet()
            ProbeOutcome.Ok(
                ProbeHttpResponse(
                    status = 200,
                    headers = emptyMap(),
                    body = """{"ip":"203.0.113.88","country":"Japan","country_code":"JP","city":"Tokyo","isp":"NTT"}""",
                    elapsedMs = 39L,
                ),
            )
        }

        cache.ensureLoaded("p1|100|n1", "n1")
        assertEquals(1, calls.get())
        assertEquals("203.0.113.88", cache.state.value.info?.ip)
        assertEquals("JP", cache.state.value.info?.shortCode)
        assertFalse(cache.state.value.loading)

        // Same key does not trigger another fetch
        cache.ensureLoaded("p1|100|n1", "n1")
        assertEquals(1, calls.get())

        // Different node key fetches fresh exit info
        cache.ensureLoaded("p1|100|n2", "n2")
        assertEquals(2, calls.get())

        cache.clear()
        assertNull(cache.state.value.key)
        assertNull(cache.state.value.info)
    }

    @Test
    fun v210UiInvariants_settingsAndBottomBarAndProxyCleanliness() {
        val root = findRepoRoot()
        val settingsSrc = File(root, "app/src/main/java/com/wisp/app/feature/settings/SettingsScreen.kt").readText()
        // Settings Appearance row must have NO right-side value text like "跟随系统 · 冰川蓝"
        val appearanceBlock = settingsSrc.substringAfter("title = \"外观与布局\"").substringBefore("onClick =")
        assertFalse(
            "外观与布局行不应再显示右侧 value 文本",
            appearanceBlock.contains("value ="),
        )
        assertTrue(settingsSrc.contains("AppSettings.CARD_HERO_EGRESS"))

        val appSrc = File(root, "app/src/main/java/com/wisp/app/ui/WispApp.kt").readText()
        // Bottom bar must remain a pure 4-tab navigation bar without Start/Stop FAB inside it
        val barBlock = appSrc.substringAfter("private fun DockedBottomBar(")
        assertFalse("底部导航栏不应内嵌启动按钮", barBlock.contains("WispStartStopFab"))

        val homeSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeScreen.kt").readText()
        assertFalse("概览页左上角不应再渲染重复配置胶囊", homeSrc.contains("WispTopProfilePill"))
        assertTrue("概览页应使用 WispHeroStatusCard", homeSrc.contains("WispHeroStatusCard"))
        assertTrue("概览页应使用 WispNetworkSpeedCard", homeSrc.contains("WispNetworkSpeedCard"))
        assertTrue("概览页应使用 WispOutboundModeCard", homeSrc.contains("WispOutboundModeCard"))

        val proxySrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/ProxyScreen.kt").readText()
        assertFalse("展开策略组副标题不应重复前缀 '实际走向 · '", proxySrc.contains("\"实际走向 · "))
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
