package com.wisp.app.corebridge

import android.content.Context
import com.wisp.app.BuildConfig
import com.wisp.core.compile.ProbeSpec
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns a libbox CommandServer running a non-TUN config inside the dedicated `:probe` Android process.
 * Lives only in that process: its TCP command port, working directory and cache are private to it,
 * and the app UID is excluded from Wisp's VPN so probe sockets go straight to the underlying network.
 */
class IsolatedProbeEngine(private val context: Context) {
    private val mutex = Mutex()
    private var setupDone = false
    @Volatile private var server: CommandServer? = null
    @Volatile private var client: CommandClient? = null
    @Volatile private var runningConfigHash: String? = null
    private var readyLatch: CountDownLatch? = null

    private val workingDir = File(context.filesDir, "probe-runtime")
    private val tempDir = File(context.cacheDir, "probe-tmp")
    private val listenPort: Int = allocateTcpPort()
    private val controlSecret: String = UUID.randomUUID().toString()

    /** Starts or reloads the isolated box. Concurrent callers with the same config share one session. */
    suspend fun ensureStarted(configJson: String) = withContext(Dispatchers.IO) {
        val hash = sha256(configJson)
        mutex.withLock {
            if (server != null && client != null && runningConfigHash == hash) return@withContext
            closeAllLocked()
            ensureSetupLocked()
            workingDir.mkdirs()
            tempDir.mkdirs()

            val latch = CountDownLatch(1)
            readyLatch = latch
            val platform = PlatformBridge(
                context = context.applicationContext,
                vpn = null,
                attachTun = { throw IllegalStateException("isolated probe never opens a tun") },
                protectHandler = { true },
            )
            val createdServer = Libbox.newCommandServer(ServerCallbacks(), platform)
            try {
                createdServer.start()
            } catch (t: Throwable) {
                runCatching { createdServer.close() }
                throw IllegalStateException("独立探测服务启动失败", t)
            }
            server = createdServer
            try {
                createdServer.startOrReloadService(configJson, OverrideOptions())
            } catch (t: Throwable) {
                closeAllLocked()
                throw IllegalStateException("独立探测配置无效：${t.message ?: "内核拒绝"}", t)
            }

            val options = CommandClientOptions()
            options.statusInterval = 10_000_000_000L
            options.addCommand(Libbox.CommandGroup)
            val newClient = Libbox.newCommandClient(ClientCallbacks(latch), options)
            client = newClient
            Thread({
                runCatching { newClient.connect() }
            }, "wisp-probe-cmd-client").start()

            val ready = runCatching { latch.await(12, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!ready || client !== newClient) {
                closeAllLocked()
                throw IllegalStateException("独立探测命令通道未就绪")
            }
            runningConfigHash = hash
        }
    }

    suspend fun select(slot: Int, outboundTag: String) = withContext(Dispatchers.IO) {
        if (slot !in 0 until ProbeSpec.SLOT_COUNT) throw IllegalArgumentException("探测槽位无效")
        val current = client ?: throw IllegalStateException("独立探测服务未启动")
        if (runningConfigHash == null) throw IllegalStateException("独立探测配置已失效")
        current.selectOutbound(ProbeSpec.selectorTag(slot), outboundTag)
    }

    suspend fun reset() = withContext(Dispatchers.IO) {
        mutex.withLock { closeAllLocked() }
    }

    private suspend fun ensureSetupLocked() {
        if (setupDone) return
        val options = SetupOptions()
        options.setBasePath(workingDir.absolutePath)
        options.setWorkingPath(workingDir.absolutePath)
        options.setTempPath(tempDir.absolutePath)
        options.setFixAndroidStack(false)
        options.setCommandServerListenPort(listenPort)
        options.setCommandServerSecret(controlSecret)
        options.setLogMaxLines(800)
        options.setDebug(false)
        options.setCrashReportSource("WispProbe")
        options.setAppVersion(BuildConfig.VERSION_CODE.toString())
        options.setAppMarketingVersion(BuildConfig.VERSION_NAME)
        options.setOomKillerEnabled(false)
        options.setOomKillerDisabled(false)
        options.setPowerReportEnabled(false)
        Libbox.setup(options)
        setupDone = true
    }

    private fun closeAllLocked() {
        runningConfigHash = null
        readyLatch = null
        val oldClient = client
        client = null
        if (oldClient != null) runCatching { oldClient.disconnect() }
        val oldServer = server
        server = null
        if (oldServer != null) {
            runCatching { oldServer.closeService() }
            runCatching { oldServer.close() }
        }
        runCatching { workingDir.listFiles()?.forEach { it.deleteRecursively() } }
        runCatching { tempDir.listFiles()?.forEach { it.deleteRecursively() } }
    }

    companion object {
        fun allocateTcpPort(): Int {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { return it.localPort }
        }

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }

    private class ServerCallbacks : CommandServerHandler {
        override fun connectSSHAgent(): Int = 0
        override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()
        override fun serviceReload() = Unit
        override fun serviceStop() = Unit
        override fun setSystemProxyEnabled(enabled: Boolean) = Unit
        override fun triggerNativeCrash() = Unit
        override fun writeDebugMessage(message: String?) = Unit
    }

    private class ClientCallbacks(private val latch: CountDownLatch) : CommandClientHandler {
        private val once = AtomicBoolean(false)
        override fun connected() { if (once.compareAndSet(false, true)) latch.countDown() }
        override fun disconnected(message: String?) = Unit
        override fun clearLogs() = Unit
        override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) = Unit
        override fun updateClashMode(newMode: String?) = Unit
        override fun setDefaultLogLevel(level: Int) = Unit
        override fun writeConnectionEvents(events: ConnectionEvents?) = Unit
        override fun writeGroups(message: OutboundGroupIterator?) = Unit
        override fun writeLogs(messageList: LogIterator?) = Unit
        override fun writeOutbounds(message: OutboundGroupItemIterator?) = Unit
        override fun writeStatus(message: StatusMessage?) = Unit
    }
}
