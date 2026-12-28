package com.wisp.core.policy

import java.io.File
import kotlin.test.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PolicyUpdatesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun invalidCloudDigestIsNeverAnUnpinnedSource() {
        val url = "https://example.org/manifest"
        val fallback = "https://example.com/default"
        val sha = "a".repeat(64)
        for (invalid in listOf("", "broken", sha.dropLast(1))) {
            assertEquals(listOf(fallback to null), PolicyUpdates.sources(url to invalid, listOf(url, fallback)))
        }
        assertEquals(listOf(url to sha), PolicyUpdates.sources(url to sha, listOf(url)))
        assertFalse(PolicyUpdates.allowedUrl("http://localhost.example.org/data"))
        assertFalse(PolicyUpdates.allowedUrl("http://127.0.0.1@example.org/data"))
        assertTrue(PolicyUpdates.allowedUrl("http://127.0.0.1:1234/test"))
        assertFalse(PolicyUpdates.newer("unknown", "2026-12-01"))
        assertFalse(PolicyUpdates.newer("2026-12-01", "2027.01.01-ota"))
        assertTrue(PolicyUpdates.newer("2027.01.01-ota", "2026-12-01"))
    }

    @Test fun failedStagingPreservesMetadataAndAllPreviousFiles() {
        val root = tmp.root
        val files = mapOf("domestic_ips.txt" to "original".toByteArray())
        assertTrue(PolicyUpdates.save(root, files) { it })
        val pointer = File(root, "meta.json")
        val first = pointer.readText()
        val previous = assertNotNull(PolicyUpdates.directory(root, first))
        assertFalse(PolicyUpdates.save(root, mapOf("domestic_ips.txt" to byteArrayOf(1))) { error("write failed") })
        assertEquals(first, pointer.readText())
        assertEquals("original", File(previous, "domestic_ips.txt").readText())
        assertNull(PolicyUpdates.directory(root, "../outside"))
        assertEquals(root, PolicyUpdates.directory(root, ""))
        assertTrue(PolicyUpdates.save(root, files) { it })
        assertNotEquals(first, pointer.readText())
        assertFalse(previous.exists())
    }
}
