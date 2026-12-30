package com.wisp.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Persistent WispConfig (IR v1). Field names follow docs/CONTRACT.md §1.
 */
@Serializable
data class WispConfig(
    @SerialName("ir_version") val irVersion: Int = 1,
    val id: String = "",
    val name: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    val source: ProfileSource = ProfileSource(),
    val nodes: List<Node> = emptyList(),
    val groups: List<Group> = emptyList(),
    @SerialName("default_proxy") val defaultProxy: String = "",
    @SerialName("rule_sets") val ruleSets: List<RuleSet> = emptyList(),
    val rules: List<Rule> = emptyList(),
    val dns: DnsConfig = DnsConfig(),
)

@Serializable
data class ProfileSource(
    val kind: String = "share_links",
    val url: String? = null,
)
object SourceKind {
    const val CLASH = "clash"
    const val SING_BOX = "sing_box"
    const val SHARE_LINKS = "share_links"
    const val WISP = "wisp"
    val ALL = setOf(CLASH, SING_BOX, SHARE_LINKS, WISP)
}

@Serializable
data class Node(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val server: String = "",
    val port: Int = 0,
    val params: NodeParams = NodeParams(),
    val tls: TlsConfig? = null,
    val transport: Transport? = null,
    /** Ephemeral sing-box outbound tag for chained proxy detour compilation (v1.11.0). */
    val detour: String? = null,
)

@Serializable
data class NodeParams(
    val method: String? = null,
    val username: String? = null,
    val password: String? = null,
    val uuid: String? = null,
    @SerialName("alter_id") val alterId: Int? = null,
    val security: String? = null,
    val flow: String? = null,
    val plugin: String? = null,
    @SerialName("plugin_opts") val pluginOpts: String? = null,
    val obfs: Obfs? = null,
    @SerialName("up_mbps") val upMbps: Int? = null,
    @SerialName("down_mbps") val downMbps: Int? = null,
    @SerialName("server_ports") val serverPorts: List<String>? = null,
    @SerialName("hop_interval") val hopInterval: String? = null,
    @SerialName("congestion_control") val congestionControl: String? = null,
    @SerialName("udp_relay_mode") val udpRelayMode: String? = null,
    // WireGuard parameters (v2.0.0)
    @SerialName("private_key") val privateKey: String? = null,
    @SerialName("peer_public_key") val peerPublicKey: String? = null,
    @SerialName("pre_shared_key") val preSharedKey: String? = null,
    @SerialName("local_address") val localAddress: List<String>? = null,
    val reserved: List<Int>? = null,
    val mtu: Int? = null,
    // AnyTLS parameters (v2.0.0)
    @SerialName("idle_session_check_interval") val idleSessionCheckInterval: String? = null,
    @SerialName("idle_session_timeout") val idleSessionTimeout: String? = null,
    @SerialName("min_idle_session") val minIdleSession: Int? = null,
)

@Serializable
data class Obfs(
    val type: String = "",
    val password: String = "",
)

@Serializable
data class TlsConfig(
    val enabled: Boolean = false,
    val sni: String? = null,
    val insecure: Boolean? = null,
    val alpn: List<String>? = null,
    val fingerprint: String? = null,
    val reality: Reality? = null,
)

@Serializable
data class Reality(
    @SerialName("public_key") val publicKey: String = "",
    @SerialName("short_id") val shortId: String? = null,
)

@Serializable
data class Transport(
    val type: String = "tcp",
    val path: String? = null,
    val host: String? = null,
    val headers: Map<String, String>? = null,
    @SerialName("service_name") val serviceName: String? = null,
)

@Serializable
data class Group(
    val id: String = "",
    val name: String = "",
    val type: String = "",
    val members: List<String> = emptyList(),
    val url: String? = null,
    @SerialName("interval_sec") val intervalSec: Int = 300,
    @SerialName("tolerance_ms") val toleranceMs: Int = 50,
)
object GroupType {
    const val SELECT = "select"
    const val URL_TEST = "url-test"
}
object Targets {
    const val DIRECT = "DIRECT"
    const val REJECT = "REJECT"
}

@Serializable
data class RuleSet(
    val id: String = "",
    val name: String = "",
    val behavior: String = "",
    val format: String = "",
    val url: String = "",
) {
    companion object {
        const val BEHAVIOR_DOMAIN = "domain"
        const val BEHAVIOR_IPCIDR = "ipcidr"
        const val BEHAVIOR_CLASSICAL = "classical"
        const val FORMAT_YAML = "yaml"
        const val FORMAT_TEXT = "text"
        const val FORMAT_SRS = "srs"
        const val FORMAT_JSON = "json"
    }
}

@Serializable
data class Rule(
    val id: String = "",
    val type: String = "",
    val value: String? = null,
    val target: String = "",
    @SerialName("no_resolve") val noResolve: Boolean? = null,
    val composite: com.wisp.core.policy.RuleConditionGroup? = null,
)

@Serializable
data class DnsConfig(
    @SerialName("fake_ip") val fakeIp: Boolean = true,
    @SerialName("direct_dns") val directDns: String = "223.5.5.5",
    @SerialName("remote_doh") val remoteDoh: String = "https://1.1.1.1/dns-query",
)

object RuleTypes {
    const val DOMAIN = "DOMAIN"
    const val DOMAIN_SUFFIX = "DOMAIN_SUFFIX"
    const val DOMAIN_KEYWORD = "DOMAIN_KEYWORD"
    const val IP_CIDR = "IP_CIDR"
    const val IP_CIDR6 = "IP_CIDR6"
    const val GEOIP = "GEOIP"
    const val GEOSITE = "GEOSITE"
    const val RULE_SET = "RULE_SET"
    const val PACKAGE_NAME = "PACKAGE_NAME"
    const val COMPOSITE = "COMPOSITE"
    const val MATCH = "MATCH"
    val ALL = setOf(
        DOMAIN, DOMAIN_SUFFIX, DOMAIN_KEYWORD, IP_CIDR, IP_CIDR6,
        GEOIP, GEOSITE, RULE_SET, COMPOSITE, MATCH,
    )
    val IP_TYPES = setOf(IP_CIDR, IP_CIDR6, GEOIP)
}

object NodeTypes {
    const val SHADOWSOCKS = "shadowsocks"
    const val VMESS = "vmess"
    const val VLESS = "vless"
    const val TROJAN = "trojan"
    const val HYSTERIA2 = "hysteria2"
    const val TUIC = "tuic"
    const val WIREGUARD = "wireguard"
    const val ANYTLS = "anytls"
    const val SOCKS = "socks"
    const val HTTP = "http"
    val ALL = setOf(SHADOWSOCKS, VMESS, VLESS, TROJAN, HYSTERIA2, TUIC, WIREGUARD, ANYTLS, SOCKS, HTTP)
}

/** Shadowsocks 2022 (SIP022) cipher metadata & PSK validation shared by importers and validator. */
object Shadowsocks2022 {
    val KEY_LENGTHS: Map<String, Int> = mapOf(
        "2022-blake3-aes-128-gcm" to 16,
        "2022-blake3-aes-256-gcm" to 32,
        "2022-blake3-chacha20-poly1305" to 32,
    )

    fun is2022Method(method: String?): Boolean = method?.trim()?.lowercase()?.startsWith("2022-") == true

    fun requiredKeyBytes(method: String?): Int? = KEY_LENGTHS[method?.trim()?.lowercase()]

    /**
     * Validates a single-user (`<base64>`) or multi-user EIH (`<base64>:<base64>...`) SS-2022 PSK.
     * Every colon-delimited segment must decode as standard Base64 to exact 16 or 32 bytes.
     */
    fun isValidPassword(method: String?, password: String?): Boolean {
        val expected = requiredKeyBytes(method) ?: return false
        // Validate the exact value sent to sing-box, not a trimmed copy. Check the
        // padded standard Base64 length before allocating a decode buffer.
        val encodedLength = (expected + 2) / 3 * 4
        return password != null && password.splitToSequence(':').all { segment ->
            segment.length == encodedLength && try {
                java.util.Base64.getDecoder().decode(segment).size == expected
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }
}

/** Reserved IDs for auto-generated groups. */
object Reserved {
    const val DEFAULT_GROUP = "g_default"
    const val AUTO_GROUP = "g_auto"
    const val DIRECT_OUTBOUND = "direct"
    val UTLS_FINGERPRINTS = setOf(
        "chrome_psk", "chrome_psk_shuffle", "chrome_padding_psk_shuffle",
        "chrome_pq", "chrome_pq_psk", "chrome", "firefox", "edge", "safari",
        "360", "qq", "ios", "android", "random", "randomized",
    )
}

object WispJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        prettyPrintIndent = "  "
    }
    val compact: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}
