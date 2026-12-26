package com.wisp.core

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Codes
import com.wisp.core.model.NodeTypes
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.parse.SubscriptionIntelligence
import com.wisp.core.parse.SubscriptionNotice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class V190SubscriptionAndProtocolTest {

    private val subUrl = "https://sub.provider.net/api/v1/subscribe?token=abc"

    @Test
    fun remoteSubscriptionSeparatesStructuralPlaceholderNodesVerbatimRegardlessOfLanguage() {
        val yaml = """
            proxies:
              - {name: "Account Status: Valid until 2026-12-31", type: ss, server: 127.0.0.1, port: 80, cipher: aes-256-gcm, password: "real-looking-password"}
              - {name: "🎉 Spring Maintenance Notice", type: trojan, server: 0.0.0.0, port: 1, password: "pwd"}
              - {name: "剩余流量：88 GB", type: vmess, server: 1.1.1.1, port: 443, uuid: "11111111-2222-4333-8444-555555555555", alterId: 0}
              - {name: "Placeholder UUID Banner", type: vless, server: real-host.provider.net, port: 443, uuid: "00000000-0000-0000-0000-000000000000"}
              - {name: "香港 01", type: ss, server: hk01.provider.net, port: 8388, cipher: aes-256-gcm, password: "strong-secret-password"}
              - {name: "日本 02", type: trojan, server: jp02.provider.net, port: 443, password: "another-secret-password"}
            proxy-groups:
              - name: Proxy
                type: select
                proxies:
                  - "Account Status: Valid until 2026-12-31"
                  - "香港 01"
                  - "日本 02"
            rules:
              - MATCH,Proxy
        """.trimIndent()

        val outcome = ProfileParser.parse(yaml, "p_1", "Provider", "2026-12-26T00:00:00Z", subUrl)
        assertTrue(outcome.ok)
        val cfg = requireNotNull(outcome.config)
        assertEquals(listOf("香港 01", "日本 02"), cfg.nodes.map { it.name })
        // Placeholder nodes must be removed from groups too
        val proxyGroup = cfg.groups.first { it.name == "Proxy" }
        assertEquals(2, proxyGroup.members.size)
        // Verbatim notices preserved without any keyword-rewriting
        assertEquals(
            listOf(
                "Account Status: Valid until 2026-12-31",
                "🎉 Spring Maintenance Notice",
                "剩余流量：88 GB",
                "Placeholder UUID Banner",
            ),
            outcome.notices.map { it.text },
        )
        assertTrue(outcome.notices.all { it.source == SubscriptionNotice.SOURCE_NODE })
    }

    @Test
    fun localManualImportNeverStripsLoopbackOrLanNodes() {
        val localLink = "socks5://user:pass@127.0.0.1:1080#LocalSocks\n" +
            "ss://YWVzLTI1Ni1nY206c2VjcmV0@192.168.1.5:8388#LanSS"
        val outcome = ProfileParser.parse(localLink, "p_local", "Local", "2026-12-26T00:00:00Z", sourceUrl = null)
        assertTrue(outcome.ok)
        assertEquals(listOf("LocalSocks", "LanSS"), outcome.config!!.nodes.map { it.name })
        assertTrue(outcome.notices.isEmpty())
    }

    @Test
    fun allPlaceholderNodesProduceEmptyNodesErrorWithVerbatimNotice() {
        val yaml = """
            proxies:
              - {name: "Service paused for billing", type: ss, server: 0.0.0.0, port: 1, cipher: aes-256-gcm, password: "0"}
        """.trimIndent()
        val outcome = ProfileParser.parse(yaml, "p_2", "Paused", "2026-12-26T00:00:00Z", subUrl)
        assertFalse(outcome.ok)
        assertTrue(outcome.validFormatEmptyNodes)
        assertEquals(Codes.E_SUB_EMPTY_NODES, outcome.errors.first().code)
        assertTrue(outcome.errors.first().message.contains("Service paused for billing"))
        assertEquals(listOf("Service paused for billing"), outcome.notices.map { it.text })
    }

    @Test
    fun userExcludeKeywordsFilterNodesAndGroupsCleanly() {
        val yaml = """
            proxies:
              - {name: "香港 01", type: ss, server: hk01.provider.net, port: 8388, cipher: aes-256-gcm, password: "s1"}
              - {name: "VIP Promo Offer", type: ss, server: promo.provider.net, port: 8388, cipher: aes-256-gcm, password: "s2"}
              - {name: "日本 02", type: ss, server: jp02.provider.net, port: 8388, cipher: aes-256-gcm, password: "s3"}
        """.trimIndent()
        val outcome = ProfileParser.parse(
            yaml, "p_3", "Filtered", "2026-12-26T00:00:00Z", subUrl,
            excludeKeywords = listOf("promo"),
        )
        assertTrue(outcome.ok)
        assertEquals(listOf("香港 01", "日本 02"), outcome.config!!.nodes.map { it.name })
    }

    @Test
    fun inlineMetadataAndContentDispositionHeadersParseCleanly() {
        val b64Title = Base64.getEncoder().encodeToString("Cloud Aero".toByteArray(Charsets.UTF_8))
        val raw = """
            #profile-title: base64:$b64Title
            #profile-web-page-url: https://portal.provider.net/dashboard
            #profile-update-interval: 24
            #subscription-userinfo: upload=100; download=200; total=1000; expire=1900000000
            #announce: Maintenance Sunday 03:00
            STATUS=Remaining: 50 GB
            ss://YWVzLTI1Ni1nY206c2VjcmV0@hk01.provider.net:8388#HK-01
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        val outcome = ProfileParser.parse(encoded, "p_meta", "Temp", "2026-12-26T00:00:00Z", subUrl)
        assertTrue(outcome.ok)
        assertEquals("Cloud Aero", outcome.inlineMeta?.title)
        assertEquals("https://portal.provider.net/dashboard", outcome.inlineMeta?.webUrl)
        assertEquals(24, outcome.inlineMeta?.updateIntervalHours)
        assertEquals("upload=100; download=200; total=1000; expire=1900000000", outcome.inlineMeta?.userinfoHeader)
        assertEquals(listOf("Remaining: 50 GB", "Maintenance Sunday 03:00"), outcome.notices.map { it.text })

        assertEquals(
            "极光订阅",
            SubscriptionIntelligence.parseContentDispositionName("attachment; filename*=UTF-8''%E6%9E%81%E5%85%89%E8%AE%A2%E9%98%85.yaml"),
        )
        assertEquals(
            "MySub",
            SubscriptionIntelligence.parseContentDispositionName("attachment; filename=\"MySub.yml\""),
        )
        assertNull(SubscriptionIntelligence.parseContentDispositionName("attachment; filename=\"config.yaml\""))
    }

    @Test
    fun protocolFirstFailureClassificationWorksWithoutHardcodedKeywords() {
        // 1. Numeric userinfo expired
        val d1 = SubscriptionIntelligence.classifyFailure(
            rawBody = "",
            notices = emptyList(),
            userinfoExpired = true,
            userinfoExhausted = false,
        )
        assertEquals(Codes.E_SUB_EXPIRED, d1?.code)

        // 2. Arbitrary JSON error in any language -> verbatim passthrough
        val d2 = SubscriptionIntelligence.classifyFailure(
            rawBody = """{"code":403,"message":"账户欠费，请前往面板续订 https://secret.example/pay?t=1"}""",
            notices = emptyList(),
            userinfoExpired = false,
            userinfoExhausted = false,
        )
        assertEquals(Codes.E_SUB_SERVER_MSG, d2?.code)
        assertTrue(d2!!.message.contains("账户欠费"))
        assertFalse(d2.message.contains("secret.example"))

        // 3. Arbitrary short plain-text reply -> verbatim passthrough
        val d3 = SubscriptionIntelligence.classifyFailure(
            rawBody = "Maintenance window until 04:00 UTC",
            notices = emptyList(),
            userinfoExpired = false,
            userinfoExhausted = false,
        )
        assertEquals(Codes.E_SUB_SERVER_MSG, d3?.code)
        assertTrue(d3!!.message.contains("Maintenance window until 04:00 UTC"))

        // 4. HTML challenge page
        val d4 = SubscriptionIntelligence.classifyFailure(
            rawBody = "<!DOCTYPE html><html><head><title>Just a moment</title></head><body></body></html>",
            notices = emptyList(),
            userinfoExpired = false,
            userinfoExhausted = false,
            contentType = "text/html; charset=utf-8",
        )
        assertEquals(Codes.E_SUB_HTML, d4?.code)

        // 5. HTTP 403 with JSON reason
        val d5 = SubscriptionIntelligence.classifyFailure(
            rawBody = """{"error":"Token revoked"}""",
            notices = emptyList(),
            userinfoExpired = false,
            userinfoExhausted = false,
            httpCode = 403,
        )
        assertEquals(Codes.E_SUB_AUTH, d5?.code)
        assertTrue(d5!!.message.contains("Token revoked"))

        // 6. Valid empty YAML with stored expired userinfo
        val d6 = SubscriptionIntelligence.classifyFailure(
            rawBody = "proxies: []",
            notices = emptyList(),
            userinfoExpired = false,
            userinfoExhausted = false,
            existingExpired = true,
            validFormatEmptyNodes = true,
        )
        assertEquals(Codes.E_SUB_EXPIRED, d6?.code)
    }

    @Test
    fun singBoxJsonSubscriptionImportsAndCompilesCleanly() {
        val sbJson = """
            {
              "outbounds": [
                {"type": "direct", "tag": "direct"},
                {"type": "block", "tag": "block"},
                {"type": "selector", "tag": "Proxy", "outbounds": ["Auto", "HK-SS", "US-Socks", "JP-HTTP"]},
                {"type": "urltest", "tag": "Auto", "outbounds": ["HK-SS", "US-Socks"], "interval": "5m", "tolerance": 50},
                {"type": "shadowsocks", "tag": "HK-SS", "server": "hk.node.net", "server_port": 8388, "method": "aes-256-gcm", "password": "pw1"},
                {"type": "socks", "tag": "US-Socks", "server": "us.node.net", "server_port": 1080, "username": "u1", "password": "p1"},
                {"type": "http", "tag": "JP-HTTP", "server": "jp.node.net", "server_port": 8443, "username": "u2", "password": "p2", "tls": {"enabled": true, "server_name": "jp.node.net"}}
              ],
              "route": {
                "rules": [
                  {"domain_suffix": ["cn"], "outbound": "direct"},
                  {"domain": ["ads.bad.net"], "action": "reject"}
                ],
                "final": "Proxy"
              }
            }
        """.trimIndent()
        assertEquals(ProfileParser.Format.SING_BOX_JSON, ProfileParser.detect(sbJson))
        val outcome = ProfileParser.parse(sbJson, "p_sb", "SingBox", "2026-12-26T00:00:00Z", subUrl)
        assertTrue("Errors: ${outcome.errors}", outcome.ok)
        val cfg = requireNotNull(outcome.config)
        assertEquals(3, cfg.nodes.size)
        assertEquals(setOf(NodeTypes.SHADOWSOCKS, NodeTypes.SOCKS, NodeTypes.HTTP), cfg.nodes.map { it.type }.toSet())

        val compiled = Compiler.compile(cfg, ProxyMode.RULE, EffectiveSettings())
        val outbounds = Json.parseToJsonElement(compiled.configJson).jsonObject["outbounds"]!!.jsonArray
        val socksOut = outbounds.first { it.jsonObject["type"]?.jsonPrimitive?.content == "socks" }.jsonObject
        assertEquals("5", socksOut["version"]?.jsonPrimitive?.content)
        assertEquals("u1", socksOut["username"]?.jsonPrimitive?.content)
        val httpOut = outbounds.first { it.jsonObject["type"]?.jsonPrimitive?.content == "http" }.jsonObject
        assertEquals("u2", httpOut["username"]?.jsonPrimitive?.content)
        assertNotNull(httpOut["tls"])
    }

    @Test
    fun socksAndHttpShareLinksRoundTripAndRejectRegularWebUrls() {
        val links = """
            socks5://alice:secret@socks.node.net:1080#MySocks
            https://bob:pass@proxy.node.net:8443#MyHttpsProxy
            https://portal.provider.net/api/v1/subscribe?token=xyz
        """.trimIndent()
        val outcome = ProfileParser.parse(links, "p_sh", "Share", "2026-12-26T00:00:00Z", sourceUrl = null)
        assertTrue(outcome.ok)
        val nodes = outcome.config!!.nodes
        assertEquals(2, nodes.size)
        assertEquals(NodeTypes.SOCKS, nodes[0].type)
        assertEquals("alice", nodes[0].params.username)
        assertEquals("secret", nodes[0].params.password)
        assertEquals(NodeTypes.HTTP, nodes[1].type)
        assertEquals(true, nodes[1].tls?.enabled)

        val encodedSocks = ShareLinkEncoder.encode(nodes[0])
        assertNotNull(encodedSocks)
        assertTrue(encodedSocks!!.startsWith("socks5://"))
        val encodedHttp = ShareLinkEncoder.encode(nodes[1])
        assertNotNull(encodedHttp)
        assertTrue(encodedHttp!!.startsWith("https://"))
    }
}
