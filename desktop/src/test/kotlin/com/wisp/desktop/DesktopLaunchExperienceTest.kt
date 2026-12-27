package com.wisp.desktop

import com.wisp.core.model.WispJson
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.runtime.DesktopAppGraph
import com.wisp.desktop.runtime.DesktopUpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.assertFailsWith
import com.wisp.desktop.ui.components.DesktopWelcomeKind
import com.wisp.desktop.ui.components.resolveDesktopWelcomeKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLaunchExperienceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun closeDuringStartupJoinsHandoffAndClosedGraphCannotRestart() = runBlocking {
        val graph = DesktopAppGraph(DesktopPaths(tmp.root))
        val startup = async(start = CoroutineStart.UNDISPATCHED) { graph.initialize(elevatedHandoff = true) }
        graph.shutdown()
        assertTrue(startup.isCompleted)
        startup.await()
        assertTrue(graph.settingsStore.current().tunEnabled)
        assertFailsWith<CancellationException> { graph.initialize() }
        graph.shutdownBlocking()
    }

    @Test
    fun dismissalSurvivesWindowDisposalAndImmediateShutdown() = runBlocking {
        val paths = DesktopPaths(tmp.root)
        val graph = DesktopAppGraph(paths)
        graph.initialize()
        val lifecycle = DesktopWindowLifecycle()
        lifecycle.dismissWelcome(graph)
        lifecycle.close(minimizeToTray = true, trayInstalled = true)
        lifecycle.show()
        assertTrue(lifecycle.welcomeDismissed)
        graph.shutdown()
        val reopened = DesktopSettingsStore(paths)
        reopened.initialize()
        assertEquals(DesktopUpdateChecker.CURRENT_VERSION, reopened.current().lastSeenWelcomeVersion)
    }

    @Test
    fun resolveWelcomeKindDistinguishesFirstLaunchPostUpdateAndDailyLaunch() {
        assertEquals(DesktopWelcomeKind.POST_UPDATE, resolveDesktopWelcomeKind(null, "2.5.0", signedIn = true))
        assertEquals(DesktopWelcomeKind.FIRST_LAUNCH, resolveDesktopWelcomeKind(null, "2.5.0"))
        assertEquals(DesktopWelcomeKind.FIRST_LAUNCH, resolveDesktopWelcomeKind("   ", "2.5.0"))
        assertEquals(DesktopWelcomeKind.POST_UPDATE, resolveDesktopWelcomeKind("2.4.0", "2.5.0"))
        assertNull(resolveDesktopWelcomeKind("2.5.0", "2.5.0"))
    }

    @Test
    fun authConfigDeserializesWithAndWithoutOAuthProviders() {
        val legacy = WispJson.json.decodeFromString<DesktopAuthConfig>("""{"requireInvite":true}""")
        assertTrue(legacy.requireInvite)
        assertTrue(legacy.providers.isEmpty())

        val withOAuth = WispJson.json.decodeFromString<DesktopAuthConfig>(
            """{"requireInvite":false,"providers":[{"id":"github","label":"GitHub","authUrl":"https://example.com/oauth/github"}]}""",
        )
        assertEquals(1, withOAuth.providers.size)
        assertEquals("GitHub", withOAuth.providers.first().label)
    }

    @Test
    fun desktopSettingsRoundTripsLastSeenWelcomeVersion() {
        val original = DesktopSettings(lastSeenWelcomeVersion = "2.5.0")
        val encoded = WispJson.json.encodeToString(DesktopSettings.serializer(), original)
        val decoded = WispJson.json.decodeFromString(DesktopSettings.serializer(), encoded)
        assertEquals("2.5.0", decoded.lastSeenWelcomeVersion)
    }

    @Test
    fun browserProvidersKeepEncodedParametersAndSkipUnusableEntries() {
        val cfg = WispJson.json.decodeFromString<DesktopAuthConfig>(
            """{"requireInvite":true,"providers":[
                {"label":"Test","authUrl":" HTTPS://example.org:8443/oauth?next=a%2Fb&lang=en "},
                {"label":"Test","authUrl":"/relative"},
                {"label":"Test","authUrl":"https://example.org:65536"},
                {"label":"Test","authUrl":"file:///example"},
                {"label":"Test","authUrl":"https://user@example.org"},
                {"label":" ","authUrl":"https://example.org"}
            ]}""",
        )
        assertTrue(cfg.requireInvite)
        assertEquals("https://example.org:8443/oauth?next=a%2Fb&lang=en", cfg.browserProviders.single().authUrl)
    }
}
