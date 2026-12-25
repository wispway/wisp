package com.wisp.app.corebridge

import android.content.Context
import com.wisp.app.BuildConfig
import com.wisp.core.compile.ProbeSpec
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionEventIterator
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogEntry
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroup
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.StatusMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * All libbox bindings stay inside corebridge (ARCH §1).
 * Owns the libbox setup, one CommandServer per VPN service session and one CommandClient
 * for status/log/connection/group snapshots.
 */
class CoreBridge(private val context: Context) {
    @Volatile
    private var setupDone = false
    private val setupMutex = Mutex()

    private val serverLock = Any()
    private var server: CommandServer? = null

    private val clientLock = Any()
    private val connectionsLock = Any()
    private var client: CommandClient? = null
    private var clientGeneration = AtomicInteger(0)
    private var clientConnections: Connections? = null

    @Volatile
    private var observeConnections = true

    @Volatile
    var listener: CoreEventListener? = null

    /**
     * Pauses expensive JNI/Kotlin connection-list snapshots while the UI is backgrounded, while
     * keeping libbox's internal delta tracker in sync; immediately flushes a fresh snapshot when
     * the UI returns to the foreground (v0.8.0 battery & memory optimization).
     */
    fun setObserveConnections(observe: Boolean) {
        val changed = observeConnections != observe
        observeConnections = observe
        if (observe && changed) {
            val gen = clientGeneration.get()
            Thread({ emitConnectionsSnapshot(gen) }, "wisp-conn-sync").start()
        }
    }

    private fun emitConnectionsSnapshot(generation: Int) {
        val connections = synchronized(clientLock) {
            if (generation == clientGeneration.get()) clientConnections else null
        } ?: return
        runCatching {
            val list = synchronized(connectionsLock) {
                if (generation != clientGeneration.get()) return@runCatching
                collectConnectionsLocked(connections)
            }
            synchronized(clientLock) {
                if (generation == clientGeneration.get()) listener?.onConnections(list)
            }
        }
    }

    private fun collectConnectionsLocked(connections: Connections): List<CoreConnection> {
        connections.filterState(Libbox.ConnectionStateAll.toInt())
        val nowMs = System.currentTimeMillis()
        val list = mutableListOf<CoreConnection>()
        val iterator = connections.iterator()
        while (iterator.hasNext()) {
            val c = iterator.next() ?: continue
            if (ProbeSpec.isInternalTag(c.getInbound() ?: "")) continue
            val closed = c.getClosedAt().let { if (it in 1..9_999_999_999L) it * 1000 else it }
            if (closed > 0L && nowMs - closed > RECENT_CONNECTION_WINDOW_MS) continue
            val chain = mutableListOf<String>()
            val chainIterator = c.chain()
            if (chainIterator != null) {
                while (chainIterator.hasNext()) chain += chainIterator.next() ?: ""
            }
            val created = c.getCreatedAt().let { if (it in 1..9_999_999_999L) it * 1000 else it }
            val packages = runCatching {
                val pi = c.getProcessInfo() ?: return@runCatching emptyList<String>()
                val pkgIt = pi.packageNames() ?: return@runCatching emptyList<String>()
                val out = LinkedHashSet<String>()
                while (pkgIt.hasNext()) {
                    val p = pkgIt.next()?.trim().orEmpty()
                    if (p.isNotEmpty()) out.add(p)
                }
                out.toList()
            }.getOrDefault(emptyList())
            list += CoreConnection(
                id = c.getID() ?: "",
                inbound = c.getInbound() ?: "",
                inboundType = c.getInboundType() ?: "",
                network = c.getNetwork() ?: "",
                protocol = c.getProtocol() ?: "",
                source = c.getSource() ?: "",
                destination = c.getDestination() ?: "",
                domain = c.getDomain() ?: "",
                rule = c.getRule() ?: "",
                outbound = c.getOutbound() ?: "",
                outboundType = c.getOutboundType() ?: "",
                chain = chain,
                upload = c.getUplinkTotal(),
                download = c.getDownlinkTotal(),
                createdAtMs = created,
                packageNames = packages,
                closedAtMs = closed,
            )
        }
        return list
    }

    suspend fun ensureSetup() {
        if (setupDone) return
        setupMutex.withLock {
            if (setupDone) return
            withContext(Dispatchers.IO) {
                val base = context.filesDir.also { it.mkdirs() }
                val temp = context.cacheDir.also { it.mkdirs() }
                val options = SetupOptions()
                options.setBasePath(base.path)
                options.setWorkingPath(base.path)
                options.setTempPath(temp.path)
                options.setFixAndroidStack(false)
                options.setCommandServerListenPort(0)
                options.setCommandServerSecret("")
                options.setLogMaxLines(2500)
                options.setDebug(false)
                options.setCrashReportSource("Wisp")
                options.setAppVersion(BuildConfig.VERSION_CODE.toString())
                options.setAppMarketingVersion(BuildConfig.VERSION_NAME)
                options.setOomKillerEnabled(false)
                options.setOomKillerDisabled(false)
                options.setPowerReportEnabled(false)
                Libbox.setup(options)
            }
            setupDone = true
        }
    }

    val kernelVersion: String
        get() = runCatching { Libbox.version() }.getOrDefault("unknown")

    /** Throws on invalid configuration (CONTRACT §5 "配置检查"). */
    suspend fun checkConfig(configJson: String) {
        ensureSetup()
        withContext(Dispatchers.IO) {
            Libbox.checkConfig(configJson)
        }
    }

    suspend fun startServer(platform: PlatformBridge, onStop: () -> Unit, onDebug: (String) -> Unit) {
        val handler = ServerHandler(onStop, onDebug)
        ensureSetup()
        withContext(Dispatchers.IO) {
            val created = Libbox.newCommandServer(handler, platform)
            try {
                created.start()
            } catch (t: Throwable) {
                runCatching { created.close() }
                throw t
            }
            synchronized(serverLock) {
                server?.let { runCatching { it.close() } }
                server = created
            }
        }
    }

    /** Throws if the kernel rejects or fails to start the service. */
    suspend fun startOrReloadService(configJson: String) {
        val current = synchronized(serverLock) { server } ?: throw IllegalStateException("内核服务尚未启动")
        withContext(Dispatchers.IO) {
            current.startOrReloadService(configJson, OverrideOptions())
        }
    }

    suspend fun closeService() {
        val current = synchronized(serverLock) { server } ?: return
        withContext(Dispatchers.IO) {
            runCatching { current.closeService() }
        }
    }

    suspend fun closeServer() {
        val current = synchronized(serverLock) {
            val s = server
            server = null
            s
        } ?: return
        withContext(Dispatchers.IO) {
            runCatching { current.closeService() }
            runCatching { current.close() }
        }
    }

    fun startClient() {
        synchronized(clientLock) {
            if (client != null) return
            val generation = clientGeneration.incrementAndGet()
            val handler = ClientHandler(generation)
            val options = CommandClientOptions()
            options.setStatusInterval(1_000_000_000L)
            options.addCommand(Libbox.CommandStatus)
            options.addCommand(Libbox.CommandGroup)
            options.addCommand(Libbox.CommandLog)
            options.addCommand(Libbox.CommandConnections)
            options.addCommand(Libbox.CommandOutbounds)
            val newClient = Libbox.newCommandClient(handler, options)
            client = newClient
            clientConnections = Libbox.newConnections()
            Thread({
                try {
                    newClient.connect()
                } catch (t: Throwable) {
                    if (generation == clientGeneration.get()) {
                        listener?.onClientDisconnected(t.message ?: "连接内核命令通道失败")
                    }
                }
            }, "wisp-command-client").start()
        }
    }

    fun stopClient() {
        val old: CommandClient?
        synchronized(clientLock) {
            clientGeneration.incrementAndGet()
            old = client
            client = null
            clientConnections = null
        }
        if (old != null) {
            Thread({
                runCatching { old.disconnect() }
            }, "wisp-command-client-stop").start()
        }
    }

    private fun activeClient(): CommandClient =
        synchronized(clientLock) { client } ?: throw IllegalStateException("内核命令通道未连接")

    suspend fun selectOutbound(groupTag: String, outboundTag: String) {
        withContext(Dispatchers.IO) {
            activeClient().selectOutbound(groupTag, outboundTag)
        }
    }

    /** Selects [nodeTag] on one hidden probe selector so the next probe request really uses it. */
    suspend fun selectProbeNode(slot: Int, nodeTag: String) {
        withContext(Dispatchers.IO) {
            activeClient().selectOutbound(ProbeSpec.selectorTag(slot), nodeTag)
        }
    }

    suspend fun closeConnection(connectionId: String) {
        withContext(Dispatchers.IO) {
            activeClient().closeConnection(connectionId)
        }
    }

    suspend fun clearLogs() {
        withContext(Dispatchers.IO) {
            activeClient().clearLogs()
        }
    }

    private inner class ClientHandler(private val generation: Int) : CommandClientHandler {
        private fun active() = generation == clientGeneration.get()

        override fun connected() {
            if (active()) listener?.onClientConnected()
        }

        override fun disconnected(message: String) {
            if (active()) listener?.onClientDisconnected(message.ifBlank { "内核命令通道已断开" })
        }

        override fun writeStatus(message: StatusMessage) {
            if (!active()) return
            listener?.onStatus(
                CoreStatus(
                    memory = message.getMemory(),
                    goroutines = message.getGoroutines(),
                    connectionsIn = message.getConnectionsIn(),
                    connectionsOut = message.getConnectionsOut(),
                    trafficAvailable = message.getTrafficAvailable(),
                    uplink = message.getUplink(),
                    downlink = message.getDownlink(),
                    uplinkTotal = message.getUplinkTotal(),
                    downlinkTotal = message.getDownlinkTotal(),
                ),
            )
        }

        override fun writeGroups(message: OutboundGroupIterator) {
            if (!active()) return
            val groups = mutableListOf<CoreGroup>()
            while (message.hasNext()) {
                val g = message.next() ?: continue
                val items = mutableListOf<CoreGroupItem>()
                val iterator: OutboundGroupItemIterator? = g.getItems()
                if (iterator != null) {
                    while (iterator.hasNext()) {
                        val item = iterator.next() ?: continue
                        items += CoreGroupItem(
                            tag = item.getTag() ?: "",
                            type = item.getType() ?: "",
                            urlTestTime = item.getURLTestTime(),
                            urlTestDelay = item.getURLTestDelay(),
                        )
                    }
                }
                groups += CoreGroup(
                    tag = g.getTag() ?: "",
                    type = g.getType() ?: "",
                    selectable = g.getSelectable(),
                    selected = g.getSelected() ?: "",
                    isExpand = g.getIsExpand(),
                    items = items,
                )
            }
            val visible = groups.filterNot { ProbeSpec.isInternalTag(it.tag) }
            if (active()) listener?.onGroups(visible)
        }

        override fun writeOutbounds(message: OutboundGroupItemIterator) {
            if (!active()) return
            val items = mutableListOf<CoreGroupItem>()
            while (message.hasNext()) {
                val item = message.next() ?: continue
                items += CoreGroupItem(
                    tag = item.getTag() ?: "",
                    type = item.getType() ?: "",
                    urlTestTime = item.getURLTestTime(),
                    urlTestDelay = item.getURLTestDelay(),
                )
            }
            val visible = items.filterNot { ProbeSpec.isInternalTag(it.tag) }
            if (active()) listener?.onOutbounds(visible)
        }

        override fun writeLogs(messageList: LogIterator) {
            if (!active()) return
            val lines = mutableListOf<CoreLogLine>()
            while (messageList.hasNext()) {
                val entry: LogEntry = messageList.next() ?: continue
                lines += CoreLogLine(entry.getLevel(), entry.getMessage() ?: "")
            }
            if (active() && lines.isNotEmpty()) listener?.onLogs(lines)
        }

        override fun clearLogs() {
            if (active()) listener?.onLogsCleared()
        }

        override fun writeConnectionEvents(events: io.nekohasekai.libbox.ConnectionEvents?) {
            if (!active() || events == null) return
            val connections = synchronized(clientLock) { if (active()) clientConnections else null } ?: return
            runCatching {
                val list = synchronized(connectionsLock) {
                    if (!active()) return@runCatching
                    connections.applyEvents(events)
                    if (!observeConnections) return@runCatching
                    collectConnectionsLocked(connections)
                }
                // Do not let a stale client publish after stopClient() cleared its session.
                synchronized(clientLock) { if (active()) listener?.onConnections(list) }
            }.onFailure {
                if (active()) listener?.onClientDisconnected("读取活动连接失败：${it.javaClass.simpleName}")
            }
        }

        override fun initializeClashMode(modeList: io.nekohasekai.libbox.StringIterator?, currentMode: String?) = Unit

        override fun updateClashMode(newMode: String?) = Unit

        override fun setDefaultLogLevel(level: Int) = Unit
    }

    private class ServerHandler(
        private val onStop: () -> Unit,
        private val onDebug: (String) -> Unit,
    ) : CommandServerHandler {
        override fun connectSSHAgent(): Int = 0
        override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()
        override fun serviceReload() {}
        override fun serviceStop() {
            onStop()
        }
        override fun setSystemProxyEnabled(enabled: Boolean) {}
        override fun triggerNativeCrash() {}
        override fun writeDebugMessage(message: String?) {
            if (!message.isNullOrBlank()) onDebug(message)
        }
    }
}
