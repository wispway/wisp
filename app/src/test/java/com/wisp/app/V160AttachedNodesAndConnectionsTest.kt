package com.wisp.app

import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.data.AppUpdateLogic
import com.wisp.app.data.CompiledRuntime
import com.wisp.app.data.GitHubAsset
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeHttpResponse
import com.wisp.app.data.ProbeOutcome
import com.wisp.app.data.ProxyRemoteDns
import com.wisp.app.data.RuntimeSlot
import com.wisp.app.data.SiteDiagnosisContext
import com.wisp.app.data.SiteDiagnostics
import com.wisp.app.data.SiteStepStatus
import com.wisp.app.data.Socks5TunnelSocketFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import com.wisp.app.feature.connections.ConnectionFilterState
import com.wisp.app.feature.connections.filterConnections
import com.wisp.app.feature.proxy.policyTargetOptions
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.RunState
import com.wisp.app.service.withAppliedRuntime
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.AttachedNodeRef
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.sameRoutesAs
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyEngine
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.Scheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class V160AttachedNodesAndConnectionsTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun ssNode(id: String, name: String, server: String, port: Int = 443) = Node(
        id = id,
        name = name,
        type = NodeTypes.SHADOWSOCKS,
        server = server,
        port = port,
        params = NodeParams(method = "aes-256-gcm", password = "pw-$server"),
    )

    @Test
    fun appUpdater_selectsMatchingAbiAcrossArm64Armv7AndX8664() {
        val assets = listOf(
            GitHubAsset("Wisp-v1.6.0-arm64-v8a.apk", "https://example.com/arm64.apk", 39_000_000),
            GitHubAsset("Wisp-v1.6.0-armeabi-v7a.apk", "https://example.com/armv7.apk", 36_000_000),
            GitHubAsset("Wisp-v1.6.0-x86_64.apk", "https://example.com/x86_64.apk", 41_000_000),
            GitHubAsset("Wisp-v1.6.0-debug.apk", "https://example.com/debug.apk", 42_000_000),
        )
        assertEquals(
            "Wisp-v1.6.0-arm64-v8a.apk",
            AppUpdateLogic.selectApkForAbis(assets, listOf("arm64-v8a", "armeabi-v7a"))?.name,
        )
        assertEquals(
            "Wisp-v1.6.0-armeabi-v7a.apk",
            AppUpdateLogic.selectApkForAbis(assets, listOf("armeabi-v7a", "armeabi"))?.name,
        )
        assertEquals(
            "Wisp-v1.6.0-x86_64.apk",
            AppUpdateLogic.selectApkForAbis(assets, listOf("x86_64", "x86"))?.name,
        )
    }

    @Test
    fun appUpdater_formatDisplayNotesStripsMarkdownAndChecksumSections() {
        val raw = """
            ## Wisp v1.6.1

            ### 优化
            - **紧凑更新弹窗**：重构发现新版本提示为居中卡片，精简排版并自动过滤技术字段。
            - **多架构匹配**：修复部分 `armeabi-v7a` 设备识别问题。

            ### 安装包与校验（Android 8.0+）
            - `Wisp-1.6.1-arm64-v8a.apk`：`52d724d868c761296dd2e2770bd24b9f844c92221eb9df955974c06bf759386d`
            正式签名证书指纹：`3ceafd53380c7be917ad60bf959a01367d500dfdd3ef7f4dae65b5f9a88c65e6`
        """.trimIndent()
        val items = AppUpdateLogic.formatDisplayNotes(raw)
        assertEquals(
            listOf(
                "紧凑更新弹窗：重构发现新版本提示为居中卡片，精简排版并自动过滤技术字段",
                "多架构匹配：修复部分 armeabi-v7a 设备识别问题",
            ),
            items,
        )
    }

    @Test
    fun socks5TunnelSocketFactory_authenticatesAndSendsRemoteDomainToProxy() {
        val capturedAuth = AtomicReference<Pair<String, String>>()
        val capturedTarget = AtomicReference<Pair<String, Int>>()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            server.use { ss ->
                ss.accept().use { sock ->
                    val input = sock.getInputStream()
                    val out = sock.getOutputStream()
                    fun readExact(n: Int): ByteArray {
                        val b = ByteArray(n)
                        var off = 0
                        while (off < n) {
                            val r = input.read(b, off, n - off)
                            if (r < 0) throw IllegalStateException("EOF")
                            off += r
                        }
                        return b
                    }
                    // Greeting: VER=5, NMETHODS=1, METHOD=2 (user/pass)
                    val g = readExact(3)
                    assertEquals(5, g[0].toInt() and 0xFF)
                    assertEquals(2, g[2].toInt() and 0xFF)
                    out.write(byteArrayOf(5, 2))
                    out.flush()

                    // RFC 1929 auth
                    val v = readExact(1)[0].toInt() and 0xFF
                    assertEquals(1, v)
                    val ulen = readExact(1)[0].toInt() and 0xFF
                    val user = String(readExact(ulen), Charsets.UTF_8)
                    val plen = readExact(1)[0].toInt() and 0xFF
                    val pass = String(readExact(plen), Charsets.UTF_8)
                    capturedAuth.set(user to pass)
                    out.write(byteArrayOf(1, 0))
                    out.flush()

                    // CONNECT request with ATYP=3 (remote domain — no local DNS!)
                    val h = readExact(4)
                    assertEquals(5, h[0].toInt() and 0xFF)
                    assertEquals(1, h[1].toInt() and 0xFF)
                    assertEquals(3, h[3].toInt() and 0xFF)
                    val dlen = readExact(1)[0].toInt() and 0xFF
                    val host = String(readExact(dlen), Charsets.UTF_8)
                    val pb = readExact(2)
                    val port = ((pb[0].toInt() and 0xFF) shl 8) or (pb[1].toInt() and 0xFF)
                    capturedTarget.set(host to port)
                    out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
                    out.flush()

                    // Drain HTTP request headers and reply 200 OK
                    val reqBuf = StringBuilder()
                    while (!reqBuf.endsWith("\r\n\r\n")) {
                        val ch = input.read()
                        if (ch < 0) break
                        reqBuf.append(ch.toChar())
                    }
                    val body = "{\"tag_name\":\"v1.6.1\"}"
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    out.write(resp.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
        worker.start()

        val endpoint = ProbeEndpoint(server.localPort, "wisp-probe", "secret-161")
        val client = OkHttpClient.Builder()
            .socketFactory(Socks5TunnelSocketFactory(endpoint))
            .dns(ProxyRemoteDns)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            // Unresolvable TLD proves OS DNS is bypassed and hostname is forwarded remotely over SOCKS5!
            val req = Request.Builder().url("http://nonexistent-github.invalid/releases/latest").build()
            client.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("{\"tag_name\":\"v1.6.1\"}", resp.body?.string())
            }
            worker.join(3_000)
            assertEquals("wisp-probe" to "secret-161", capturedAuth.get())
            assertEquals("nonexistent-github.invalid" to 80, capturedTarget.get())
        } finally {
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun siteDiagnostics_probesAttachedNodeStrictlyThroughKernelOutbound() = runBlocking {
        val host = WispConfig(
            id = "p_main",
            name = "主力订阅",
            nodes = listOf(ssNode("n1", "香港 01", "hk1.example.com")),
            groups = listOf(Group("g_main", "默认代理", GroupType.SELECT, listOf("n1"))),
            defaultProxy = "g_main",
        )
        val solo = WispConfig(
            id = "p_solo",
            name = "家宽自建",
            nodes = listOf(ssNode("n_us", "美国独享", "us-home.example.com")),
            groups = listOf(Group("g_main", "默认代理", GroupType.SELECT, listOf("n_us"))),
            defaultProxy = "g_main",
        )
        val ref = AttachedNodeRef(
            id = "ref_us",
            sourceProfileId = "p_solo",
            sourceNodeId = "n_us",
            paramHash = AttachedNodeResolver.nodeParamHash(solo.nodes.single()),
            cachedNodeName = "美国独享",
            cachedSourceName = "家宽自建",
        )
        val attached = AttachedNodeResolver.resolve(host.id, listOf(ref), mapOf("p_solo" to solo))
        val policy = ProfilePolicy(
            personalRules = listOf(
                PersonalRule("r_claude", RuleTypes.DOMAIN_SUFFIX, "claude.ai", ref.policyTarget, enabled = true),
            ),
            attachedNodes = listOf(ref),
        )
        val ctx = SiteDiagnosisContext(
            profileId = host.id,
            config = host,
            liveSession = true,
            contextLabel = "当前连接",
            mode = ProxyMode.RULE,
            scheme = Scheme.SMART,
            policy = policy,
            globalPolicy = ProfilePolicy(),
            adSettings = AdSettings(),
            customRuleSets = emptyList(),
            temporaryRules = emptyList(),
            sceneAppOverrides = emptyMap(),
            sceneName = null,
            effectiveSettings = EffectiveSettings(),
            appliedPolicy = null,
            selections = mapOf("g_main" to "n1"),
            kernelGroups = listOf(CoreGroup("g_main", "selector", true, "n1", true, emptyList())),
            attachedNodes = attached,
        )

        var directCalled = false
        var probedNodeId: String? = null
        val report = SiteDiagnostics.diagnose(
            rawHost = "claude.ai",
            ctx = ctx,
            directProbe = { _, _ -> directCalled = true; ProbeOutcome.Failed("must not call direct") },
            proxyProbe = { nodeId, _, _ ->
                probedNodeId = nodeId
                ProbeOutcome.Ok(ProbeHttpResponse(200, emptyMap(), "", 138))
            },
        )!!

        assertFalse(directCalled)
        assertEquals("ext:ref_us", probedNodeId)
        assertEquals("ext:ref_us", report.resolvedNodeId)
        assertEquals("美国独享 · 家宽自建", report.resolvedNodeName)
        assertEquals(SiteStepStatus.OK, report.overallStatus)
        assertTrue(report.headline.contains("美国独享 · 家宽自建"))
    }

    @Test
    fun connectionFilter_onlyAfterEditIsolatesPostEditConnectionsForVerification() {
        val oldConn = ConnectionUi(
            id = "c1", destination = "example.com:443", network = "tcp", protocol = "tls",
            rule = "final", outbound = "n1", chain = listOf("g_main", "n1"),
            upload = 100, download = 200, createdAtMs = 1_000L,
            packageNames = listOf("com.example.app"), sessionGeneration = 1,
        )
        val newConn = oldConn.copy(
            id = "c2", outbound = "direct", chain = listOf("direct"),
            createdAtMs = 2_000L, sessionGeneration = 2,
        )

        val filtered = filterConnections(
            list = listOf(oldConn, newConn),
            state = ConnectionFilterState(onlyAfterEdit = true),
            labels = mapOf("com.example.app" to "示例应用"),
            kindOf = { if (it.outbound == "direct") 2 else 1 },
            exitLabel = { if (it.outbound == "direct") "直连" else "香港 01" },
            editGenerationFor = { 2 },
        )
        assertEquals(listOf("c2"), filtered.map { it.id })
    }

    @Test
    fun policyStore_persistsSyncsAndClearsAttachedNodeRefs() = runBlocking {
        val dir = tempDir.newFolder("policy-attached")
        val store = PolicyStore(dir)
        store.initialize()

        val ref = AttachedNodeRef("ref1", "p_solo", "n1", "hash123", "美国独享", "自建")
        assertTrue(store.setAttachedNodes("p_main", listOf(ref)))

        val updated = ref.copy(sourceNodeId = "n2", cachedNodeName = "美国新名")
        assertTrue(store.syncUpdatedAttachedRefs("p_main", mapOf("ref1" to updated)))

        val reloaded = PolicyStore(dir)
        reloaded.initialize()
        val persisted = reloaded.attachedNodesFor("p_main")
        assertEquals(1, persisted.size)
        assertEquals("n2", persisted.single().sourceNodeId)
        assertEquals("美国新名", persisted.single().cachedNodeName)

        assertTrue(reloaded.clearProfile("p_main"))
        assertTrue(reloaded.attachedNodesFor("p_main").isEmpty())
    }

    @Test
    fun updaterDoesNotMistake64BitIntelOrV7ForOlderAbis() {
        fun asset(tag: String) = GitHubAsset("Wisp-$tag.apk", "https://example.org/$tag.apk", 30000000)
        val apk = asset("x86-64")
        assertEquals(null, AppUpdateLogic.selectApkForAbis(listOf(apk), listOf("x86")))
        assertEquals(apk, AppUpdateLogic.selectApkForAbis(listOf(apk), listOf("x86_64")))
        assertEquals(null, AppUpdateLogic.selectApkForAbis(listOf(asset("armeabi-v7a")), listOf("armeabi")))
        assertEquals(null, AppUpdateLogic.selectApkForAbis(listOf(asset("x86_64")), listOf("")))
        assertEquals(null, AppUpdateLogic.selectApkForAbis(listOf(asset("arm64-v8a")), emptyList()))
    }

    @Test
    fun acknowledgedWarningStaysDismissedOnlyForTheSameMissingNodesAndProfile() {
        val host = WispConfig(id = "host")
        val ref = AttachedNodeRef("local", "source", "n", cachedNodeName = "独享")
        val missing = AttachedNodeResolver.resolve(host.id, listOf(ref), emptyMap())
        val runtime = CompiledRuntime(host, RuntimeSlot.FIRST, "{}", emptyMap(), emptyList(),
            PolicyEngine.build(host, Scheme.SMART), missing)
        val state = RunState(activeMode = ProxyMode.RULE, runningProfileId = host.id).withAppliedRuntime(runtime)
        assertTrue(state.missingAttachedNotice != null)
        val dismissed = state.copy(missingAttachedNotice = null)
        assertEquals(null, dismissed.withAppliedRuntime(runtime).missingAttachedNotice)
        val other = runtime.copy(appliedConfig = host.copy(id = "other"))
        assertTrue(dismissed.withAppliedRuntime(other).missingAttachedNotice != null)
        val changed = AttachedNodeResolver.resolve(host.id, listOf(ref.copy(id = "new")), emptyMap())
        assertTrue(dismissed.withAppliedRuntime(runtime.copy(attachedNodes = changed)).missingAttachedNotice != null)
    }

    @Test
    fun successfulSwapsReplaceAttachedLabelsAndClearOldWarnings() {
        val host = WispConfig(id = "host")
        val ref = AttachedNodeRef("local", "source", "n", cachedNodeName = "独享")
        val missing = AttachedNodeResolver.resolve(host.id, listOf(ref), emptyMap())
        val runtime = CompiledRuntime(host, RuntimeSlot.FIRST, "{}", emptyMap(), emptyList(), null, missing)
        val state = RunState(activeMode = ProxyMode.RULE).withAppliedRuntime(runtime)
        assertTrue(state.missingAttachedNotice.orEmpty().contains("独享"))
        assertEquals(null, state.copy(activeMode = ProxyMode.GLOBAL).withAppliedRuntime(runtime).missingAttachedNotice)
        val node = ssNode("n", "独享", "gateway.example.org")
        fun resolve(n: Node) = AttachedNodeResolver.resolve(host.id, listOf(ref),
            mapOf("source" to WispConfig(id = "source", name = "家宽", nodes = listOf(n))))
        val found = resolve(node)
        assertFalse(missing.sameRoutesAs(found))
        assertTrue(found.sameRoutesAs(resolve(node.copy(name = "新名称"))))
        assertFalse(found.sameRoutesAs(resolve(node.copy(port = 8443))))
        val restored = state.withAppliedRuntime(runtime.copy(attachedNodes = found))
        assertEquals(null, restored.missingAttachedNotice)
        assertEquals("独享 · 家宽", restored.activeAttachedNodes.labelForOutboundTag(ref.outboundTag))
        val switched = restored.withAppliedRuntime(runtime.copy(appliedConfig = WispConfig(id = "other"),
            attachedNodes = AttachedNodeResolution()))
        assertTrue(switched.activeAttachedNodes.isEmpty)
        val displayView = AttachedNodeResolver.injectOutbounds(host, found)
        val options = policyTargetOptions(displayView, false, true, found)
        assertEquals(1, options.count { it.raw == ref.policyTarget })
    }
}
