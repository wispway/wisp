package com.wisp.desktop

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.parse.ProfileParser
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopProfileOverride
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.parseExtraOverrideRules
import com.wisp.desktop.runtime.compileDesktopPreview
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DesktopWave3DiyTest {
    @Test
    fun extraOverrideRulesParseValidateAndPrependToProfile() {
        val raw = """
            # internal corp rules
            DOMAIN-SUFFIX,corp.local,DIRECT
            DOMAIN,blocked.test,REJECT
            IP-CIDR,10.20.0.0/16,DIRECT
            DOMAIN-KEYWORD,openai,PROXY
        """.trimIndent()
        val (rules, invalid) = parseExtraOverrideRules(raw, "g_main")
        assertTrue(invalid.isEmpty())
        assertEquals(4, rules.size)
        assertEquals(RuleTypes.DOMAIN_SUFFIX, rules[0].type)
        assertEquals(Targets.DIRECT, rules[0].target)
        assertEquals("g_main", rules[3].target)

        val (_, bad) = parseExtraOverrideRules("BAD-TYPE,foo,DIRECT\nIP-CIDR,not-an-ip,DIRECT", "g_main")
        assertEquals(2, bad.size)
    }

    @Test
    fun updateNodePersistsEditsAndRejectsInvalidPort() = runBlocking {
        val root = Files.createTempDirectory("wisp-wave3-node").toFile()
        try {
            val store = DesktopProfileStore(DesktopPaths(root))
            store.initialize()
            val imported = store.importFromText("trojan://secret@node.example.org:443#HK-01", "Sub1").getOrThrow()
            val orig = imported.config.nodes.single()
            val edited = orig.copy(name = "HK-Edited", port = 8443)
            val saved = store.updateNode(imported.meta.id, edited).getOrThrow()
            assertEquals("HK-Edited", saved.config.nodes.single().name)
            assertEquals(8443, saved.config.nodes.single().port)

            val invalid = store.updateNode(imported.meta.id, orig.copy(port = 99999))
            assertTrue(invalid.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun expertKernelKnobsAndPreviewCompileIntoSingBoxJson() {
        val cfg = ProfileParser.parse("trojan://secret@node.example.org:443#HK-01", "p_wave3", "Sub1", "2026-12-30T00:00:00Z").config!!
        val settings = DesktopSettings(
            expertMode = true,
            tunEnabled = true,
            fakeIp = true,
            sniffTimeoutMs = 250,
            fakeIpInet4Range = "198.20.0.0/16",
        )
        val preview = compileDesktopPreview(
            profileId = cfg.id,
            config = cfg,
            settings = settings,
            policyState = DesktopPolicyState(),
            selections = emptyMap(),
        )
        val root = Json.parseToJsonElement(preview.configJson).jsonObject
        val routeRules = root["route"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(routeRules.any { it.jsonObject["action"]?.jsonPrimitive?.content == "sniff" && it.jsonObject["timeout"]?.jsonPrimitive?.content == "250ms" })
        val dnsServers = root["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertTrue(dnsServers.any { it.jsonObject["type"]?.jsonPrimitive?.content == "fakeip" && it.jsonObject["inet4_range"]?.jsonPrimitive?.content == "198.20.0.0/16" })

        assertEquals(EffectiveSettings.DEFAULT_FAKEIP_RANGE, EffectiveSettings.normalizeFakeIpRange("bad-cidr"))
        assertEquals(50, EffectiveSettings.normalizeSniffTimeoutMs(5))
        assertEquals(1000, EffectiveSettings.normalizeSniffTimeoutMs(5000))
    }

    @Test
    fun profileOverrideExtraRulesSurviveApplyOverride() = runBlocking {
        val root = Files.createTempDirectory("wisp-wave3-ov").toFile()
        try {
            val store = DesktopProfileStore(DesktopPaths(root))
            store.initialize()
            val imported = store.importFromText("trojan://secret@node.example.org:443#HK-01", "Sub1").getOrThrow()
            val updated = store.updateProfileOverride(
                imported.meta.id,
                DesktopProfileOverride(extraRulesText = "DOMAIN-SUFFIX,intranet.corp,DIRECT"),
            ).getOrThrow()
            assertTrue(updated.config.rules.any { it.value == "intranet.corp" && it.target == Targets.DIRECT })
        } finally {
            root.deleteRecursively()
        }
    }
}
