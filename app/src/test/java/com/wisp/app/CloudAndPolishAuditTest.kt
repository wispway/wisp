package com.wisp.app

import com.wisp.app.data.PolicyDataUpdater
import com.wisp.app.feature.proxy.groupCategory
import com.wisp.app.service.cloud.CloudAnnouncement
import com.wisp.app.service.update.AppInstallEvent
import com.wisp.app.service.update.InstallState
import org.junit.Assert.*
import org.junit.Test

class CloudAndPolishAuditTest {
    @Test fun installerRejectsDoubleSubmissionAndLateCallbacks() {
        val state = InstallState()
        assertTrue(state.begin())
        assertFalse(state.begin())
        state.bind(17)
        assertFalse(state.receive(16, AppInstallEvent.Success))
        assertTrue(state.receive(17, AppInstallEvent.Failed("cancelled")))
        assertFalse(state.receive(17, AppInstallEvent.Success))
        assertTrue(state.begin())
        assertFalse(state.receive(17, AppInstallEvent.Success))
        state.bind(18)
        assertTrue(state.receive(18, AppInstallEvent.Success))
        assertEquals(AppInstallEvent.Success, state.event.value)
    }

    @Test fun coldReceiverCanFinishAnExistingSessionAndFallbackDoesNotBlockRetry() {
        val state = InstallState()
        assertFalse(state.receive(-1, AppInstallEvent.Success))
        assertTrue(state.receive(123, AppInstallEvent.Success))
        assertTrue(state.begin())
        state.bind(124)
        state.fallback()
        assertNull(state.event.value)
        assertFalse(state.receive(124, AppInstallEvent.Success))
        assertTrue(state.begin())
    }

    @Test fun staleCategoryFallsBackToAllWhenAGroupTypeDisappears() {
        assertEquals(0, groupCategory(1, false, true, true))
        assertEquals(0, groupCategory(3, true, true, false))
        assertEquals(0, groupCategory(3, false, false, true))
        assertEquals(3, groupCategory(3, true, false, true))
    }

    @Test fun dismissalIsBoundToOriginAndRevision() {
        val item = CloudAnnouncement(id = "news", title = "Hello", updatedAt = "one")
        val key = item.dismissKey("https://one.example")
        assertNotEquals(key, item.dismissKey("https://two.example"))
        assertNotEquals(key, item.copy(updatedAt = "two").dismissKey("https://one.example"))
    }

    @Test fun duplicateOrSpoofedLoopbackDatasetsAreRejected() {
        fun spec(host: String) = """{"name":"domestic_ips.txt","url":"http://$host/data","sha256":"${"a".repeat(64)}"}"""
        fun manifest(files: String) = """{"version":"2028.01","files":[$files]}"""
        assertNull(PolicyDataUpdater.parseManifest(manifest(spec("localhost.example.org"))))
        assertNull(PolicyDataUpdater.parseManifest(manifest("${spec("localhost")},${spec("localhost")}")))
    }
}
