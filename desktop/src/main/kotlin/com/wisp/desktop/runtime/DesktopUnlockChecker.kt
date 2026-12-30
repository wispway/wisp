package com.wisp.desktop.runtime

import com.wisp.core.compile.ProbeCompiler
import com.wisp.core.model.Node
import com.wisp.desktop.data.DesktopSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

enum class UnlockStatus { PENDING, UNLOCKED, PARTIAL, BLOCKED, FAILED }

data class UnlockServiceResult(
    val service: String,
    val status: UnlockStatus,
    val detail: String,
)

data class NodeUnlockReport(
    val nodeId: String,
    val results: List<UnlockServiceResult>,
    val error: String? = null,
    val inProgress: Boolean = false,
)

/**
 * On-demand streaming & AI unlock detector for a single selected/inspected node.
 * Spawns a short-lived, isolated loopback-authenticated sing-box instance routed exclusively
 * through the target node so live traffic, rules, and active selections are never disturbed.
 */
object DesktopUnlockChecker {
    private val random = SecureRandom()
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    val SERVICE_ORDER = listOf("ChatGPT", "Claude", "Netflix", "Disney+", "YouTube")

    fun pendingReport(nodeId: String): NodeUnlockReport = NodeUnlockReport(
        nodeId = nodeId,
        results = SERVICE_ORDER.map { UnlockServiceResult(it, UnlockStatus.PENDING, "检测中") },
        inProgress = true,
    )

    internal fun buildSingleNodeProbeConfig(
        node: Node,
        listenPort: Int,
        username: String,
        password: String,
        directDns: String,
        ipv6Enabled: Boolean,
        autoDetectInterface: Boolean,
    ): String = ProbeCompiler.compileSingleHttpProbe(
        node = node,
        listenPort = listenPort,
        username = username,
        password = password,
        directDns = directDns.ifBlank { "223.5.5.5" },
        ipv6Enabled = ipv6Enabled,
        autoDetectInterface = autoDetectInterface,
    )

    suspend fun probeNode(
        node: Node,
        binary: File,
        settings: DesktopSettings,
        onProgress: suspend (NodeUnlockReport) -> Unit = {},
    ): NodeUnlockReport = withContext(Dispatchers.IO) {
        if (!binary.isFile) {
            return@withContext NodeUnlockReport(node.id, emptyList(), error = "未找到 sing-box 内核")
        }
        if (node.detour != null) {
            return@withContext NodeUnlockReport(node.id, emptyList(), error = "使用前置代理的节点不支持独立探测")
        }
        onProgress(pendingReport(node.id))
        val port = runCatching {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrElse {
            return@withContext NodeUnlockReport(node.id, emptyList(), error = "无法分配本地探测端口")
        }
        val user = "u" + randomHex(6)
        val pass = randomHex(12)
        val configJson = runCatching {
            buildSingleNodeProbeConfig(
                node = node,
                listenPort = port,
                username = user,
                password = pass,
                directDns = settings.directDns,
                ipv6Enabled = settings.ipv6Enabled,
                autoDetectInterface = settings.tunEnabled,
            )
        }.getOrElse {
            return@withContext NodeUnlockReport(node.id, emptyList(), error = "节点配置无法用于独立探测")
        }

        try {
            withProbeProcess(configJson, { cfg ->
                ProcessBuilder(binary.absolutePath, "run", "-c", cfg.absolutePath, "-D", cfg.parent)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }) { proc ->
                if (!waitPortOpen(port, proc, 2500L)) {
                    return@withProbeProcess NodeUnlockReport(node.id, emptyList(), error = "探测实例启动超时")
                }
                val credential = Credentials.basic(user, pass)
                val client = OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
                    .proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) null
                        else response.request.newBuilder().header("Proxy-Authorization", credential).build()
                    }
                    .connectTimeout(3500, TimeUnit.MILLISECONDS)
                    .readTimeout(4500, TimeUnit.MILLISECONDS)
                    .callTimeout(5500, TimeUnit.MILLISECONDS)
                    .followRedirects(true)
                    .build()
                NodeUnlockReport(
                    nodeId = node.id,
                    results = runChecks(client) { snapshot ->
                        onProgress(NodeUnlockReport(node.id, snapshot, inProgress = snapshot.any { it.status == UnlockStatus.PENDING }))
                    },
                    inProgress = false,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            NodeUnlockReport(node.id, emptyList(), error = "探测失败")
        }
    }

    // Compose disposal cancels the caller but JVM exit need not wait for its finally.
    // Serialize startup with the shutdown hook, including partial config writes.
    internal suspend fun <T> withProbeProcess(
        configJson: String,
        start: (File) -> Process,
        check: suspend (Process) -> T,
    ): T {
        val lock = Any()
        var directory: File? = null
        var process: Process? = null
        fun cleanup() = synchronized(lock) {
            try {
                process?.let { child ->
                    if (child.isAlive) child.destroyForcibly().waitFor(2, TimeUnit.SECONDS)
                }
            } finally {
                directory?.deleteRecursively()
            }
        }
        val runtime = Runtime.getRuntime()
        val hook = Thread({ cleanup() }, "wisp-unlock-shutdown")
        try {
            val child = synchronized(lock) {
                runtime.addShutdownHook(hook)
                val dir = Files.createTempDirectory("wisp-unlock-").toFile()
                directory = dir
                val cfg = File(dir, "config.json")
                cfg.writeText(configJson, Charsets.UTF_8)
                start(cfg).also { process = it }
            }
            child.outputStream.close()
            return check(child)
        } finally {
            try {
                cleanup()
            } finally {
                runCatching { runtime.removeShutdownHook(hook) }
            }
        }
    }

    internal suspend fun runChecks(
        client: OkHttpClient,
        onUpdate: suspend (List<UnlockServiceResult>) -> Unit = {},
    ): List<UnlockServiceResult> = coroutineScope {
        // Blocking execute() calls otherwise hold this scope (and the child process)
        // alive until all timeouts expire, even after the screen disappears.
        val abort = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                client.dispatcher.cancelAll()
            }
        }
        val stateLock = Mutex()
        val slots = SERVICE_ORDER.map { UnlockServiceResult(it, UnlockStatus.PENDING, "检测中") }.toMutableList()
        // Serialize delivery too: a slow UI handoff must not overwrite a newer snapshot.
        suspend fun publish(index: Int, result: UnlockServiceResult): UnlockServiceResult {
            stateLock.withLock {
                ensureActive()
                slots[index] = result
                onUpdate(slots.toList())
            }
            return result
        }
        try {
            listOf(
                async { publish(0, checkChatGpt(client)) },
                async { publish(1, checkClaude(client)) },
                async { publish(2, checkNetflix(client)) },
                async { publish(3, checkDisneyPlus(client)) },
                async { publish(4, checkYouTube(client)) },
            ).awaitAll()
        } finally {
            abort.cancel()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    internal fun parseCloudflareTraceLoc(body: String): String? =
        body.lineSequence()
            .firstOrNull { it.startsWith("loc=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.matches(Regex("[A-Z]{2}")) }

    private val unsupportedAiRegions = setOf("CN", "HK", "MO", "RU", "BY", "KP", "IR", "SY", "CU")

    private fun checkChatGpt(client: OkHttpClient): UnlockServiceResult = runCatching {
        val traceLoc = fetchText(client, "https://chatgpt.com/cdn-cgi/trace")?.let(::parseCloudflareTraceLoc)
        if (traceLoc != null && traceLoc in unsupportedAiRegions) {
            return@runCatching UnlockServiceResult("ChatGPT", UnlockStatus.BLOCKED, "地区受限 ($traceLoc)")
        }
        val code = fetchStatus(client, "https://api.openai.com/v1/models")
        when {
            code == 401 || code == 200 -> UnlockServiceResult("ChatGPT", UnlockStatus.UNLOCKED, traceLoc?.let { "可用 ($it)" } ?: "可用")
            code == 403 -> UnlockServiceResult("ChatGPT", UnlockStatus.BLOCKED, traceLoc?.let { "不可用 ($it)" } ?: "不可用")
            else -> UnlockServiceResult("ChatGPT", UnlockStatus.FAILED, "HTTP $code")
        }
    }.getOrElse { UnlockServiceResult("ChatGPT", UnlockStatus.FAILED, "超时") }

    private fun checkClaude(client: OkHttpClient): UnlockServiceResult = runCatching {
        val traceLoc = fetchText(client, "https://claude.ai/cdn-cgi/trace")?.let(::parseCloudflareTraceLoc)
        if (traceLoc != null && traceLoc in unsupportedAiRegions) {
            return@runCatching UnlockServiceResult("Claude", UnlockStatus.BLOCKED, "地区受限 ($traceLoc)")
        }
        val (code, finalUrl) = fetchStatusAndUrl(client, "https://claude.ai/")
        when {
            finalUrl.contains("unavailable", ignoreCase = true) ->
                UnlockServiceResult("Claude", UnlockStatus.BLOCKED, traceLoc?.let { "地区受限 ($it)" } ?: "地区受限")
            code in 200..399 || code == 403 -> {
                // Cloudflare Turnstile returns 403 on raw HTTP clients even in supported regions; trace loc confirms region.
                if (traceLoc != null && traceLoc !in unsupportedAiRegions) {
                    UnlockServiceResult("Claude", UnlockStatus.UNLOCKED, "支持 ($traceLoc)")
                } else {
                    UnlockServiceResult("Claude", UnlockStatus.PARTIAL, "需浏览器验证")
                }
            }
            else -> UnlockServiceResult("Claude", UnlockStatus.FAILED, "HTTP $code")
        }
    }.getOrElse { UnlockServiceResult("Claude", UnlockStatus.FAILED, "超时") }

    private fun checkNetflix(client: OkHttpClient): UnlockServiceResult = runCatching {
        val (nonOrigCode, nonOrigUrl) = fetchStatusAndUrl(client, "https://www.netflix.com/title/81280792")
        if (nonOrigCode == 200) {
            val region = Regex("""netflix\.com/([a-z]{2})(?:-en)?/title""", RegexOption.IGNORE_CASE)
                .find(nonOrigUrl)?.groupValues?.getOrNull(1)?.uppercase() ?: "US"
            return@runCatching UnlockServiceResult("Netflix", UnlockStatus.UNLOCKED, "完整解锁 ($region)")
        }
        val origCode = fetchStatus(client, "https://www.netflix.com/title/80018499")
        when {
            origCode == 200 -> UnlockServiceResult("Netflix", UnlockStatus.PARTIAL, "仅自制剧")
            nonOrigCode == 403 || origCode == 403 -> UnlockServiceResult("Netflix", UnlockStatus.BLOCKED, "不可用")
            else -> UnlockServiceResult("Netflix", UnlockStatus.BLOCKED, "受限")
        }
    }.getOrElse { UnlockServiceResult("Netflix", UnlockStatus.FAILED, "超时") }

    private fun checkDisneyPlus(client: OkHttpClient): UnlockServiceResult = runCatching {
        val (code, finalUrl) = fetchStatusAndUrl(client, "https://www.disneyplus.com/")
        when {
            finalUrl.contains("unavailable", ignoreCase = true) || code == 403 ->
                UnlockServiceResult("Disney+", UnlockStatus.BLOCKED, "地区受限")
            code in 200..399 -> {
                val loc = Regex("""disneyplus\.com/[a-z]{2}-([a-z]{2})""", RegexOption.IGNORE_CASE)
                    .find(finalUrl)?.groupValues?.getOrNull(1)?.uppercase()
                UnlockServiceResult("Disney+", UnlockStatus.UNLOCKED, loc?.let { "已解锁 ($it)" } ?: "已解锁")
            }
            else -> UnlockServiceResult("Disney+", UnlockStatus.FAILED, "HTTP $code")
        }
    }.getOrElse { UnlockServiceResult("Disney+", UnlockStatus.FAILED, "超时") }

    internal fun checkYouTube(client: OkHttpClient): UnlockServiceResult = runCatching {
        val body = fetchText(client, "https://www.youtube.com/premium", maxBytes = 180 * 1024)
            ?: return@runCatching UnlockServiceResult("YouTube", UnlockStatus.FAILED, "无响应")
        if (body.contains("YouTube Premium is not available in your country", ignoreCase = true)) {
            return@runCatching UnlockServiceResult("YouTube", UnlockStatus.BLOCKED, "无 Premium")
        }
        val region = Regex(""""GL":"([A-Z]{2})"""").find(body)?.groupValues?.getOrNull(1)
            ?: Regex(""""countryCode":"([A-Z]{2})"""").find(body)?.groupValues?.getOrNull(1)
        UnlockServiceResult("YouTube", UnlockStatus.UNLOCKED, region?.let { "已解锁 ($it)" } ?: "已解锁")
    }.getOrElse { UnlockServiceResult("YouTube", UnlockStatus.FAILED, "超时") }

    private fun fetchStatus(client: OkHttpClient, url: String): Int {
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        return client.newCall(req).execute().use { it.code }
    }

    private fun fetchStatusAndUrl(client: OkHttpClient, url: String): Pair<Int, String> {
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        return client.newCall(req).execute().use { it.code to it.request.url.toString() }
    }

    private fun fetchText(client: OkHttpClient, url: String, maxBytes: Int = 32 * 1024): String? {
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.peekBody(maxBytes.toLong()).string()
        }
    }

    private suspend fun waitPortOpen(port: Int, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline && proc.isAlive) {
            val open = runCatching {
                java.net.Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 150)
                    true
                }
            }.getOrDefault(false)
            if (open) return true
            delay(80L)
        }
        return false
    }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }
}
