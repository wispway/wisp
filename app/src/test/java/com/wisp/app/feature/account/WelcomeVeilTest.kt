package com.wisp.app.feature.account

import com.wisp.app.service.cloud.CloudAuthConfig
import com.wisp.core.model.WispJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeVeilTest {
    @Test
    fun resolveWelcomeKindDistinguishesFirstLaunchPostUpdateAndDailyLaunch() {
        assertEquals(AppWelcomeKind.FIRST_LAUNCH, resolveAppWelcomeKind(null, "2.5.0"))
        assertEquals(AppWelcomeKind.FIRST_LAUNCH, resolveAppWelcomeKind("", "2.5.0"))
        assertEquals(AppWelcomeKind.POST_UPDATE, resolveAppWelcomeKind("2.4.0", "2.5.0"))
        assertNull(resolveAppWelcomeKind("2.5.0", "2.5.0"))
    }

    @Test
    fun cloudAuthConfigSupportsExtensibleProvidersWithoutBreakingLegacyPayloads() {
        val legacy = WispJson.json.decodeFromString<CloudAuthConfig>("""{"requireInvite":false}""")
        assertTrue(legacy.providers.isEmpty())

        val extended = WispJson.json.decodeFromString<CloudAuthConfig>(
            """{"requireInvite":true,"providers":[{"id":"google","label":"Google","authUrl":"https://example.com/oauth/google"}]}""",
        )
        assertTrue(extended.requireInvite)
        assertEquals("Google", extended.providers.single().label)
    }
}
