package com.wisp.core.compile

import com.wisp.core.parse.ProfileParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class WindowsProcessScopeCompileTest {
    private val sampleConfig = requireNotNull(
        ProfileParser.parse(
            text = "ss://YWVzLTEyOC1nY206cGFzcw@1.2.3.4:8388#JP-01",
            profileId = "p_win",
            name = "Test",
            updatedAt = "2026-12-28T00:00:00Z",
        ).config,
    )

    @Test
    fun windowsAllowModeEmitsInvertedProcessNameDirectRuleAndNoAndroidIncludePackage() {
        val settings = EffectiveSettings(
            enableTun = true,
            enableMixedInbound = true,
            useProcessNameForApps = true,
            perAppMode = PerAppMode.ALLOW,
            allowPackages = listOf("chrome.exe", "Code.exe"),
        )
        val compiled = Compiler.compile(sampleConfig, ProxyMode.RULE, settings)
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val tun = root["inbounds"]!!.jsonArray.first { it.jsonObject["type"]!!.jsonPrimitive.content == "tun" }.jsonObject
        assertNull(tun["include_package"])
        assertNull(tun["exclude_package"])

        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray
        val procRule = rules.firstOrNull {
            it.jsonObject["process_name"] != null && it.jsonObject["invert"]?.jsonPrimitive?.content == "true"
        }?.jsonObject
        assertNotNull(procRule)
        assertEquals("direct", procRule!!["outbound"]!!.jsonPrimitive.content)
        val names = procRule["process_name"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("Code.exe", "chrome.exe"), names)
    }

    @Test
    fun windowsDisallowModeEmitsDirectProcessNameRule() {
        val settings = EffectiveSettings(
            enableTun = true,
            enableMixedInbound = true,
            useProcessNameForApps = true,
            perAppMode = PerAppMode.DISALLOW,
            disallowPackages = listOf("steam.exe"),
        )
        val compiled = Compiler.compile(sampleConfig, ProxyMode.RULE, settings)
        val root = Json.parseToJsonElement(compiled.configJson).jsonObject
        val rules = root["route"]!!.jsonObject["rules"]!!.jsonArray
        val procRule = rules.firstOrNull {
            it.jsonObject["process_name"] != null && it.jsonObject["invert"] == null
        }?.jsonObject
        assertNotNull(procRule)
        assertEquals("direct", procRule!!["outbound"]!!.jsonPrimitive.content)
        assertEquals(listOf("steam.exe"), procRule["process_name"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun mixedOnlyGlobalScopeNormalizesNamesAndKeepsProbeRoutesFirst() {
        val settings = EffectiveSettings(
            enableTun = false, enableMixedInbound = true, useProcessNameForApps = true,
            perAppMode = PerAppMode.ALLOW, allowPackages = listOf(" Code.exe ", "Code.exe", ""),
        )
        val compiled = Compiler.compile(sampleConfig, ProxyMode.GLOBAL, settings)
        val route = Json.parseToJsonElement(compiled.configJson).jsonObject.getValue("route").jsonObject
        val rules = route.getValue("rules").jsonArray.map { it.jsonObject }
        val process = rules.single { "process_name" in it }
        assertEquals(listOf("Code.exe"), process.getValue("process_name").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("true", process.getValue("invert").jsonPrimitive.content)
        assertTrue(rules.indexOf(process) > rules.indexOfFirst { it["action"]?.jsonPrimitive?.content == "hijack-dns" })
        assertEquals("true", route.getValue("find_process").jsonPrimitive.content)
    }

    @Test
    fun windowsAllowModeWithEmptyProcessesFailsFast() {
        val settings = EffectiveSettings(
            enableTun = true,
            enableMixedInbound = true,
            useProcessNameForApps = true,
            perAppMode = PerAppMode.ALLOW,
            allowPackages = emptyList(),
        )
        val err = assertThrows(IllegalArgumentException::class.java) {
            Compiler.compile(sampleConfig, ProxyMode.RULE, settings)
        }
        assertTrue(err.message.orEmpty().contains("E-APP-001"))
    }
}
