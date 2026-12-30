package com.wisp.desktop.runtime

import com.wisp.core.compile.CompileResult
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.ProxyChainResolution
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.TemporaryException
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.writeTextAtomic
import com.wisp.desktop.ui.theme.DesktopFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal val DesktopPolicyState.needsRoutingSources: Boolean
    get() = customGroups.any { it.enabled } || proxyChains.any { it.enabled }

// The compiler, rule tester and diagnostics must resolve the same two-phase graph.
internal fun DesktopPolicyState.resolveRouting(
    profileId: String,
    config: WispConfig,
    extraSourceConfigs: Map<String, WispConfig>,
): Pair<CustomGroupResolution, ProxyChainResolution> {
    val sources = extraSourceConfigs + (profileId to config)
    val groups = CustomGroupResolver.resolve(profileId, config, customGroups, sources)
    val chains = ProxyChainResolver.resolve(profileId, config, proxyChains, groups, sources)
    return CustomGroupResolver.attachChains(groups, chains, config.defaultProxy) to chains
}

internal fun compileDesktopPreview(
    profileId: String,
    config: WispConfig,
    settings: DesktopSettings,
    policyState: DesktopPolicyState,
    selections: Map<String, String>,
    extraSourceConfigs: Map<String, WispConfig> = emptyMap(),
): CompileResult {
    val (customGroupsRes, chainsRes) = policyState.resolveRouting(profileId, config, extraSourceConfigs)
    val allowed = settings.processScope(PerAppMode.ALLOW)
    val effectivePerApp = if (settings.processProxyMode == PerAppMode.ALLOW && allowed.isEmpty()) PerAppMode.ALL else settings.processProxyMode
    val effectiveSettings = EffectiveSettings(
        fakeIp = settings.fakeIp && settings.tunEnabled,
        directDns = settings.directDns.ifBlank { "223.5.5.5" },
        remoteDoh = settings.remoteDoh.ifBlank { "https://1.1.1.1/dns-query" },
        dnsMappings = policyState.dnsMappings,
        probeUrl = settings.probeUrl,
        logLevel = settings.logLevel,
        sniffTimeoutMs = EffectiveSettings.normalizeSniffTimeoutMs(settings.sniffTimeoutMs),
        fakeIpInet4Range = EffectiveSettings.normalizeFakeIpRange(settings.fakeIpInet4Range),
        enableProbeSlots = false,
        enableSelectorCache = false,
        enableTun = settings.tunEnabled,
        enableMixedInbound = true,
        allowLan = settings.allowLan,
        mixedPort = settings.mixedPort,
        tunStack = EffectiveSettings.normalizeTunStack(settings.tunStack),
        tunMtu = settings.tunMtu,
        ipv6Enabled = settings.ipv6Enabled,
        perAppMode = effectivePerApp,
        allowPackages = allowed,
        disallowPackages = settings.processScope(PerAppMode.DISALLOW),
        useProcessNameForApps = true,
    )
    return Compiler.compile(
        config = config,
        mode = settings.mode,
        settings = effectiveSettings,
        selections = selections,
        adSettings = policyState.adSettings,
        scheme = Scheme.normalize(settings.routingScheme),
        globalPolicy = policyState.global,
        customRuleSets = policyState.customRuleSets,
        customGroups = customGroupsRes,
        servicePolicies = policyState.servicePolicies.values.toList(),
        proxyChains = chainsRes,
    )
}

// Use the same injected outbounds as Compiler.compile. The store may already point at
// a replacement profile while the old session is still returning connections.
internal fun sessionOutboundResolver(
    config: WispConfig,
    groups: CustomGroupResolution,
    chains: ProxyChainResolution,
): (String) -> String {
    val effective = ProxyChainResolver.injectOutbounds(CustomGroupResolver.injectOutbounds(config, groups), chains)
    val nodeNames = effective.nodes.associate { it.id to it.name }
    val groupNames = effective.groups.associate { it.id to it.name }
    return { tag -> DesktopFormat.resolveOutboundTag(tag, nodeNames, groupNames) }
}

data class RunningCoreSession(
    val process: Process?,
    val clashApiAddr: String,
    val clashApiSecret: String,
    val apiClient: ClashApiClient,
    val compileResult: CompileResult,
    val version: String,
    val mixedPort: Int,
    val managedByTunService: Boolean = false,
    internal val serviceStopped: AtomicBoolean = AtomicBoolean(false),
) {
    fun isAlive(): Boolean = if (managedByTunService) !serviceStopped.get() else process?.isAlive == true
}

/**
 * Manages the lifecycle of the external `sing-box.exe` process cleanly:
 * - Resolves binary from custom path, bundled app bin, %LOCALAPPDATA%\Wisp\bin, or PATH.
 * - Compiles deterministic sing-box 1.14 config using shared `:core` [Compiler].
 * - Allocates an ephemeral loopback Clash API port and per-session bearer secret.
 * - Delegates privileged TUN runs to `WispTunService` when installed so TUN needs zero UAC prompts.
 * - Tears down process cleanly on stop or JVM shutdown so zero orphan processes remain.
 */
class SingBoxProcessManager(
    private val paths: DesktopPaths,
    private val tunService: WindowsTunServiceClient? = null,
    private val ruleSetManager: DesktopRuleSetManager? = null,
) {
    private val mutex = Mutex()
    private val random = SecureRandom()

    private val currentSession = AtomicReference<RunningCoreSession?>()

    fun findBinary(customPath: String? = null): File? {
        val candidates = buildList {
            customPath?.trim()?.takeIf { it.isNotEmpty() }?.let { add(File(it)) }
            val bundled = System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }
            if (bundled != null) {
                add(File(bundled, "sing-box.exe"))
            } else {
                val userDir = File(System.getProperty("user.dir"))
                add(File(userDir, "bin/sing-box.exe"))
                add(File(userDir, "desktop/bin/sing-box.exe"))
            }
            add(File(paths.binDir, "sing-box.exe"))
        }
        candidates.firstOrNull { it.isFile }?.let { return it }
        // Fallback to PATH
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val exe = File(dir.trim(), "sing-box.exe")
            if (exe.isFile) return exe
        }
        return null
    }

    suspend fun start(
        profileId: String,
        config: WispConfig,
        settings: DesktopSettings,
        policyState: DesktopPolicyState,
        selections: Map<String, String>,
        temporaryRules: List<TemporaryException> = emptyList(),
        extraSourceConfigs: Map<String, WispConfig> = emptyMap(),
        onLogLine: (String) -> Unit,
        onUnexpectedExit: (Int) -> Unit,
    ): Result<RunningCoreSession> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!stopLocked()) return@withLock Result.failure(IllegalStateException("无法停止原内核"))
            val binary = findBinary(settings.singBoxPath)
                ?: return@withLock Result.failure(
                    IllegalStateException("未找到 sing-box.exe，请运行 scripts/fetch-singbox-windows.ps1 或在设置中指定内核路径"),
                )

            val apiPort = allocateLoopbackPort(settings.mixedPort)
            val apiAddr = "127.0.0.1:$apiPort"
            val apiSecret = randomHex(16)

            val workRoot = paths.workDir.apply { mkdirs() }
            val sessionRel = "session"
            val sessionDir = File(workRoot, sessionRel).apply { mkdirs() }

            val (customGroupsRes, chainsRes) = policyState.resolveRouting(profileId, config, extraSourceConfigs)

            val allowed = settings.processScope(PerAppMode.ALLOW)
            if (settings.processProxyMode == PerAppMode.ALLOW && allowed.isEmpty()) {
                return@withLock Result.failure(IllegalArgumentException("E-APP-001: 没有可用的所选进程"))
            }
            val effectiveSettings = EffectiveSettings(
                fakeIp = settings.fakeIp && settings.tunEnabled,
                directDns = settings.directDns.ifBlank { "223.5.5.5" },
                remoteDoh = settings.remoteDoh.ifBlank { "https://1.1.1.1/dns-query" },
                dnsMappings = policyState.dnsMappings,
                probeUrl = settings.probeUrl,
                logLevel = settings.logLevel,
                sniffTimeoutMs = EffectiveSettings.normalizeSniffTimeoutMs(settings.sniffTimeoutMs),
                fakeIpInet4Range = EffectiveSettings.normalizeFakeIpRange(settings.fakeIpInet4Range),
                enableProbeSlots = false,
                enableSelectorCache = false,
                appRoutingSupported = true,
                allowLan = settings.allowLan,
                mixedPort = settings.mixedPort,
                tunStack = settings.tunStack,
                tunMtu = settings.tunMtu,
                ipv6Enabled = settings.ipv6Enabled,
                enableTun = settings.tunEnabled,
                enableMixedInbound = true,
                clashApiAddress = apiAddr,
                clashApiSecret = apiSecret,
                useProcessNameForApps = true,
                perAppMode = settings.processProxyMode,
                allowPackages = allowed,
                disallowPackages = settings.processScope(PerAppMode.DISALLOW),
            )

            val resources = ruleSetManager?.buildResourceSnapshot(sessionRel, policyState.customRuleSets)
                ?: ResourceSnapshot(workDirRel = sessionRel)
            val compileMode = if (settings.mode == ProxyMode.DIRECT) ProxyMode.RULE else settings.mode
            val compiled = runCatching {
                Compiler.compile(
                    config = config,
                    mode = compileMode,
                    settings = effectiveSettings,
                    selections = selections,
                    resources = resources,
                    adSettings = policyState.adSettings,
                    scheme = Scheme.normalize(settings.routingScheme),
                    temporaryRules = temporaryRules,
                    globalPolicy = policyState.global,
                    customRuleSets = policyState.customRuleSets,
                    customGroups = customGroupsRes,
                    servicePolicies = policyState.servicePolicies.values.toList(),
                    proxyChains = chainsRes,
                )
            }.getOrElse { return@withLock Result.failure(it) }

            val useTunService = settings.tunEnabled &&
                !WindowsPrivilege.isElevated() &&
                tunService != null &&
                tunService.isReady()

            val apiClient = ClashApiClient(apiAddr, apiSecret, sessionOutboundResolver(config, customGroupsRes, chainsRes))

            if (useTunService) {
                val svc = tunService!!
                var published = false
                try {
                    val started = svc.startCore(compiled.configJson, compiled.ruleSetFiles, apiAddr).getOrElse {
                        return@withLock Result.failure(it)
                    }
                    var version: String? = null
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                    while (System.nanoTime() < deadline) {
                        version = apiClient.fetchVersion(deadline)
                        if (version != null) break
                        delay(120L)
                    }
                    if (version == null) {
                        return@withLock Result.failure(IllegalStateException("TUN 服务启动 sing-box 超时"))
                    }
                    val session = RunningCoreSession(
                        process = null,
                        clashApiAddr = apiAddr,
                        clashApiSecret = apiSecret,
                        apiClient = apiClient,
                        compileResult = compiled,
                        version = version,
                        mixedPort = settings.mixedPort,
                        managedByTunService = true,
                    )
                    currentSession.set(session)
                    thread(isDaemon = true, name = "wisp-tun-svc-watch") {
                        var seq = 0L
                        var missed = 0
                        while (!session.serviceStopped.get() && currentSession.get() === session) {
                            val logs = kotlinx.coroutines.runBlocking { svc.fetchLogs(seq) }
                            if (logs != null) {
                                seq = logs.nextSeq
                                logs.lines.forEach { onLogLine(sanitizeLogLine(it)) }
                            }
                            val st = kotlinx.coroutines.runBlocking { svc.status() }
                            missed = if (st == null) missed + 1 else 0
                            val unreachable = missed >= 3 && kotlinx.coroutines.runBlocking { apiClient.fetchVersion() } == null
                            if (unreachable || (st != null && (!st.running || st.clashApiAddr != apiAddr || st.pid != started.pid))) {
                                if (currentSession.compareAndSet(session, null)) {
                                    session.serviceStopped.set(true)
                                    session.apiClient.close()
                                    onUnexpectedExit(1)
                                }
                                break
                            }
                            try {
                                Thread.sleep(1200L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                    published = true
                    return@withLock Result.success(session)
                } finally {
                    if (!published) {
                        apiClient.close()
                        withContext(kotlinx.coroutines.NonCancellable) { svc.stopCore(apiAddr) }
                    }
                }
            }

            // Materialize compiled rule_sets and config.json
            for ((relPath, bytes) in compiled.ruleSetFiles) {
                val target = File(workRoot, relPath).canonicalFile
                require(target.toPath().startsWith(workRoot.canonicalFile.toPath())) { "Illegal ruleset path: $relPath" }
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            val configFile = File(sessionDir, "config.json")
            writeTextAtomic(configFile, compiled.configJson)

            val pb = ProcessBuilder(
                binary.absolutePath,
                "run",
                "-c",
                configFile.absolutePath,
                "-D",
                workRoot.absolutePath,
            )
            pb.redirectErrorStream(true)
            val proc = runCatching { pb.start() }.getOrElse {
                apiClient.close()
                return@withLock Result.failure(it)
            }
            var published = false
            try {
                var version: String? = null

                thread(isDaemon = true, name = "wisp-singbox-log") {
                    runCatching {
                        proc.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                            lines.forEach { line -> onLogLine(sanitizeLogLine(line)) }
                        }
                    }
                }

                // Wait up to 4 seconds for Clash API to respond
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                while (System.nanoTime() < deadline && proc.isAlive) {
                    version = apiClient.fetchVersion(deadline)
                    if (version != null) break
                    delay(120L)
                }
                if (version == null || !proc.isAlive) {
                    val hint = if (settings.tunEnabled) "（TUN 模式需要管理员权限）" else ""
                    return@withLock Result.failure(IllegalStateException("sing-box 内核启动超时或失败$hint"))
                }
                val session = RunningCoreSession(proc, apiAddr, apiSecret, apiClient, compiled, version, settings.mixedPort)
                currentSession.set(session)
                proc.onExit().thenAccept {
                    if (currentSession.compareAndSet(session, null)) {
                        session.apiClient.close()
                        onUnexpectedExit(it.exitValue())
                    }
                }
                published = true
                Result.success(session)
            } finally {
                if (!published) {
                    proc.destroyForcibly()
                    apiClient.close()
                }
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        mutex.withLock { stopLocked() }
    }

    fun current(): RunningCoreSession? = currentSession.get()

    private suspend fun stopLocked(): Boolean {
        val sess = currentSession.get() ?: return true
        val stopped = runCatching {
            if (sess.managedByTunService) {
                tunService?.stopCore(sess.clashApiAddr) == true
            } else {
                val proc = sess.process ?: return@runCatching true
                if (proc.isAlive) proc.destroy()
                proc.waitFor(2, TimeUnit.SECONDS) || proc.destroyForcibly().waitFor(2, TimeUnit.SECONDS)
            }
        }.getOrDefault(false)
        if (!stopped) return currentSession.get() !== sess
        if (currentSession.compareAndSet(sess, null)) {
            sess.serviceStopped.set(true)
            runCatching { sess.apiClient.close() }
        }
        return true
    }

    private fun allocateLoopbackPort(mixedPort: Int): Int {
        val loopback = InetAddress.getByName("127.0.0.1")
        return ServerSocket(0, 1, loopback).use { socket ->
            if (socket.localPort != mixedPort) socket.localPort
            else ServerSocket(0, 1, loopback).use { it.localPort }
        }
    }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeLogLine(line: String): String =
        line.replace(Regex("(?i)(password|secret|token|uuid|private_key)([\"=:\\s]+)([^\\s,\"'}]+)"), "$1$2***")
}
