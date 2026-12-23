package com.wisp.core.compile

import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.ProfileSource
import com.wisp.core.model.Rule
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.validate.Validator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CompilerSmokeTest {
    private fun demoConfig() = WispConfig(
        id = "p_demo", name = "单节点", updatedAt = "2026-12-23T00:00:00Z",
        source = ProfileSource("share_links"),
        nodes = listOf(
            Node(
                id = "n_demo", name = "示例", type = NodeTypes.SHADOWSOCKS,
                server = "node.example.com", port = 8388,
                params = NodeParams(method = "aes-256-gcm", password = "example-only"),
            ),
        ),
        groups = listOf(Group(id = "g_default", name = "节点选择", type = GroupType.SELECT, members = listOf("n_demo"))),
        defaultProxy = "g_default",
        rules = listOf(Rule(id = "r_001", type = RuleTypes.MATCH, target = "g_default")),
        dns = DnsConfig(),
    )

    @Test
    fun minimalConfigCompilesAndValidates() {
        val config = demoConfig()
        assertEquals(emptyList<String>(), Validator.validate(config).map { it.message })
        val result = Compiler.compile(config, ProxyMode.RULE, EffectiveSettings())
        assertTrue(result.configJson.contains("\"type\": \"tun\""))
        assertTrue(result.configJson.contains("\"tag\": \"n_demo\""))
        val out = File("build/compile-out")
        out.mkdirs()
        File(out, "minimal.json").writeText(result.configJson)
    }

    @Test
    fun matchRejectIsLastRejectActionNotFinal() {
        val config = demoConfig().copy(
            rules = listOf(
                Rule(id = "r_001", type = RuleTypes.DOMAIN_SUFFIX, value = "blocked.example", target = Targets.REJECT),
                Rule(id = "r_002", type = RuleTypes.MATCH, target = Targets.REJECT),
            ),
        )
        assertEquals(emptyList<String>(), Validator.validate(config).map { it.message })
        val result = Compiler.compile(config, ProxyMode.RULE, EffectiveSettings())
        assertTrue(result.configJson.contains("\"action\": \"reject\""))
        assertTrue(result.configJson.contains("\"final\": \"g_default\""))
    }
}
