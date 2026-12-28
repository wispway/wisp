package com.wisp.desktop

import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTarget
import com.wisp.desktop.cloud.DesktopAuthProvider
import com.wisp.desktop.cloud.DesktopCloudResult
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.runtime.WindowsGlobalHotkeyManager
import com.wisp.desktop.runtime.DesktopHotkeyAction
import com.wisp.desktop.ui.screens.resolveStaticExit
import java.net.URI
import java.net.URLDecoder
import com.wisp.core.parse.NodeRenameRule
import com.wisp.desktop.cloud.DesktopOAuthFlow
import com.wisp.desktop.cloud.OAuthCallbackOutcome
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.runtime.DesktopNetworkInfo
import com.wisp.desktop.runtime.DesktopNetworkSceneMonitor
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.HotkeySpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopPowerToolsAndOAuthTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun hotkeySpecParsesValidCombosAndRejectsInvalid() {
        val valid = HotkeySpec.parse("Ctrl+Alt+W")
        assertNotNull(valid)
        assertEquals('W'.code, valid!!.vkCode)
        assertTrue(valid.modifiers != 0)

        val fnKey = HotkeySpec.parse("Ctrl+Shift+F9")
        assertNotNull(fnKey)
        assertEquals(0x78, fnKey!!.vkCode)

        assertEquals(fnKey, HotkeySpec.parse("Ctrl+Shift+F09"))
        val manager = WindowsGlobalHotkeyManager {}
        manager.close()
        assertTrue(manager.applyBindings(true, mapOf(DesktopHotkeyAction.CYCLE_MODE to "Ctrl+Shift+F9")).isEmpty())
        assertNull(HotkeySpec.parse(""))
        assertNull(HotkeySpec.parse("W")) // requires modifier
        assertNull(HotkeySpec.parse("Ctrl+UnknownKey"))
    }

    @Test
    fun networkSceneMonitorParsesEnglishAndChineseNetshAndResolvesModes() {
        val en = """
            There is 1 interface on the system:
                Name                   : Wi-Fi
                State                  : connected
                SSID                   : Home-5G
                BSSID                  : aa:bb:cc:dd:ee:ff
        """.trimIndent()
        assertEquals("Home-5G", DesktopNetworkSceneMonitor.parseNetshWifiSsid(en))

        val zh = """
            系统上有 1 个接口:
                名称                   : WLAN
                状态                   : 已连接
                SSID                   : Office_Corp
                BSSID                  : 11:22:33:44:55:66
        """.trimIndent()
        assertEquals("Office_Corp", DesktopNetworkSceneMonitor.parseNetshWifiSsid(zh))

        val disconnected = """
                Name                   : Wi-Fi
                State                  : disconnected
                SSID                   : Home-5G
        """.trimIndent()
        assertNull(DesktopNetworkSceneMonitor.parseNetshWifiSsid(disconnected))

        assertEquals("Office_Corp", DesktopNetworkSceneMonitor.parseNetshWifiSsid(zh + "\n" + disconnected))
        val rules = mapOf("Home-5G" to ProxyMode.DIRECT, "Cafe" to ProxyMode.GLOBAL)
        assertEquals("Home-5G" to ProxyMode.DIRECT, DesktopNetworkSceneMonitor.resolveSceneMode(DesktopNetworkInfo(wifiSsid = "home-5g"), rules, ProxyMode.RULE))
        assertEquals("有线网络" to ProxyMode.RULE, DesktopNetworkSceneMonitor.resolveSceneMode(DesktopNetworkInfo(wifiSsid = null, hasEthernet = true), rules, ProxyMode.RULE))
        assertNull(DesktopNetworkSceneMonitor.resolveSceneMode(DesktopNetworkInfo(wifiSsid = "Unknown"), rules, null))
    }

    @Test
    fun networkProbeTimesOutEvenWithAnOpenOutputPipe() = runBlocking {
        val proc = ProcessBuilder(if (java.io.File.separatorChar == '\\') listOf("cmd.exe", "/c", "set /p wait=") else listOf("cat")).start()
        try {
            assertNull(DesktopNetworkSceneMonitor.readNetsh(proc, 100))
            assertTrue(proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            proc.destroyForcibly()
        }
    }

    @Test
    fun ruleInspectorNeverSubstitutesAnUnrelatedFirstNode() {
        val cfg = WispConfig(nodes = listOf(Node("a"), Node("b")), defaultProxy = "outer", groups = listOf(
            Group("outer", members = listOf("inner")), Group("inner", members = listOf("a", "b")),
            Group("auto", type = GroupType.URL_TEST, members = listOf("a")), Group("loop", members = listOf("loop")),
        ))
        fun resolve(target: PolicyTarget) = resolveStaticExit(cfg, target, mapOf("inner" to "b"))?.id
        assertEquals("b", resolve(PolicyTarget.PROXY))
        assertEquals("b", resolve(PolicyTarget.node("b")))
        assertNull(resolve(PolicyTarget.group("loop")))
        assertNull(resolve(PolicyTarget.group("auto")))
        assertNull(resolve(PolicyTarget.chain("chain")))
    }

    @Test
    fun desktopOAuthListenerUsesAdvertisedAddressAndExactPath() = runBlocking {
        val paths = DesktopPaths(tmp.root)
        val account = DesktopAccountStore(paths).apply { initialize() }
        val service = DesktopCloudService(account, DesktopPolicyStore(paths))
        val result = DesktopOAuthFlow.signIn(DesktopAuthProvider(authUrl = "https://example.org/start?x=1#section"), service, 2000) { uri ->
            assertEquals("section", uri.fragment)
            val encoded = uri.rawQuery.substringAfter("redirect_uri=").substringBefore('&')
            val target = URLDecoder.decode(encoded, Charsets.UTF_8)
            fun request(path: String) = (URI(target + path).toURL().openConnection() as java.net.HttpURLConnection).run {
                connectTimeout = 1500
                readTimeout = 1500
                try { responseCode } finally { disconnect() }
            }
            assertEquals(404, request("/other"))
            assertEquals(200, request("?error=oauth_denied"))
            true
        }
        assertEquals(DesktopOAuthFlow.friendlyErrorMessage("oauth_denied"), (result as DesktopCloudResult.Error).message)
    }

    @Test
    fun profileOverrideFiltersInfoNodesExcludesKeywordsAndRenames() = runBlocking {
        val paths = DesktopPaths(tmp.root)
        val store = DesktopProfileStore(paths)
        store.initialize()
        val raw = """
            ss://YWVzLTEyOC1nY206cGFzcw@1.1.1.1:8388#%E5%89%A9%E4%BD%99%E6%B5%81%E9%87%8F%3A100GB
            ss://YWVzLTEyOC1nY206cGFzcw@2.2.2.2:8388#HK-Test-01
            ss://YWVzLTEyOC1nY206cGFzcw@3.3.3.3:8388#JP-Tokyo-01
            ss://YWVzLTEyOC1nY206cGFzcw@4.4.4.4:8388#US-Expire-01
        """.trimIndent()
        val imported = store.importFromText(rawText = raw, name = "MySub").getOrThrow()
        assertEquals(4, imported.meta.nodeCount)

        val updated = store.updateProfileOverride(
            imported.meta.id,
            DesktopProfileOverride(
                filterInfoNodes = true,
                excludeKeywords = listOf("Expire"),
                renameRules = listOf(NodeRenameRule(pattern = "JP-", replacement = "日本-")),
            ),
        ).getOrThrow()
        assertEquals(2, updated.config.nodes.size)
        val id = imported.meta.id
        val index = paths.profilesDir.resolve("index.json")
        val saved = index.readBytes()
        index.delete()
        index.mkdir()
        index.resolve("block").writeText("block")
        assertTrue(store.importFromText(raw.replace("HK-Test", "BAD"), "Broken", existingId = id).isFailure)
        index.deleteRecursively()
        index.writeBytes(saved)
        val reloaded = DesktopProfileStore(paths).apply { initialize() }
        val original = reloaded.exportVaultPayload().profiles.single().rawContent!!
        assertTrue(original.contains("US-Expire-01"))
        assertEquals(imported.config, reloaded.updateProfileOverride(id, DesktopProfileOverride()).getOrThrow().config)
        assertTrue(reloaded.deleteProfile(id))
        assertEquals(listOf("index.json"), paths.profilesDir.list()!!.toList())
        assertTrue(updated.config.nodes.any { it.name == "HK-Test-01" })
        assertTrue(updated.config.nodes.any { it.name == "日本-Tokyo-01" })
    }

    @Test
    fun settingsStorePeekInitialReadsPersistedWelcomeVersionSynchronously() = runBlocking {
        val paths = DesktopPaths(tmp.root)
        val store = DesktopSettingsStore(paths)
        assertNull(store.peekInitial().lastSeenWelcomeVersion)
        store.initialize()
        store.update { it.copy(darkTheme = true, lastSeenWelcomeVersion = "2.6.0") }

        val freshStore = DesktopSettingsStore(paths)
        val peeked = freshStore.peekInitial()
        assertEquals(true, peeked.darkTheme)
        assertEquals("2.6.0", peeked.lastSeenWelcomeVersion)
    }

    @Test
    fun updateCheckerPrioritizesExeInstallerOverMsi() {
        val gh = DesktopUpdateChecker.parseGitHubRelease(
            """{"tag_name":"v2.7.0","assets":[
                {"name":"helper.exe","browser_download_url":"https://example.org/helper.exe"},
                {"name":"Wisp-2.7.0-windows-x64.msi","browser_download_url":"https://example.org/Wisp.msi"},
                {"name":"Wisp-2.7.0-windows-x64-setup.exe","browser_download_url":"https://example.org/Wisp-setup.exe"},
                {"name":"SHA256SUMS.txt","browser_download_url":"https://example.org/SHA256SUMS.txt"}
            ]}""",
            "2.6.0",
        )
        assertEquals("Wisp-2.7.0-windows-x64-setup.exe", gh.assetName)
        assertEquals("https://example.org/Wisp-setup.exe", gh.downloadUrl)
    }

    @Test
    fun oauthFlowGeneratesValidPkceAndParsesCallbacks() {
        val pkce = DesktopOAuthFlow.generatePkce()
        assertTrue(pkce.verifier.length in 43..128)
        assertTrue(pkce.challenge.length in 43..128)
        assertNotEquals(pkce.verifier, pkce.challenge)

        val url = DesktopOAuthFlow.buildAuthorizeUrl(
            "https://sync.example.com/v1/auth/oauth/github/start",
            "http://127.0.0.1:41234/oauth/callback",
            pkce.challenge,
        )
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A41234%2Foauth%2Fcallback"))

        assertEquals(
            OAuthCallbackOutcome.Code("abc123", "github"),
            DesktopOAuthFlow.parseCallbackQuery("code=abc123&provider=github"),
        )
        assertEquals(
            OAuthCallbackOutcome.Error("invite_required"),
            DesktopOAuthFlow.parseCallbackQuery("error=invite_required"),
        )
    }
}
