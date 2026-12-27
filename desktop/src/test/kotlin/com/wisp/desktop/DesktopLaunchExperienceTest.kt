package com.wisp.desktop

import com.wisp.core.model.WispJson
import com.wisp.desktop.cloud.DesktopAuthConfig
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.ui.components.DesktopWelcomeKind
import com.wisp.desktop.ui.components.resolveDesktopWelcomeKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLaunchExperienceTest {
    @Test
    fun resolveWelcomeKindDistinguishesFirstLaunchPostUpdateAndDailyLaunch() {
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
}
