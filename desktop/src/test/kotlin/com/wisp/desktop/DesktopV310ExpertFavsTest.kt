package com.wisp.desktop

import com.wisp.core.sync.NodeFavoriteKey
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DesktopV310ExpertFavsTest {
    @Test
    fun favoriteNodeKeyIsStableAndSyncedAcrossDevices() {
        val k1 = NodeFavoriteKey.forNode("VLESS", "JP.Example.ORG", 443)
        val k2 = NodeFavoriteKey.forNode("vless", "jp.example.org", 443)
        assertEquals("vless|jp.example.org|443", k1)
        assertEquals(k1, k2)

        val state = DesktopPolicyState().withFavoriteToggled(k1)
        assertTrue(k1 in state.favoriteNodes)
        assertFalse(k1 in state.withFavoriteToggled(k1).favoriteNodes)

        val local = DesktopCloudService.buildLocalPayload(state, previous = null, deviceId = "win-1", nowMs = 1000L)
        val remote = SyncPayload(
            revision = 1L,
            updatedAtMs = 2000L,
            favoriteNodes = listOf(
                SyncRecord("trojan|us.example.org|443", 2000L, "android-1", false, true),
            ),
        )
        assertTrue(local.isSupported())
        assertTrue(remote.isSupported())
        val merged = SyncMergeEngine.merge(local, remote).merged
        val activeKeys = merged.favoriteNodes.filter { !it.deleted && it.value == true }.map { it.id }.toSet()
        assertEquals(setOf(k1, "trojan|us.example.org|443"), activeKeys)
    }

    @Test
    fun importProfilePersistsCompatibilityConversionWarnings() = runBlocking {
        val root = Files.createTempDirectory("wisp-v310-warn").toFile()
        try {
            val store = DesktopProfileStore(DesktopPaths(root))
            store.initialize()
            val clashYaml = """
                proxies:
                  - name: HK-01
                    type: trojan
                    server: hk.example.org
                    port: 443
                    password: secret
                  - name: JP-01
                    type: trojan
                    server: jp.example.org
                    port: 443
                    password: secret
                proxy-groups:
                  - name: Main
                    type: fallback
                    proxies:
                      - HK-01
                      - JP-01
            """.trimIndent()
            val imported = store.importFromText(clashYaml, "ClashSub").getOrThrow()
            assertEquals(2, imported.meta.nodeCount)
            assertTrue(imported.meta.importWarnings.isNotEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
}
