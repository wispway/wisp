package com.wisp.desktop.runtime

import com.wisp.core.compile.CompileResult
import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.ProxyMode
import com.wisp.core.compile.ResourceSnapshot
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.writeTextAtomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class RunningCoreSession(
    val process: Process,
    val clashApiAddr: String,
    val clashApiSecret: String,
    val apiClient: ClashApiClient,
    val compileResult: CompileResult,
)

/**
 * Manages the lifecycle of the external `sing-box.exe` process cleanly:
 * - Resolves binary from custom path, bundled app bin, %LOCALAPPDATA%\Wisp\bin, or PATH.
 * - Compiles deterministic sing-box 1.14 config using shared `:core` [Compiler].
 * - Allocates an ephemeral loopback Clash API port and per-session bearer secret.
 * - Tears down process cleanly on stop or JVM shutdown so zero orphan processes remain.
 */
class SingBoxProcessManager(private val paths: DesktopPaths) {
    private val mutex = Mutex()
    private val random = SecureRandom()

    @Volatile
    private var currentSession: RunningCoreSession? = null

    fun findBinary(customPath: String? = null): File? {
        val candidates = buildList {
            customPath?.trim()?.takeIf { it.isNotEmpty() }?.let { add(File(it)) }
            val userDir = File(System.getProperty("user.dir"))
            add(File(userDir, "bin/sing-box.exe"))
            add(File(userDir, "desktop/bin/sing-box.exe"))
            add(File(paths.binDir, "sing-box.exe"))
            // Check bundled app image resources next to jpackage exe
            System.getProperty("compose.application.resources.dir")?.let { add(File(it, "sing-box.exe")) }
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
        onLogLine: (String) -> Unit,
        onUnexpectedExit: (Int) -> Unit,
    ): Result<RunningCoreSession> = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
            val binary = findBinary(settings.singBoxPath)
                ?: return@withLock Result.failure(
                    IllegalStateException("未找到 sing-box.exe，请运行 scripts/fetch-singbox-windows.ps1 或在设置中指定内核路径"),
                )

            val apiPort = allocateLoopbackPort()
            val apiAddr = "127.0.0.1:$apiPort"
            val apiSecret = randomHex(16)
            val probeSecret = randomHex(12)

            val workRoot = paths.workDir.apply { mkdirs() }
            val sessionRel = "session"
            val sessionDir = File(workRoot, sessionRel).apply { mkdirs() }

            val sourceConfigs = mapOf(profileId to config)
            val customGroupsRes = CustomGroupResolver.resolve(profileId, config, policyState.customGroups, sourceConfigs)
            val chainsRes = ProxyChainResolver.resolve(profileId, config, policyState.proxyChains, customGroupsRes, sourceConfigs)

            val effectiveSettings = EffectiveSettings(
                fakeIp = settings.fakeIp,
                directDns = settings.directDns.ifBlank { "223.5.5.5" },
                remoteDoh = settings.remoteDoh.ifBlank { "https://1.1.1.1/dns-query" },
                logLevel = settings.logLevel,
                probeSecret = probeSecret,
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
            )

            val compileMode = if (settings.mode == ProxyMode.DIRECT) ProxyMode.RULE else settings.mode
            val compiled = runCatching {
                Compiler.compile(
                    config = config,
                    mode = compileMode,
                    settings = effectiveSettings,
                    selections = selections,
                    resources = ResourceSnapshot(workDirRel = sessionRel),
                    adSettings = policyState.adSettings,
                    globalPolicy = policyState.global,
                    customGroups = customGroupsRes,
                    servicePolicies = policyState.servicePolicies.values.toList(),
                    proxyChains = chainsRes,
                )
            }.getOrElse { return@withLock Result.failure(it) }

            // Materialize compiled rule_sets and config.json
            for ((relPath, bytes) in compiled.ruleSetFiles) {
                val target = File(workRoot, relPath).canonicalFile
                require(target.path.startsWith(workRoot.canonicalPath)) { "Illegal ruleset path: $relPath" }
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
            val proc = runCatching { pb.start() }.getOrElse { return@withLock Result.failure(it) }
            val apiClient = ClashApiClient(apiAddr, apiSecret)
            val session = RunningCoreSession(proc, apiAddr, apiSecret, apiClient, compiled)
            currentSession = session

            thread(isDaemon = true, name = "wisp-singbox-log") {
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.forEach { line -> onLogLine(sanitizeLogLine(line)) }
                    }
                }
                val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (currentSession === session) {
                    currentSession = null
                    onUnexpectedExit(exit)
                }
            }

            // Wait up to 4 seconds for Clash API to respond
            var ready = false
            val deadline = System.currentTimeMillis() + 4_000L
            while (System.currentTimeMillis() < deadline && proc.isAlive) {
                if (apiClient.fetchVersion() != null) {
                    ready = true
                    break
                }
                Thread.sleep(120L)
            }
            if (!ready) {
                stopLocked()
                val hint = if (settings.tunEnabled) "（TUN 模式需要管理员权限）" else ""
                return@withLock Result.failure(IllegalStateException("sing-box 内核启动超时或失败$hint"))
            }
            Result.success(session)
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        mutex.withLock { stopLocked() }
    }

    fun stopBlockingOnShutdown() {
        stopLocked()
    }

    fun current(): RunningCoreSession? = currentSession

    private fun stopLocked() {
        val sess = currentSession ?: return
        currentSession = null
        runCatching { sess.apiClient.close() }
        runCatching {
            if (sess.process.isAlive) {
                sess.process.destroy()
                if (!sess.process.waitFor(2, TimeUnit.SECONDS)) {
                    sess.process.destroyForcibly()
                }
            }
        }
    }

    private fun allocateLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeLogLine(line: String): String =
        line.replace(Regex("(?i)(password|secret|token|uuid|private_key)([\"=:\\s]+)([^\\s,\"'}]+)"), "$1$2***")
}
