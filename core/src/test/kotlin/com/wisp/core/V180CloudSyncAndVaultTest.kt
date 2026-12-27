package com.wisp.core

import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.VaultMergeEngine
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.CloudVaultCrypto
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncSceneRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class V180CloudSyncAndVaultTest {

    @Test
    fun equalClocksAndDuplicateIdsConvergeWithoutResurrectingDeletes() {
        val live = SyncRecord("ad_settings", 20, "z", value = AdSettings(enabled = true))
        val deleted = SyncRecord<AdSettings>("ad_settings", 20, "a", deleted = true)
        val a = SyncRecord("pkg", 20, "phone", value = Targets.DIRECT)
        val b = a.copy(value = PolicyTargets.PROXY)
        val left = SyncPayload(adSettings = live, androidAppPolicies = listOf(a, a.copy(updatedAtMs = 10)))
        val right = SyncPayload(adSettings = deleted, androidAppPolicies = listOf(b))
        val merged = SyncMergeEngine.merge(left, right).merged
        assertEquals(deleted, merged.adSettings)
        assertEquals(merged, SyncMergeEngine.merge(right, left.copy(androidAppPolicies = left.androidAppPolicies.reversed())).merged)
        assertEquals(SyncMergeEngine.mergeRecords(listOf(a), listOf(b)).first, SyncMergeEngine.mergeRecords(listOf(b), listOf(a)).first)
        assertEquals(merged.revision, SyncMergeEngine.merge(merged, merged.copy(updatedAtMs = 300)).merged.revision)
    }

    @Test
    fun v1RoundTripPreservesV2DeletesAndDesktopRecords() {
        val json = com.wisp.core.model.WispJson.compact
        val old = json.decodeFromString(SyncPayload.serializer(), """{"schemaVersion":1,"windowsAppPolicies":[{"id":"pc","updatedAtMs":5,"value":"DIRECT"}]}""")
        val local = SyncPayload(proxyChains = listOf(SyncRecord("pc_removed", 7, deleted = true)))
        val merged = SyncMergeEngine.merge(local, old).merged
        assertEquals(2, merged.schemaVersion)
        assertTrue(kotlinx.serialization.json.Json.encodeToString(SyncPayload.serializer(), merged).contains("\"schemaVersion\":2"))
        assertEquals(old.windowsAppPolicies, merged.windowsAppPolicies)
        assertEquals(local.proxyChains, merged.proxyChains)
        assertEquals(merged, json.decodeFromString(SyncPayload.serializer(), json.encodeToString(SyncPayload.serializer(), merged)))
    }

    @Test
    fun syncMergeEngine_convergesOfflinePhoneAndPcEditsAndRespectsTombstones() {
        val r1Old = SyncRecord("r1", 1000L, "android-1", value = PersonalRule("r1", RuleTypes.DOMAIN, "claude.ai", PolicyTargets.PROXY))
        val r1New = SyncRecord("r1", 2000L, "win-1", value = PersonalRule("r1", RuleTypes.DOMAIN, "claude.ai", Targets.DIRECT))
        val r2Deleted = SyncRecord<PersonalRule>("r2", 3000L, "android-1", deleted = true, value = null)
        val r2OldLive = SyncRecord("r2", 1500L, "win-1", value = PersonalRule("r2", RuleTypes.DOMAIN, "old.example", Targets.DIRECT))
        val r3PcOnly = SyncRecord("r3", 2500L, "win-1", value = PersonalRule("r3", RuleTypes.DOMAIN_SUFFIX, "github.com", PolicyTargets.PROXY))

        val localPhone = SyncPayload(
            revision = 4,
            updatedAtMs = 3000L,
            globalRules = listOf(r1Old, r2Deleted),
            adSettings = SyncRecord("ad", 2200L, "android-1", value = AdSettings(enabled = true, allowDomains = listOf("ok.cn"))),
            androidAppPolicies = listOf(SyncRecord("com.uu.remote", 1800L, "android-1", value = Targets.DIRECT)),
            windowsAppPolicies = emptyList(),
            scenes = listOf(SyncRecord("s1", 1900L, "android-1", value = SyncSceneRecord("s1", "家庭 Wi-Fi", true, "WIFI_SSID", ssid = "Home"))),
        )
        val remotePc = SyncPayload(
            revision = 5,
            updatedAtMs = 2500L,
            globalRules = listOf(r1New, r2OldLive, r3PcOnly),
            adSettings = SyncRecord("ad", 1000L, "win-1", value = AdSettings(enabled = false)),
            androidAppPolicies = emptyList(),
            windowsAppPolicies = listOf(SyncRecord("steam.exe", 2400L, "win-1", value = Targets.DIRECT)),
            scenes = emptyList(),
        )

        val phoneMerged = SyncMergeEngine.merge(localPhone, remotePc)
        val pcMerged = SyncMergeEngine.merge(remotePc, localPhone)

        // Exact convergence from both sides (symmetric merge!).
        assertEquals(phoneMerged.merged.globalRules, pcMerged.merged.globalRules)
        assertEquals(phoneMerged.merged.androidAppPolicies, pcMerged.merged.androidAppPolicies)
        assertEquals(phoneMerged.merged.windowsAppPolicies, pcMerged.merged.windowsAppPolicies)
        assertEquals(phoneMerged.merged.adSettings, pcMerged.merged.adSettings)

        val byId = phoneMerged.merged.globalRules.associateBy { it.id }
        assertEquals(Targets.DIRECT, byId["r1"]?.value?.target) // newer win-1 edit wins
        assertTrue(byId["r2"]?.deleted == true) // newer android-1 tombstone wins (no resurrection!)
        assertEquals("github.com", byId["r3"]?.value?.value) // PC-only rule preserved
        assertEquals(true, phoneMerged.merged.adSettings?.value?.enabled) // newer phone ad settings win

        // Platform isolation: Android and Windows app policies never clobber each other!
        assertEquals(Targets.DIRECT, phoneMerged.merged.androidAppPolicies.single().value)
        assertEquals(Targets.DIRECT, phoneMerged.merged.windowsAppPolicies.single().value)
    }

    @Test
    fun cloudVaultCrypto_encryptsZeroKnowledgeAndRejectsWrongPassphraseOrAccountSwap() {
        val secretJson = """{"subscriptions":["https://example.com/sub?token=secret-xyz"]}"""
        val blob = CloudVaultCrypto.encrypt(
            plaintext = secretJson,
            passphrase = "my-strong-wisp-passphrase",
            accountId = "uid_10042",
            iterations = 20_000,
        )
        // Ciphertext must never leak plaintext URL or token
        assertFalse(blob.ciphertextB64.contains("secret-xyz"))
        assertEquals("AES-256-GCM", blob.algorithm)

        // Same passphrase + same accountId decrypts cleanly
        assertEquals(secretJson, CloudVaultCrypto.decrypt(blob, "my-strong-wisp-passphrase", "uid_10042"))

        // Wrong passphrase fails GCM authentication
        assertNull(CloudVaultCrypto.decrypt(blob, "wrong-passphrase", "uid_10042"))

        // Cross-account replay fails AAD verification
        assertNull(CloudVaultCrypto.decrypt(blob, "my-strong-wisp-passphrase", "uid_99999"))

        // Re-encrypting identical plaintext produces fresh salt + IV + ciphertext
        val blob2 = CloudVaultCrypto.encrypt(secretJson, "my-strong-wisp-passphrase", "uid_10042", iterations = 20_000)
        assertNotEquals(blob.ivB64, blob2.ivB64)
        assertNotEquals(blob.ciphertextB64, blob2.ciphertextB64)
    }

    @Test
    fun vaultMergeEngine_deduplicatesBySubscriptionUrlAndPreservesManualProfiles() {
        val local = com.wisp.core.sync.VaultPayload(
            updatedAtMs = 2000L,
            profiles = listOf(
                com.wisp.core.sync.VaultProfileEntry(
                    id = "win_p1",
                    name = "机场主线路（桌面重命名）",
                    sourceUrl = "https://sub.example.com/main",
                    updatedAtMs = 2000L,
                ),
                com.wisp.core.sync.VaultProfileEntry(
                    id = "win_manual",
                    name = "自建节点",
                    rawContent = "{\"nodes\":[]}",
                    updatedAtMs = 1500L,
                ),
            ),
        )
        val remote = com.wisp.core.sync.VaultPayload(
            updatedAtMs = 1800L,
            profiles = listOf(
                com.wisp.core.sync.VaultProfileEntry(
                    id = "and_p1",
                    name = "机场主线路",
                    sourceUrl = "HTTPS://SUB.EXAMPLE.COM/main",
                    updatedAtMs = 1200L,
                ),
                com.wisp.core.sync.VaultProfileEntry(
                    id = "and_p2",
                    name = "备用机场",
                    sourceUrl = "https://backup.example.com/sub",
                    updatedAtMs = 1800L,
                ),
            ),
        )
        val merged = com.wisp.core.sync.VaultMergeEngine.merge(local, remote)
        assertEquals(3, merged.profiles.size)
        assertEquals("机场主线路（桌面重命名）", merged.profiles.first { it.sourceUrl?.equals("https://sub.example.com/main", true) == true }.name)
        assertTrue(merged.profiles.any { it.sourceUrl == "https://backup.example.com/sub" })
        assertTrue(merged.profiles.any { it.id == "win_manual" && it.rawContent != null })
    }

    @Test fun vaultIdentityRespectsCaseSensitiveUrlPartsAndStableTies() {
        val a = VaultProfileEntry("one", "A", "https://EXAMPLE.org/Sub?t=Key")
        assertTrue(a.matches("two", " HTTPS://example.org/Sub?t=Key "))
        assertFalse(a.matches("two", "https://example.org/sub?t=Key"))
        assertFalse(a.matches("two", "https://example.org/Sub?t=key"))
        val x = VaultPayload(profiles = listOf(a, a.copy(id = "two", sourceUrl = "https://example.org/Sub?t=key")))
        val y = VaultPayload(profiles = listOf(a.copy(name = "B")))
        val merged = VaultMergeEngine.merge(x, y)
        assertEquals(2, merged.profiles.size)
        assertEquals(merged, VaultMergeEngine.merge(y, x))
        assertEquals(merged, VaultMergeEngine.merge(merged, merged))
    }

    @Test fun vaultKeepsUsableManualDataAndValidatesWireContract() {
        val manual = VaultProfileEntry("p_012345abcdef", "A", rawContent = "config")
        val valid = VaultPayload(profiles = listOf(manual))
        val missing = manual.copy(rawContent = null, updatedAtMs = 4)
        assertEquals(manual, VaultMergeEngine.merge(valid, VaultPayload(profiles = listOf(missing))).profiles.single())
        assertTrue(VaultMergeEngine.merge(valid, VaultPayload(profiles = listOf(missing.copy(deleted = true)))).profiles.single().deleted)
        assertFalse(VaultPayload(profiles = listOf(manual.copy(rawContent = "大".repeat(90000)))).isSupported())
        assertEquals(manual.id, manual.localIdOrNull())
        assertNull(manual.copy(id = "../other").localIdOrNull())
        val blob = CloudVaultCrypto.encrypt("test", "passphrase", "account", 20000)
        assertNull(CloudVaultCrypto.decrypt(blob.copy(algorithm = "other"), "passphrase", "account"))
        assertNull(CloudVaultCrypto.decrypt(blob.copy(kdf = "other"), "passphrase", "account"))
    }
}
