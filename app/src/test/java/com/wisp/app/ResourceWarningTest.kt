package com.wisp.app

import com.wisp.app.data.ProfileSummary
import com.wisp.app.data.activeResourceWarnings
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.policy.PolicyData
import com.wisp.core.policy.Scheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceWarningTest {
    private fun summary(scheme: String?, warnings: List<Diagnostic>) = ProfileSummary(
        id = "p1",
        name = "test",
        updatedAt = "2026-01-01T00:00:00Z",
        sourceKind = "url",
        revision = "r1",
        resourceWarnings = warnings,
        scheme = scheme,
    )

    private val geositeCn = Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources.geosite.cn")
    private val compileGeosite = Diagnostic(Codes.W_COMPILE_GEOSITE_CN_MISSING, "dns")
    private val otherMissing = Diagnostic(Codes.W_IMPORT_RESOURCE_SKIPPED, "resources.ruleset.rs1")

    @Test
    fun smartSchemeHidesStaleGeositeCnWarnings() {
        val s = summary(Scheme.SMART, listOf(geositeCn, compileGeosite, otherMissing))
        assertEquals(listOf(otherMissing), s.activeResourceWarnings())
    }

    @Test
    fun originalAndLegacyKeepGeositeCnWarnings() {
        val legacy = summary(null, listOf(geositeCn, compileGeosite))
        assertEquals(listOf(geositeCn, compileGeosite), legacy.activeResourceWarnings())
        val original = summary(Scheme.ORIGINAL, listOf(geositeCn))
        assertEquals(listOf(geositeCn), original.activeResourceWarnings())
    }

    @Test
    fun smartKeepsWarningWhenBundledDomesticDataUnavailable() {
        val s = summary(Scheme.SMART, listOf(geositeCn, compileGeosite))
        val empty = PolicyData()
        assertTrue(s.activeResourceWarnings(empty).containsAll(listOf(geositeCn, compileGeosite)))
    }
}
