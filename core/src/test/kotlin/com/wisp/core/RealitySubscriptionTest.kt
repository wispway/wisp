package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.WispJsonImporter
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class RealitySubscriptionTest {
    private val key = "A".repeat(43)
    private val uuid = "11111111-2222-4333-8444-555555555555"
    private val link = "vless://$uuid@node.example:443?security=reality&sni=tls.example&pbk=$key" +
        "&type=tcp&sid=0012&flow=xtls-rprx-vision#Solo"
    private val yaml = """
        proxies:
          - name: Solo
            type: vless
            server: node.example
            port: 443
            uuid: $uuid
            tls: true
            servername: tls.example
            reality-opts:
              public-key: $key
              short-id: 0012
    """.trimIndent()
    private fun parse(text: String, url: String? = null) =
        ProfileParser.parse(text, "p_test", "Test", "2026-12-23T00:00:00Z", url)

    @Test fun acceptsStandardKeyAndLegacyAliasButNotMissingKey() {
        for (text in listOf(link, link.replace("pbk=", "pb="), link.replace("pbk=", "pb=wrong&pbk="))) {
            val cfg = requireNotNull(parse(text).config)
            assertEquals(key, cfg.nodes.single().tls?.reality?.publicKey)
            assertEquals(cfg.nodes.single().id, cfg.groups.single().members.single())
            assertEquals(cfg.defaultProxy, cfg.rules.single().target)
        }
        assertFalse(parse(link.replace("&pbk=$key", "")).ok)
    }

    @Test fun wrappedSubscriptionAndExportRoundTrip() {
        val url = "https://subscription.example/only-one"
        for (encoder in listOf(Base64.getEncoder(), Base64.getUrlEncoder().withoutPadding())) {
            val data = encoder.encodeToString(("\uFEFF" + link + "测试").toByteArray()).chunked(37).joinToString("\r\n")
            val cfg = requireNotNull(parse("\uFEFF$data", url).config)
            assertEquals(url, cfg.source.url)
            assertEquals("0012", cfg.nodes.single().tls?.reality?.shortId)
            val exported = WispJsonImporter.export(cfg)
            assertFalse(exported.contains(url))
            val restored = requireNotNull(parse(exported).config)
            assertNull(restored.source.url)
            assertEquals(cfg.nodes, restored.nodes)
        }
    }

    @Test fun yamlRetainsLeadingZeroAndKernelNeedsFingerprint() {
        val cfg = requireNotNull(parse(yaml).config)
        val root = Json.parseToJsonElement(Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings()).configJson).jsonObject
        val tls = root.getValue("outbounds").jsonArray.first { it.jsonObject["type"] == JsonPrimitive("vless") }.jsonObject.getValue("tls").jsonObject
        assertEquals(JsonPrimitive("0012"), tls.getValue("reality").jsonObject["short_id"])
        assertEquals(JsonPrimitive("chrome"), tls.getValue("utls").jsonObject["fingerprint"])
        assertEquals(JsonPrimitive("gvisor"), root.getValue("inbounds").jsonArray.first { it.jsonObject["type"] == JsonPrimitive("tun") }.jsonObject["stack"])
        assertEquals(JsonPrimitive("dns-remote"), root.getValue("dns").jsonObject["final"])
    }

    @Test fun onlyResolveAtFirstAvailableIpRuleThatNeedsIt() {
        val cfg = requireNotNull(parse(yaml + "\n" + """
            rules:
              - GEOIP,CN,DIRECT,no-resolve
              - IP-CIDR,192.0.2.0/24,REJECT,no-resolve
              - GEOIP,US,DIRECT
              - DOMAIN,example.org,Solo
              - IP-CIDR,198.51.100.0/24,DIRECT
              - IP-CIDR6,2001:db8::/32,DIRECT
              - MATCH,DIRECT
        """.trimIndent()).config)
        assertEquals(true, cfg.rules.first().noResolve)
        fun route(mode: ProxyMode) = Json.parseToJsonElement(Compiler.compile(cfg, mode, EffectiveSettings(),
            resources = ResourceSnapshot(geoipFiles = mapOf("cn" to byteArrayOf(1)))).configJson).jsonObject.getValue("route").jsonObject
        fun actions(mode: ProxyMode) = route(mode).getValue("rules").jsonArray.map { it.jsonObject.getValue("action").jsonPrimitive.content }
        assertEquals(listOf("route", "route", "route", "route", "sniff", "hijack-dns", "route", "reject", "route", "resolve", "route", "route"), actions(ProxyMode.RULE))
        assertEquals(listOf("route", "route", "route", "route", "sniff", "hijack-dns"), actions(ProxyMode.GLOBAL))
        assertEquals(JsonPrimitive(cfg.defaultProxy), route(ProxyMode.GLOBAL)["final"])
    }

    @Test fun selectorCacheFollowsTheRuntimeWorkspace() {
        val cfg = requireNotNull(parse(link).config)
        for (path in listOf("work/session-a", "work/session-b", "work/verify")) {
            val compiled = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(), resources = ResourceSnapshot(workDirRel = path))
            val root = Json.parseToJsonElement(compiled.configJson).jsonObject
            val cache = root.getValue("experimental").jsonObject.getValue("cache_file").jsonObject
            assertEquals(JsonPrimitive("$path/selector.db"), cache["path"])
        }
    }

    @Test fun badDohAddressCannotSilentlySelectDefaultResolver() {
        val cfg = requireNotNull(parse(link).config)
        for (url in listOf("http://dns.example", "https://dns.example:bad", "https://dns.example:99999")) {
            assertThrows(IllegalArgumentException::class.java) {
                Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings(remoteDoh = url))
            }
        }
        val dns = com.wisp.core.util.NetUtil.parseHttps("https://[2001:db8::1]:8443/query")!!
        assertEquals("2001:db8::1", dns.host)
        assertEquals(8443, dns.port)
        assertEquals("/query", dns.path)
    }

    @Test fun emptyAllowListCannotSilentlyBecomeAllApps() {
        val cfg = requireNotNull(parse(link).config)
        val ex = assertThrows(IllegalArgumentException::class.java) {
            Compiler.compile(cfg, ProxyMode.GLOBAL, EffectiveSettings(perAppMode = PerAppMode.ALLOW))
        }
        assertTrue(ex.message.orEmpty().contains("E-APP-001"))
    }
}
