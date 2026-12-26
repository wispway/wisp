package com.wisp.app

import com.wisp.app.data.AppSettings
import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProfileStore
import com.wisp.app.data.ResourceService
import com.wisp.app.data.SettingsResolver
import com.wisp.app.data.WispAccountStore
import com.wisp.app.feature.connections.ConnectionFilterState
import com.wisp.app.feature.connections.filterConnections
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.cloud.CloudResult
import com.wisp.app.service.cloud.WispCloudConfig
import com.wisp.app.service.cloud.WispCloudService
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.RouteNavigator
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.model.DnsConfig
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.ResourceKind
import com.wisp.core.model.ResourceNeed
import com.wisp.core.model.RuleSet
import com.wisp.core.model.Targets
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import com.wisp.core.policy.ChainHop
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.CustomNodeFilter
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.sync.EncryptedVaultBlob
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class V200RefactorAndEngineAppTest {

    @Test
    fun settingsResolver_forwardsTunStackMtuAndIpv6Controls() {
        val cfg = WispConfig(
            id = "p1",
            name = "Test",
            dns = DnsConfig(fakeIp = true, directDns = "223.5.5.5", remoteDoh = "https://1.1.1.1/dns-query"),
            nodes = listOf(Node("n1", "HK", NodeTypes.ANYTLS, "hk.example.com", 443, NodeParams(password = "secret"))),
            defaultProxy = "n1",
        )
        val settings = AppSettings(
            tunStack = EffectiveSettings.TUN_STACK_MIXED,
            tunMtu = 4064,
            ipv6Enabled = false,
            fakeIpV6 = true,
            dnsDirect = "https://223.5.5.5/dns-query",
        )
        val eff = SettingsResolver.effectiveSettings(cfg, settings)
        assertEquals(EffectiveSettings.TUN_STACK_MIXED, eff.tunStack)
        assertEquals(4064, eff.tunMtu)
        assertFalse(eff.ipv6Enabled)
        assertTrue(eff.fakeIpV6)
        assertEquals("https://223.5.5.5/dns-query", eff.directDns)
    }

    @Test
    fun resourceService_validatesSrsAndJsonRuleSets() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v200-res").toFile()
        try {
            val store = ProfileStore(dir)
            val svc = ResourceService(store) { url ->
                when {
                    url.endsWith("good.srs") -> ByteArray(20).also { b ->
                        b[0] = 'S'.code.toByte(); b[1] = 'R'.code.toByte(); b[2] = 'S'.code.toByte(); b[3] = 1
                    }
                    url.endsWith("good.json") -> """{"version":1,"rules":[{"domain_suffix":["openai.com"]}]}""".toByteArray()
                    url.endsWith("bad.json") -> """{"not_rules":true}""".toByteArray()
                    else -> null
                }
            }
            val needs = listOf(
                ResourceNeed(ResourceKind.RULE_SET, "rs_srs", "https://example.com/good.srs", format = RuleSet.FORMAT_SRS, ruleSetId = "rs_srs"),
                ResourceNeed(ResourceKind.RULE_SET, "rs_json", "https://example.com/good.json", format = RuleSet.FORMAT_JSON, ruleSetId = "rs_json"),
                ResourceNeed(ResourceKind.RULE_SET, "rs_bad", "https://example.com/bad.json", format = RuleSet.FORMAT_JSON, ruleSetId = "rs_bad"),
            )
            val resolved = svc.resolve(needs, emptyList())
            assertEquals(setOf("rs_srs", "rs_json"), resolved.entries.map { it.key }.toSet())
            assertEquals(1, resolved.warnings.size)
            assertTrue(resolved.warnings.single().where.contains("rs_bad"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun connectionFilter_filtersByPolicyGroupOrChainTag() {
        val c1 = ConnectionUi(
            id = "1",
            destination = "api.openai.com:443",
            network = "tcp",
            protocol = "tls",
            rule = "domain_suffix",
            outbound = "n1",
            chain = listOf("cg_ai", "n1"),
            upload = 100L,
            download = 200L,
            createdAtMs = 1L,
        )
        val c2 = ConnectionUi(
            id = "2",
            destination = "github.com:443",
            network = "tcp",
            protocol = "tls",
            rule = "domain_suffix",
            outbound = "pc_us",
            chain = listOf("pc_us", "n2"),
            upload = 100L,
            download = 200L,
            createdAtMs = 2L,
        )
        val c3 = ConnectionUi(
            id = "3",
            destination = "baidu.com:443",
            network = "tcp",
            protocol = "tls",
            rule = "domain_suffix",
            outbound = Targets.DIRECT,
            chain = listOf(Targets.DIRECT),
            upload = 100L,
            download = 200L,
            createdAtMs = 3L,
        )
        val all = listOf(c1, c2, c3)
        val byGroup = filterConnections(
            all,
            ConnectionFilterState(policyTag = "cg_ai"),
            emptyMap(),
            kindOf = { if (it.outbound == Targets.DIRECT) 2 else 1 },
            exitLabel = { it.outbound },
        )
        assertEquals(listOf("1"), byGroup.map { it.id })

        val byChain = filterConnections(
            all,
            ConnectionFilterState(policyTag = "pc_us"),
            emptyMap(),
            kindOf = { if (it.outbound == Targets.DIRECT) 2 else 1 },
            exitLabel = { it.outbound },
        )
        assertEquals(listOf("2"), byChain.map { it.id })
    }

    @Test
    fun routeNavigator_deduplicatesPushesAndManagesBackStack() {
        val nav = RouteNavigator()
        assertFalse(nav.isInSubRoute)
        assertNull(nav.current)

        nav.push(AppRoute.Settings)
        nav.push(AppRoute.Settings) // deduplicated by routeKey
        assertEquals(1, nav.backStack.size)
        assertTrue(nav.isInSubRoute)

        nav.push(AppRoute.CustomGroupEditor("cg_1"))
        assertEquals(2, nav.backStack.size)
        assertEquals(AppRoute.CustomGroupEditor("cg_1"), nav.current)

        assertTrue(nav.pop())
        assertEquals(AppRoute.Settings, nav.current)

        nav.push(AppRoute.SiteDiagnosis("p1", "example.com"))
        nav.popToRoot()
        assertFalse(nav.isInSubRoute)
        assertFalse(nav.pop())
    }

    @Serializable
    private data class EnvelopeV2(
        val payload: SyncPayload = SyncPayload(),
        val vault: EncryptedVaultBlob? = null,
    )

    @Test
    fun cloudService_schemaV2SyncsCustomGroupsServicesAndProxyChains() = runBlocking {
        val dir = Files.createTempDirectory("wisp-v200-sync").toFile()
        val remoteGroup = CustomGroupDef(
            id = "cg_remote_hk",
            name = "香港优选",
            strategy = CustomGroupStrategy.SMART,
            filter = CustomNodeFilter(regions = listOf("香港")),
        )
        val remoteService = ServicePolicy(
            serviceId = "chatgpt",
            target = PolicyTargets.group("cg_remote_hk"),
            pinnedOnHome = true,
        )
        val remoteChain = ProxyChainDef(
            id = "pc_remote_us",
            name = "港转美",
            front = ChainHop(kind = ChainHopKind.CUSTOM_GROUP, groupId = "cg_remote_hk", cachedLabel = "香港优选"),
            exit = ChainHop(kind = ChainHopKind.CUSTOM_GROUP, groupId = "cg_remote_hk", cachedLabel = "香港优选"),
        )
        val remotePayload = SyncPayload(
            schemaVersion = SyncPayload.SCHEMA_VERSION,
            revision = 7L,
            updatedAtMs = 4_000L,
            customGroups = listOf(SyncRecord(remoteGroup.id, 4_000L, "mac-pro", false, remoteGroup)),
            servicePolicies = listOf(SyncRecord(remoteService.serviceId, 4_000L, "mac-pro", false, remoteService)),
            proxyChains = listOf(SyncRecord(remoteChain.id, 4_000L, "mac-pro", false, remoteChain)),
        )
        val pushedBodies = CopyOnWriteArrayList<String>()

        val server = LoopbackServer { method, path, body ->
            when {
                method == "POST" && path == "/v1/auth/login" -> 200 to """
                    {
                      "accountId": "acc-200",
                      "username": "v2user",
                      "token": "tok-200",
                      "createdAtMs": 1000,
                      "devices": []
                    }
                """.trimIndent()
                method == "GET" && path == "/v1/sync/state" ->
                    200 to WispJson.json.encodeToString(EnvelopeV2.serializer(), EnvelopeV2(payload = remotePayload))
                method == "PUT" && path == "/v1/sync/state" -> {
                    pushedBodies += body
                    200 to """{"revision": 8, "updatedAtMs": 5000}"""
                }
                else -> 404 to """{"message":"not found"}"""
            }
        }
        try {
            val acc = WispAccountStore(dir).apply { initialize() }
            val pol = PolicyStore(dir).apply { initialize() }
            val scn = NetworkSceneStore(dir).apply { initialize() }
            // Add one local service policy on device before syncing
            val localSvc = ServicePolicy(serviceId = "github", target = Targets.DIRECT)
            assertTrue(pol.replaceState(pol.current(), pol.current().copy(servicePolicies = mapOf("github" to localSvc))))

            val svc = WispCloudService(acc, pol, scn, WispCloudConfig(officialBaseUrl = server.baseUrl))
            assertTrue(svc.login("v2user", "password123") is CloudResult.Success)

            val syncRes = svc.syncNow()
            assertTrue(syncRes is CloudResult.Success)

            val merged = pol.current()
            assertEquals(listOf("cg_remote_hk"), merged.customGroups.map { it.id })
            assertEquals(PolicyTargets.group("cg_remote_hk"), merged.servicePolicies["chatgpt"]?.target)
            assertTrue(merged.servicePolicies["chatgpt"]?.pinnedOnHome == true)
            assertEquals(Targets.DIRECT, merged.servicePolicies["github"]?.target)
            assertEquals(listOf("pc_remote_us"), merged.proxyChains.map { it.id })

            // Verify pushed payload is schema v2 and carries both remote and local records
            assertEquals(1, pushedBodies.size)
            val pushed = WispJson.json.decodeFromString(EnvelopeV2.serializer(), pushedBodies.single()).payload
            assertEquals(SyncPayload.SCHEMA_VERSION, pushed.schemaVersion)
            assertTrue(pushed.customGroups.any { it.id == "cg_remote_hk" && !it.deleted })
            assertTrue(pushed.servicePolicies.any { it.id == "chatgpt" && !it.deleted })
            assertTrue(pushed.servicePolicies.any { it.id == "github" && !it.deleted })
            assertTrue(pushed.proxyChains.any { it.id == "pc_remote_us" && !it.deleted })
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    private class LoopbackServer(
        private val handler: (method: String, path: String, body: String) -> Pair<Int, String>,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        private val worker = thread(isDaemon = true, name = "v200-sync-server") {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    continue
                }
                client.use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val reqLine = readLine(input) ?: return@use
                    val parts = reqLine.split(' ')
                    if (parts.size < 2) return@use
                    val method = parts[0]
                    val path = parts[1]
                    var contentLen = 0
                    while (true) {
                        val line = readLine(input) ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0 && line.substring(0, idx).trim().equals("content-length", ignoreCase = true)) {
                            contentLen = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                        }
                    }
                    val bodyBytes = if (contentLen > 0) ByteArray(contentLen).also { buf ->
                        var read = 0
                        while (read < contentLen) {
                            val n = input.read(buf, read, contentLen - read)
                            if (n <= 0) break
                            read += n
                        }
                    } else ByteArray(0)
                    val (code, respBody) = handler(method, path, bodyBytes.toString(Charsets.UTF_8))
                    val out = s.getOutputStream()
                    val payloadBytes = respBody.toByteArray(Charsets.UTF_8)
                    val respHeader = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${payloadBytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(respHeader.toByteArray(Charsets.US_ASCII))
                    out.write(payloadBytes)
                    out.flush()
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            runCatching { worker.join(500) }
        }
    }
}
