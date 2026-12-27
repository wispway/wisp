package com.wisp.core

import com.wisp.core.model.RuleSet
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V200ImportRegressionTest {
    private fun parse(text: String) = ProfileParser.parse(text, "p_v200", "v200", "2026-12-26T00:00:00Z")

    @Test
    fun subscriptionLimitCountsUtf8BytesBeforeParsing() {
        val text = "节".repeat(ProfileParser.MAX_INPUT_BYTES / 3 + 1)
        assertEquals(com.wisp.core.model.Codes.E_SUB_003, parse(text).errors.single().code)
    }

    @Test
    fun delimiterInCredentialsCannotCollapseTwoNodes() {
        val one = "socks5://a%7Cb:c@relay.example.com:1080"
        val two = "socks5://a:b%7Cc@relay.example.com:1080"
        val nodes = parse("$one\n$two").config!!.nodes
        assertEquals(2, nodes.map { it.id }.distinct().size)
        assertEquals(nodes.map { it.id }, parse("$two#x\n$one#y").config!!.nodes.map { it.id }.reversed())
    }

    @Test
    fun unchangedNodesKeepTheirV111Ids() {
        val old = parse("socks5://relay.example.com:1080#renamed").config!!.nodes.single()
        assertEquals("n_e472dc1308232a16", old.id)
    }

    @Test
    fun distinctDetoursAreNotMergedWithStandaloneExits() {
        val json = """{"outbounds":[
            {"tag":"relay","type":"socks","server":"relay.example.com","server_port":1080},
            {"tag":"solo","type":"socks","server":"exit.example.com","server_port":1080},
            {"tag":"via","type":"socks","server":"exit.example.com","server_port":1080,"detour":"relay"}
        ]}"""
        val yaml = """
            proxies:
              - {name: relay, type: socks5, server: relay.example.com, port: 1080}
              - {name: solo, type: socks5, server: exit.example.com, port: 1080}
              - {name: via, type: socks5, server: exit.example.com, port: 1080, dialer-proxy: relay}
        """.trimIndent()
        for (input in listOf(json, yaml)) {
            val nodes = parse(input).config!!.nodes.associateBy { it.name }
            assertEquals(3, nodes.size)
            assertEquals(nodes.getValue("relay").id, nodes.getValue("via").detour)
            assertNull(nodes.getValue("solo").detour)
            assertNull(ShareLinkEncoder.encode(nodes.getValue("via")))
        }
    }

    @Test
    fun rejectMissingAndCyclicDetoursIncludingGroupMembers() {
        for (target in listOf("missing", "exit", "front", "loop")) {
            val outcome = parse("""{"outbounds":[
                {"tag":"exit","type":"socks","server":"exit.example.com","server_port":1080,"detour":"$target"},
                {"tag":"loop","type":"socks","server":"relay.example.com","server_port":1080,"detour":"exit"},
                {"tag":"front","type":"selector","outbounds":["exit"]}
            ]}""")
            assertFalse(target, outcome.ok)
        }
    }

    @Test
    fun compositeRulesFetchOnlyReferencedRemoteSetsAndInferBinaryFromUrl() {
        val outcome = parse("""{
            "outbounds":[{"tag":"exit","type":"socks","server":"exit.example.com","server_port":1080}],
            "route":{"rule_set":[
                {"tag":"sites","type":"remote","url":"https://example.com/sites.srs?revision=2"},
                {"tag":"unused","type":"remote","url":"https://example.com/unused.json"}],
                "rules":[{"port":443,"rule_set":"sites","outbound":"exit"}]}
        }""")
        assertTrue("${outcome.errors}", outcome.ok)
        val rs = outcome.config!!.ruleSets.first()
        val needs = outcome.resourceNeeds.filter { it.ruleSetId != null }
        assertEquals(listOf(rs.id), needs.map { it.ruleSetId })
        assertEquals(RuleSet.FORMAT_SRS, needs.single().format)
    }

    @Test
    fun wireGuardKeysWithRawSlashesRoundTrip() {
        val key = "/".repeat(42) + "8="
        val node = parse("wg://$key@wg.example.com:2408?publickey=$key&address=10.0.0.2/32").config!!.nodes.single()
        assertEquals(key, node.params.privateKey)
        assertEquals(node, parse(ShareLinkEncoder.encode(node)!!).config!!.nodes.single())
    }

    @Test
    fun directDialerIsNotAMissingRelay() {
        val outcome = parse("proxies: [{name: local, type: socks5, server: relay.example.com, port: 1080, dialer-proxy: DIRECT}]")
        assertTrue("${outcome.errors}", outcome.ok)
        assertNull(outcome.config!!.nodes.single().detour)
    }
}
