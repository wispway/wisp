package com.wisp.core.sync

import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.parse.SubscriptionQuota
import com.wisp.core.policy.PersonalRule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineBackupAndQuotaTest {
    @Test
    fun offlineBackupRoundTripsAndRejectsWrongPassphraseOrTamper() {
        val snapshot = WispOfflineSnapshot(
            exportedAtMs = 1_760_000_000_000L,
            platform = "windows",
            syncPayload = SyncPayload(
                revision = 3L,
                updatedAtMs = 1_760_000_000_000L,
                globalRules = listOf(
                    SyncRecord("r1", 1_760_000_000_000L, "dev1", false, PersonalRule("r1", RuleTypes.DOMAIN_SUFFIX, "example.com", Targets.DIRECT)),
                ),
            ),
            vault = VaultPayload(
                updatedAtMs = 1_760_000_000_000L,
                profiles = listOf(
                    VaultProfileEntry("p_001122334455", "Main Sub", sourceUrl = "https://sub.example.com/feed", updatedAtMs = 1_760_000_000_000L),
                ),
            ),
        )
        val sealed = WispOfflineBackupCrypto.seal(snapshot, "passphrase-123", iterations = 10_000)
        assertTrue(sealed.contains("\"format\": \"wisp-backup\""))
        assertFalse(sealed.contains("sub.example.com"))

        val opened = WispOfflineBackupCrypto.open(sealed, "passphrase-123").getOrThrow()
        assertEquals(snapshot, opened)

        assertTrue(WispOfflineBackupCrypto.open(sealed, "wrong-pass").isFailure)
        assertTrue(WispOfflineBackupCrypto.open(sealed.replace("wisp-backup", "other"), "passphrase-123").isFailure)
        assertFailsWith<IllegalArgumentException> { WispOfflineBackupCrypto.seal(snapshot, "short") }
    }

    @Test
    fun subscriptionQuotaParsesTrafficMillisAndExpiry() {
        val q = SubscriptionQuota.parse("upload=1073741824; download=3221225472; total=10737418240; expire=1900000000")
        assertNotNull(q)
        assertTrue(q.hasQuota)
        assertEquals(4_294_967_296L, q.usedBytes)
        assertEquals(6_442_450_944L, q.remainingBytes)
        assertEquals(0.4f, q.usedRatio, 0.001f)
        assertTrue(q.hasExpire)
        assertEquals(10L, q.remainingDays(nowMs = (1_900_000_000L - 10L * 86_400L) * 1000L))

        val ms = SubscriptionQuota.parse("expire=1900000000000")
        assertEquals(1_900_000_000L, ms?.expireEpochSec)
        assertNull(SubscriptionQuota.parse("foo=bar; upload=-5"))
    }
}
