package com.wisp.app.feature.account

import com.wisp.app.service.cloud.AndroidOAuthBus
import com.wisp.app.service.cloud.WispCloudService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import com.wisp.app.service.cloud.CloudAuthConfig
import com.wisp.core.model.WispJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeVeilTest {
    @Test fun invisibleWelcomeSheetCannotReceiveInputDuringBloomOrFadeDelay() {
        assertFalse(welcomeSheetVisible(true, 1f))
        assertFalse(welcomeSheetVisible(false, 0f))
        assertTrue(welcomeSheetVisible(false, 1f))
    }

    @Test fun legacyAccountNoticeIdentifiesCustomOriginWithoutPrivatePath() {
        assertNull(customServerOrigin(null))
        assertNull(customServerOrigin("https://user@example.test/"))
        assertEquals("https://sync.test:8443", customServerOrigin("https://sync.test:8443/private/path"))
        assertEquals("http://[::1]:8080", customServerOrigin("http://[::1]:8080/api"))
    }

    @Test fun passwordLengthIsMeasuredInUtf8BytesNotCharacters() {
        assertTrue(WispCloudService.validNewPassword("密码测试"))
        assertFalse(WispCloudService.validNewPassword("密".repeat(43)))
        assertTrue(WispCloudService.validNewPassword("a".repeat(128)))
        assertFalse(WispCloudService.validNewPassword("a".repeat(7)))
    }

    @Test
    fun onlyCurrentAttemptDeliversOneCallbackAcrossOverlappingConsumers() = runBlocking {
        val bus = AndroidOAuthBus
        fun start() = bus.begin("https://example.com/start?lang=en#login", 7, 0)
            .substringBefore('#').substringAfter("client_state=")
        val stale = start()
        val current = start()
        assertTrue(current.isNotEmpty() && current != stale)
        val first = async(start = CoroutineStart.UNDISPATCHED) { bus.pending.first() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { bus.pending.first() }
        bus.complete(stale, "obsolete", null, null, 100)
        bus.complete(current, "new", null, null, 200)
        bus.complete(current, "duplicate", null, null, 300)
        val callback = withTimeout(1000) { first.await() }
        assertEquals("new", callback.code)
        assertEquals(7L, callback.sessionEpoch)
        assertEquals(64, callback.codeVerifier.length)
        bus.complete(start(), "expired", null, null, 600_000)
        bus.complete(start(), null, "oauth_denied", null, 400)
        assertEquals("oauth_denied", withTimeout(1000) { second.await() }.error)
    }

    @Test
    fun legacyInstallWaitsForAccountHydrationBeforeChoosingForm() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        var signedIn = false
        val kind = async(start = CoroutineStart.UNDISPATCHED) {
            initialWelcomeKind(null, ready, "2.5.0") { signedIn }
        }
        assertFalse(kind.isCompleted)
        assertNull(initialWelcomeKind("2.5.0", ready, "2.5.0") { error("not needed") })
        signedIn = true
        ready.complete(Unit)
        assertEquals(AppWelcomeKind.POST_UPDATE, kind.await())
    }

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

    @Test
    fun browserProvidersKeepEncodedParametersAndSkipUnusableEntries() {
        val cfg = WispJson.json.decodeFromString<CloudAuthConfig>(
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
