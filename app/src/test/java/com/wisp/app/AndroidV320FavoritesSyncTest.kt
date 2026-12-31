package com.wisp.app

import com.wisp.app.data.LocalNodeEdit
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NodeFavoriteSnapshot
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodePrefsStore
import com.wisp.app.data.PolicyState
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.app.ui.AppLang
import com.wisp.app.ui.expireLabel
import com.wisp.app.ui.relativeTime
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.sync.NodeFavoriteKey
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AndroidV320FavoritesSyncTest {
    private fun node(id: String, type: String, server: String, port: Int) = Node(
        id = id,
        name = id,
        type = type,
        server = server,
        port = port,
        params = NodeParams(password = "secret"),
    )

    @Test
    fun syncedFavoritesPreserveLocalAliasPinAndEdit() = runBlocking {
        val dir = Files.createTempDirectory("wisp-android-favs").toFile()
        try {
            var localChanges = 0
            val store = NodePrefsStore(dir) { localChanges++ }
            val n1 = node("n1", "trojan", "hk.example.org", 443)
            val n2 = node("n2", "vless", "jp.example.org", 443)
            val profiles = listOf("p1" to listOf(n1, n2))

            assertTrue(
                store.setPref(
                    "p1",
                    "n1",
                    NodePref(alias = "My HK", favorite = false, pinned = true, edit = LocalNodeEdit(sni = "cdn.example.org")),
                ),
            )
            assertEquals(0, localChanges) // favorite didn't change

            assertTrue(store.setPref("p1", "n1", store.pref("p1", "n1").copy(favorite = true)))
            assertEquals(1, localChanges)

            val snap = store.collectFavoriteSnapshot(profiles)
            val k1 = NodeFavoriteKey.forNode("trojan", "hk.example.org", 443)
            val k2 = NodeFavoriteKey.forNode("vless", "jp.example.org", 443)
            assertEquals(setOf(k1), snap.starred)
            assertEquals(setOf(k1, k2), snap.known)

            // Remote sync unstars n1 and stars n2; must not trigger localChanges or erase alias/pin/edit.
            assertTrue(store.applySyncedFavorites(profiles, setOf(k2)))
            assertEquals(1, localChanges)

            val p1n1 = store.pref("p1", "n1")
            assertFalse(p1n1.favorite)
            assertEquals("My HK", p1n1.alias)
            assertTrue(p1n1.pinned)
            assertEquals("cdn.example.org", p1n1.edit?.sni)
            assertTrue(store.pref("p1", "n2").favorite)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun buildLocalPayloadPreservesUninstalledDesktopFavorites() {
        val pcOnly = NodeFavoriteKey.forNode("vless", "pc-only.example.org", 443)
        val shared = NodeFavoriteKey.forNode("trojan", "shared.example.org", 443)
        val prev = SyncPayload(
            revision = 3L,
            updatedAtMs = 1000L,
            favoriteNodes = listOf(
                SyncRecord(pcOnly, 1000L, "win-1", deleted = false, value = true),
                SyncRecord(shared, 1000L, "win-1", deleted = false, value = true),
            ),
        )
        // Android only has `shared` installed and unstarred it; `pcOnly` is not in Android's profiles.
        val snap = NodeFavoriteSnapshot(starred = emptySet(), known = setOf(shared))
        val payload = WispCloudService.buildLocalPayload(
            policyState = PolicyState(),
            sceneState = NetworkSceneState(),
            previous = prev,
            deviceId = "android-1",
            nowMs = 2000L,
            favoriteSnapshot = snap,
        )
        val byId = payload.favoriteNodes.associateBy { it.id }
        assertFalse(byId.getValue(pcOnly).deleted)
        assertEquals(true, byId.getValue(pcOnly).value)
        assertTrue(byId.getValue(shared).deleted)
        assertEquals(2000L, byId.getValue(shared).updatedAtMs)
    }

    @Test
    fun offlineRestoreAndMissingNodesDoNotAcknowledgePendingUnstars() = runBlocking {
        val dir = Files.createTempDirectory("wisp-pending").toFile()
        try {
            val store = NodePrefsStore(dir)
            val profiles = listOf("p" to listOf(node("n", "vless", "a.example", 443)))
            val key = NodeFavoriteKey.forNode("vless", "a.example", 443)
            val previous = SyncPayload(favoriteNodes = listOf(SyncRecord(key, 1, "pc", false, true)))
            assertTrue(store.applySyncedFavorites(profiles, setOf(key)))
            assertTrue(store.updatePref("p", "n") { it.copy(favorite = false) })
            val local = store.collectFavoriteSnapshot(profiles)
            assertTrue(store.applySyncedFavorites(profiles, emptySet(), local, cloudCheckpoint = false))
            val missing = store.collectFavoriteSnapshot(emptyList())
            assertTrue(store.applySyncedFavorites(emptyList(), setOf(key), missing))
            val reopened = NodePrefsStore(dir).also { it.initialize() }
            assertTrue(reopened.restorePortableFavorites("p", profiles.single().second))
            assertFalse(reopened.pref("p", "n").favorite)
            val snapshot = reopened.collectFavoriteSnapshot(profiles)
            val payload = WispCloudService.buildLocalPayload(PolicyState(), NetworkSceneState(), previous, "phone", 2, snapshot)
            assertTrue(payload.favoriteNodes.single().deleted)
            assertTrue(reopened.applySyncedFavorites(profiles, payload.activeFavoriteKeys(), snapshot))
            assertTrue(reopened.collectFavoriteSnapshot(profiles).unstarred.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remoteUnstarWhileNodeIsMissingSurvivesRefreshAndFailedCheckpoint() = runBlocking {
        val dir = Files.createTempDirectory("wisp-missing").toFile()
        try {
            val store = NodePrefsStore(dir)
            val nodes = listOf(node("n", "vless", "a.example", 443))
            val profiles = listOf("p" to nodes)
            val key = NodeFavoriteKey.forNode("vless", "a.example", 443)
            assertTrue(store.setPref("p", "n", NodePref(alias = "Keep", pinned = true)))
            assertTrue(store.applySyncedFavorites(profiles, setOf(key)))
            val failed = runCatching { store.applySyncedFavorites(emptyList(), emptySet()) { error("checkpoint") } }
            assertEquals("checkpoint", failed.exceptionOrNull()?.message)
            val reopened = NodePrefsStore(dir).also { it.initialize() }
            assertEquals(store.state.value, reopened.state.value)
            assertTrue(reopened.pref("p", "n").favorite)
            assertTrue(reopened.applySyncedFavorites(emptyList(), emptySet()))
            assertTrue(reopened.restorePortableFavorites("p", nodes))
            assertEquals(NodePref(alias = "Keep", pinned = true), reopened.pref("p", "n"))
            assertTrue(reopened.collectFavoriteSnapshot(profiles).starred.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun previewCapsTheLastMatchingLineAndStillCountsAllLines() = runBlocking {
        val raw = List(30) { "x".repeat(500) }.joinToString("\n")
        val preview = com.wisp.app.feature.settings.configPreview(raw, "X")
        assertTrue(preview.truncated)
        assertEquals(12_000, preview.text.length)
        assertEquals(30, preview.totalLines)
    }

    @Test
    fun switchingLanguagesUpdatesPolicyOptionsAndFormatterMirror() {
        val previous = AppLang.isEnglish
        try {
            for (code in listOf("zh", "en", "zh")) {
                val strings = com.wisp.app.ui.appStringsFor(code)
                assertEquals(code == "en", strings.isEnglish)
                assertEquals(strings.isEnglish, AppLang.isEnglish)
                val options = com.wisp.app.feature.proxy.policyTargetOptions(null, true, true)
                assertEquals(strings.tr("直连", "Direct"), options.single { it.raw == "DIRECT" }.label)
            }
        } finally {
            AppLang.isEnglish = previous
        }
    }

    @Test
    fun formattersRespectEnglishFlag() {
        val prev = AppLang.isEnglish
        try {
            assertTrue(relativeTime("", en = true) == "Unknown")
            assertTrue(relativeTime("", en = false) == "未知")
            assertTrue(expireLabel(1_800_000_000L, nowMs = 1_700_000_000_000L, en = true).startsWith("Expires "))
            assertTrue(expireLabel(1_800_000_000L, nowMs = 1_700_000_000_000L, en = false).endsWith("到期"))
        } finally {
            AppLang.isEnglish = prev
        }
    }

    @Test
    fun portableFavoritesRestoreOnLaterImportAndRespectCasAndExplicitUnstar() = runBlocking {
        val dir = Files.createTempDirectory("wisp-android-portable-favs").toFile()
        try {
            val store = NodePrefsStore(dir)
            val pcNode = node("n-pc", "vless", "pc.example.org", 443)
            val pcKey = NodeFavoriteKey.forNode("vless", "pc.example.org", 443)

            // Sync arrives before the subscription is installed on Android.
            assertTrue(store.applySyncedFavorites(emptyList(), setOf(pcKey)))
            assertEquals(setOf(pcKey), store.collectFavoriteSnapshot(emptyList()).starred)

            // Later import restores the portable favorite automatically.
            assertTrue(store.restorePortableFavorites("p-later", listOf(pcNode)))
            assertTrue(store.pref("p-later", "n-pc").favorite)

            // Take a snapshot, then mutate concurrently -> CAS apply must reject stale snapshot.
            val staleSnap = store.collectFavoriteSnapshot(listOf("p-later" to listOf(pcNode)))
            assertTrue(store.updatePref("p-later", "n-pc") { it.copy(favorite = false) })
            assertFalse(store.applySyncedFavorites(listOf("p-later" to listOf(pcNode)), setOf(pcKey), expected = staleSnap))

            // Explicit local unstar must appear in unstarred so sync emits a tombstone.
            val afterUnstar = store.collectFavoriteSnapshot(listOf("p-later" to listOf(pcNode)))
            assertTrue(pcKey in afterUnstar.unstarred)
            assertFalse(pcKey in afterUnstar.starred)
        } finally {
            dir.deleteRecursively()
        }
    }
}
