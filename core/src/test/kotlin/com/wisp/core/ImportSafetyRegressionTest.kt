package com.wisp.core

import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.ParseOutcome
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.TlsConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import com.wisp.core.parse.SubscriptionIntelligence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ImportSafetyRegressionTest {
    private val sub = "https://sub.demo.test/feed"
    private val outbound = """{"type":"http","tag":"edge","server":"edge.demo.test","server_port":8080}"""

    private fun parse(text: String, source: String? = null) =
        ProfileParser.parse(text, "p_import", "Import", "2026-12-26T00:00:00Z", source)

    private fun singBox(route: String, outbounds: String = outbound) =
        parse("""{"outbounds":[$outbounds],"route":$route}""", sub)

    private fun assertRouteError(result: ParseOutcome, where: String) {
        assertFalse(where, result.ok)
        assertNull(result.config)
        assertFalse(result.validFormatEmptyNodes)
        val diagnostic = result.errors.single()
        assertEquals(Codes.E_VALIDATE_004, diagnostic.code)
        assertEquals(Diagnostic.SEV_ERROR, diagnostic.severity)
        assertEquals(where, diagnostic.where)
        assertTrue(diagnostic.message.contains(where))
    }

    @Test
    fun unsupportedPredicatesNeverTurnIntoUnconditionalDomainOrIpRoutes() {
        for ((key, value) in listOf(
            "source_ip_cidr" to "\"10.0.0.0/8\"", "rule_set" to "\"private\"",
            "wifi_ssid" to "\"Home\"", "auth_user" to "\"alice\"",
            "process_path" to "\"/usr/bin/curl\"", "unknown_filter" to "{}",
        )) {
            val route = """{"rules":[
                {"domain":"allowed.test","outbound":"edge"},
                {"domain_suffix":"demo.test","ip_cidr":"10.0.0.0/8","$key":$value,"action":"reject"}
            ],"final":"edge"}"""
            assertRouteError(singBox(route), "route.rules[1].$key")
        }
    }

    @Test
    fun invalidActionsMatchersAndTargetsFailInsteadOfFallingThrough() {
        for ((rule, field) in listOf(
            """{"type":"logical","rules":[],"outbound":"edge"}""" to ".mode",
            """{"type":"logical","mode":"and","rules":[],"outbound":"edge"}""" to ".rules",
            """{"type":"logical","mode":"xor","rules":[{"domain":"a.test"}],"outbound":"edge"}""" to ".mode",
            """{"action":"route-options","domain":"a.test","outbound":"edge"}""" to ".action",
            """{"action":"reject","domain":"a.test","outbound":"edge"}""" to ".outbound",
            """{"domain":"a.test"}""" to ".outbound",
            """{"domain":"a.test","outbound":"missing"}""" to ".outbound",
            """{"domain":["a.test",null],"outbound":"edge"}""" to ".domain",
            """{"domain_suffix":".demo.test","outbound":"edge"}""" to ".domain_suffix",
            """{"ip_cidr":["10.0.0.0/8","bad"],"outbound":"edge"}""" to ".ip_cidr",
            """{"port":99999,"outbound":"edge"}""" to ".port",
            """{"network":"icmp","outbound":"edge"}""" to ".network",
            """{"protocol":"unknown_proto","outbound":"edge"}""" to ".protocol",
            """{"outbound":"edge"}""" to "",
            "null" to "",
        )) {
            assertRouteError(singBox("""{"rules":[$rule],"final":"edge"}"""), "route.rules[0]$field")
        }
        assertRouteError(singBox("[]"), "route")
        assertRouteError(singBox("""{"rules":{}}"""), "route.rules")
        assertRouteError(singBox("""{"final":"missing"}"""), "route.final")
        assertRouteError(singBox("""{"final":null}"""), "route.final")
        assertRouteError(singBox("""{"final":"edge"}""", "$outbound,$outbound"), "route.final")
    }

    @Test
    fun filteredTargetCannotBeReplacedWithAnAutomaticDefault() {
        val outbounds = """$outbound,{"type":"http","tag":"gone","server":"127.0.0.1","server_port":8888}"""
        val rule = singBox("""{"rules":[{"domain":"a.test","outbound":"gone"}]}""", outbounds)
        assertRouteError(rule, "route.rules")
        assertEquals("gone", rule.notices.single().text)
        assertRouteError(singBox("""{"final":"gone"}""", outbounds), "route.final")
    }

    @Test
    fun supportedAlternativesAndAliasesKeepTheirOriginalTargets() {
        val alias = outbound.replace("\"edge\"", "\"direct\"")
        val result = singBox(
            """{"rules":[
                {"type":"default","invert":false,"domain":["A.TEST","b.test"],"domain_suffix":"demo.test",
                 "domain_keyword":"stock","ip_cidr":["10.0.0.0/8","2001:db8::1"],"action":"route","outbound":"direct"},
                {"domain":"ads.test","action":"reject"}
            ],"final":"local"}""",
            """$outbound,$alias,{"type":"direct","tag":"local"}""",
        )
        assertTrue(result.errors.toString(), result.ok)
        assertTrue(result.explicitMatch)
        val config = requireNotNull(result.config)
        val rules = config.rules
        assertEquals(listOf(
            RuleTypes.DOMAIN, RuleTypes.DOMAIN, RuleTypes.DOMAIN_SUFFIX, RuleTypes.DOMAIN_KEYWORD,
            RuleTypes.IP_CIDR, RuleTypes.IP_CIDR6, RuleTypes.DOMAIN, RuleTypes.MATCH,
        ), rules.map { it.type })
        assertEquals("a.test", rules.first().value)
        assertEquals("2001:db8::1/128", rules[5].value)
        assertTrue(rules.take(6).all { it.target == config.nodes.single().id })
        assertEquals(Targets.REJECT, rules[6].target)
        assertEquals(Targets.DIRECT, rules.last().target)
    }

    @Test
    fun httpAndHttpsRoundTripAnonymousAndEscapedCredentialsAndTls() {
        val plain = Node(name = "本地 #1", type = NodeTypes.HTTP, server = "proxy", port = 8080)
        val tls = TlsConfig(true, "peer.demo.test", true, listOf("h2", "http/1.1"), "chrome")
        for (node in listOf(
            plain,
            plain.copy(server = "2001:db8::a", tls = tls),
            plain.copy(params = NodeParams(username = "a:b @+", password = "p:@?#% /+ "), tls = tls.copy(insecure = false)),
            plain.copy(params = NodeParams(username = "dTpw")),
            plain.copy(params = NodeParams(password = "only:pass")),
        )) {
            val encoded = requireNotNull(ShareLinkEncoder.encode(node))
            assertTrue(encoded.startsWith(if (node.tls == null) "http://" else "https://"))
            val result = parse(encoded)
            assertTrue(result.errors.toString(), result.ok)
            assertEquals(node, requireNotNull(result.config).nodes.single().copy(id = ""))
        }
    }

    @Test
    fun subscriptionsAreNotProxyNodesEvenInMixedOrBase64Content() {
        val subscriptions = listOf(
            "https://sub.demo.test:443", "http://sub.demo.test:8080/#name", "https://sub.demo.test:8443?token=abc",
            "https://u:p@sub.demo.test:8443/api", "https://u:p@sub.demo.test:8443/?sni=test&token=abc",
        ).joinToString("\n")
        assertFalse(parse(subscriptions).ok)
        val links = "$subscriptions\nhttp://dTpw@proxy:3128#A\nhttps://u:p@edge.demo.test:8443?sni=s.demo.test#B"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(links.toByteArray()).chunked(30).joinToString("\n")
        for (input in listOf(links, encoded)) {
            val result = parse(input, sub)
            val nodes = requireNotNull(result.config).nodes
            assertEquals(listOf("A", "B"), nodes.map { it.name })
            assertEquals(NodeParams(username = "u", password = "p"), nodes.first().params)
            assertEquals("s.demo.test", nodes.last().tls?.sni)
            assertEquals(5, result.warnings.count { it.code == Codes.W_IMPORT_UNKNOWN_LINK })
        }
    }

    @Test
    fun onlyLiteralAddressesMatchReservedNetworksOrQualifyForTheLoopbackException() {
        fun placeholder(host: String, source: String? = sub) = SubscriptionIntelligence.isStructuralPlaceholderNode(
            Node(name = "P", type = NodeTypes.HTTP, server = host, port = 3128), source,
        )
        for (host in listOf(
            "proxy", "127.gw.demo.test", "127.0.0.1.demo.test", "0.proxy.test", "169.254.host.test",
            "192.0.2.demo", "198.51.100.demo", "203.0.113.demo", "127.0.0.999", "192.168.1.10", "2001:db9::1",
        )) assertFalse(host, placeholder(host))
        for (host in listOf(
            "127.2.3.4", "0.1.2.3", "169.254.0.8", "192.0.2.1", "198.51.100.1", "203.0.113.1",
            "255.255.255.255", "[::]", "0:0:0:0:0:0:0:1", "2001:0DB8:0:0::9", "localhost", "x.invalid",
        )) assertTrue(host, placeholder(host))
        assertTrue(placeholder("127.0.0.1", "https://127.gw.demo.test/feed"))
        assertFalse(placeholder("127.0.0.1", "http://127.0.0.2:8000/feed"))
        assertFalse(placeholder("::1", "http://[0:0:0:0:0:0:0:1]/feed"))
        assertFalse(placeholder("192.0.2.1", null))
    }
}
