package com.wisp.desktop.runtime

import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.RuleTypes
import com.wisp.core.policy.PersonalRule
import com.wisp.desktop.cloud.DesktopCloudService
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopHttp
import com.wisp.desktop.data.DesktopPaths
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopProfileStore
import com.wisp.desktop.data.DesktopRuntimeState
import com.wisp.desktop.data.DesktopSettings
import com.wisp.desktop.data.DesktopSettingsStore
import com.wisp.desktop.data.EgressInfo
import com.wisp.desktop.data.EnginePhase
import com.wisp.desktop.data.LiveConnection
import com.wisp.desktop.data.TrafficSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Central desktop application container + reactive proxy runtime controller.
 */
class DesktopAppGraph(val paths: DesktopPaths = DesktopPaths(DesktopPaths.defaultRoot())) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsStore = DesktopSettingsStore(paths)
    val profileStore = DesktopProfileStore(paths)
    val policyStore = DesktopPolicyStore(paths)
    val accountStore = DesktopAccountStore(paths)
    val systemProxy = WindowsSystemProxy(paths)
    val processManager = SingBoxProcessManager(paths)
    lateinit var controller: DesktopEngineController
        private set
    lateinit var cloudService: DesktopCloudService
        private set

    suspend fun initialize() {
        settingsStore.initialize()
        profileStore.initialize()
        policyStore.initialize()
        accountStore.initialize()
        systemProxy.recoverIfNeeded()

        controller = DesktopEngineController(
            scope = scope,
            settingsStore = settingsStore,
            profileStore = profileStore,
            policyStore = policyStore,
            systemProxy = systemProxy,
            processManager = processManager,
        )
        cloudService = DesktopCloudService(
            accountStore = accountStore,
            policyStore = policyStore,
            onLocalPolicySynced = {
                if (controller.state.value.isRunning) {
                    controller.reloadIfRunning()
                }
            },
        )
        controller.refreshBinaryStatus()
    }

    fun shutdownBlocking() {
        systemProxy.disableBlockingOnShutdown()
        processManager.stopBlockingOnShutdown()
    }
}

class DesktopEngineController(
    private val scope: CoroutineScope,
    private val settingsStore: DesktopSettingsStore,
    private val profileStore: DesktopProfileStore,
    private val policyStore: DesktopPolicyStore,
    private val systemProxy: WindowsSystemProxy,
    private val processManager: SingBoxProcessManager,
) {
    private val opMutex = Mutex()
    private val _state = MutableStateFlow(DesktopRuntimeState())
    val state: StateFlow<DesktopRuntimeState> = _state.asStateFlow()

    private var trafficSocket: WebSocket? = null
    private var pollJob: Job? = null
    private val historyMap = LinkedHashMap<String, LiveConnection>()

    fun refreshBinaryStatus() {
        val bin = processManager.findBinary(settingsStore.current().singBoxPath)
        _state.update { it.copy(singBoxFound = bin != null) }
    }

    fun toggleStartStop() {
        scope.launch {
            if (_state.value.isRunning || _state.value.phase == EnginePhase.STARTING) {
                stop()
            } else {
                start()
            }
        }
    }

    suspend fun start(): Boolean = opMutex.withLock {
        val active = profileStore.current().activeProfile
        if (active == null) {
            _state.update { it.copy(phase = EnginePhase.ERROR, lastError = "请先导入订阅或节点配置") }
            return@withLock false
        }
        val settings = settingsStore.current()
        if (settings.mode == ProxyMode.DIRECT) {
            // Direct mode stops proxy core and clears system proxy cleanly
            stopLocked()
            return@withLock true
        }
        _state.update { it.copy(phase = EnginePhase.STARTING, lastError = null) }

        val res = processManager.start(
            profileId = active.meta.id,
            config = active.config,
            settings = settings,
            policyState = policyStore.current(),
            selections = active.meta.selections,
            onLogLine = { line ->
                _state.update { cur ->
                    val next = (cur.logs + line).takeLast(200)
                    cur.copy(logs = next)
                }
            },
            onUnexpectedExit = { code ->
                scope.launch {
                    systemProxy.disable()
                    stopObservers()
                    _state.update {
                        it.copy(
                            phase = EnginePhase.ERROR,
                            downBps = 0L,
                            upBps = 0L,
                            lastError = "内核异常退出（exit $code）",
                        )
                    }
                }
            },
        )
        val session = res.getOrElse { err ->
            _state.update { it.copy(phase = EnginePhase.ERROR, lastError = err.message ?: "启动失败") }
            return@withLock false
        }

        if (settings.systemProxy) {
            systemProxy.enable(settings.mixedPort)
        } else {
            systemProxy.disable()
        }

        val ver = session.apiClient.fetchVersion() ?: "1.14.10"
        _state.update {
            it.copy(
                phase = EnginePhase.RUNNING,
                startedAtMs = System.currentTimeMillis(),
                lastError = null,
                singBoxVersion = ver,
                singBoxFound = true,
                trafficHistory = List(36) { TrafficSample(0L, 0L) },
            )
        }
        startObservers(session)
        scope.launch {
            delay(600L)
            refreshEgressInfo()
            runConnectivityProbes()
        }
        true
    }

    suspend fun stop() = opMutex.withLock {
        stopLocked()
    }

    private suspend fun stopLocked() {
        _state.update { it.copy(phase = EnginePhase.STOPPING) }
        stopObservers()
        systemProxy.disable()
        processManager.stop()
        _state.update {
            it.copy(
                phase = EnginePhase.STOPPED,
                startedAtMs = 0L,
                downBps = 0L,
                upBps = 0L,
                connections = emptyList(),
                coreMemoryBytes = 0L,
                lastError = null,
            )
        }
    }

    suspend fun reloadIfRunning() {
        if (_state.value.isRunning) {
            start()
        }
    }

    fun setMode(mode: ProxyMode) {
        scope.launch {
            settingsStore.update { it.copy(mode = mode) }
            if (_state.value.isRunning) {
                if (mode == ProxyMode.DIRECT) stop() else start()
            }
        }
    }

    fun setSystemProxy(enabled: Boolean) {
        scope.launch {
            settingsStore.update { it.copy(systemProxy = enabled) }
            if (_state.value.isRunning) {
                if (enabled) systemProxy.enable(settingsStore.current().mixedPort) else systemProxy.disable()
            }
        }
    }

    fun setTunEnabled(enabled: Boolean) {
        scope.launch {
            settingsStore.update { it.copy(tunEnabled = enabled) }
            reloadIfRunning()
        }
    }

    fun selectNode(groupTag: String, targetTag: String) {
        scope.launch {
            val active = profileStore.current().activeProfile ?: return@launch
            profileStore.updateSelection(active.meta.id, groupTag, targetTag)
            val sess = processManager.current()
            if (sess != null && _state.value.isRunning) {
                val ok = sess.apiClient.selectGroupProxy(groupTag, targetTag)
                if (!ok) {
                    reloadIfRunning()
                } else {
                    delay(350L)
                    refreshEgressInfo()
                }
            }
        }
    }

    fun closeConnection(id: String) {
        scope.launch {
            processManager.current()?.apiClient?.closeConnection(id)
        }
    }

    fun clearConnections() {
        scope.launch {
            processManager.current()?.apiClient?.closeAllConnections()
            historyMap.clear()
            _state.update { it.copy(connections = emptyList(), recentHistory = emptyList()) }
        }
    }

    fun addQuickDomainRule(domain: String, target: String) {
        scope.launch {
            val clean = domain.trim().lowercase().substringBefore(":")
            if (clean.isBlank()) return@launch
            policyStore.update { cur ->
                val filtered = cur.global.personalRules.filterNot { it.value.equals(clean, ignoreCase = true) }
                val nextRule = PersonalRule(
                    id = "rule_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    type = RuleTypes.DOMAIN_SUFFIX,
                    value = clean,
                    target = target,
                )
                cur.copy(global = cur.global.copy(personalRules = listOf(nextRule) + filtered))
            }
            reloadIfRunning()
        }
    }

    fun testSingleNode(nodeId: String) {
        scope.launch {
            val sess = processManager.current() ?: return@launch
            val delayMs = sess.apiClient.testProxyDelay(nodeId) ?: -1
            _state.update { it.copy(nodeDelays = it.nodeDelays + (nodeId to delayMs)) }
        }
    }

    fun batchTestNodes(nodeIds: List<String>) {
        if (nodeIds.isEmpty() || _state.value.testingNodes) return
        scope.launch {
            val sess = processManager.current()
            if (sess == null) {
                _state.update { it.copy(lastError = "请先启动代理后再测速") }
                return@launch
            }
            _state.update { it.copy(testingNodes = true, testProgress = 0.04f) }
            val sem = Semaphore(6)
            var completed = 0
            val total = nodeIds.size
            coroutineScope {
                nodeIds.map { id ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val delayMs = sess.apiClient.testProxyDelay(id) ?: -1
                            synchronized(this@DesktopEngineController) {
                                completed++
                            }
                            _state.update { cur ->
                                cur.copy(
                                    nodeDelays = cur.nodeDelays + (id to delayMs),
                                    testProgress = (completed.toFloat() / total).coerceIn(0.05f, 1f),
                                )
                            }
                        }
                    }
                }.awaitAll()
            }
            _state.update { it.copy(testingNodes = false, testProgress = 0f) }
        }
    }

    fun runConnectivityProbes() {
        scope.launch {
            val probes = _state.value.probes
            _state.update { cur -> cur.copy(probes = cur.probes.map { it.copy(testing = true, failed = false) }) }
            val client = buildProbeHttpClient()
            val results = coroutineScope {
                probes.map { p ->
                    async(Dispatchers.IO) {
                        val t0 = System.nanoTime()
                        val ok = runCatching {
                            client.newCall(Request.Builder().url(p.url).head().build()).execute().use {
                                it.code in 200..499
                            }
                        }.getOrDefault(false)
                        val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                        if (ok) p.copy(latencyMs = ms, testing = false, failed = false)
                        else p.copy(latencyMs = null, testing = false, failed = true)
                    }
                }.awaitAll()
            }
            _state.update { it.copy(probes = results) }
        }
    }

    fun refreshEgressInfo() {
        scope.launch(Dispatchers.IO) {
            val client = buildProbeHttpClient()
            val info = runCatching {
                client.newCall(Request.Builder().url("https://ipinfo.io/json").get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val txt = resp.body?.let { DesktopHttp.readLimitedText(it, 64 * 1024) } ?: return@runCatching null
                    val obj = Json.parseToJsonElement(txt).jsonObject
                    val ip = obj["ip"]?.jsonPrimitive?.content.orEmpty()
                    val cc = obj["country"]?.jsonPrimitive?.content.orEmpty()
                    val orgRaw = obj["org"]?.jsonPrimitive?.content.orEmpty()
                    val org = orgRaw.replace(Regex("^AS\\d+\\s+"), "").trim()
                    EgressInfo(ip = ip, countryCode = cc, org = org)
                }
            }.getOrNull()
            if (info != null && info.ip.isNotBlank()) {
                _state.update { it.copy(egress = info) }
            }
        }
    }

    private fun buildProbeHttpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
        if (_state.value.isRunning) {
            val port = settingsStore.current().mixedPort
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
        }
        return builder.build()
    }

    private fun startObservers(session: RunningCoreSession) {
        stopObservers()
        trafficSocket = session.apiClient.openTrafficStream(
            onSample = { sample ->
                _state.update { cur ->
                    val nextHist = (cur.trafficHistory + sample).takeLast(42)
                    cur.copy(downBps = sample.downBps, upBps = sample.upBps, trafficHistory = nextHist)
                }
            },
        )
        pollJob = scope.launch {
            while (isActive && _state.value.isRunning) {
                val snap = session.apiClient.fetchConnections()
                val mem = session.apiClient.fetchMemoryBytes()
                if (snap != null) {
                    var proxyB = 0L
                    var directB = 0L
                    var blocked = 0
                    for (c in snap.connections) {
                        historyMap[c.id] = c
                    }
                    while (historyMap.size > 200) {
                        val firstKey = historyMap.keys.firstOrNull() ?: break
                        historyMap.remove(firstKey)
                    }
                    for (c in historyMap.values) {
                        val bytes = c.downloadBytes + c.uploadBytes
                        when {
                            c.isReject -> blocked++
                            c.isDirect -> directB += bytes
                            else -> proxyB += bytes
                        }
                    }
                    _state.update { cur ->
                        cur.copy(
                            totalDownloadBytes = snap.downloadTotal,
                            totalUploadBytes = snap.uploadTotal,
                            proxyBytes = proxyB,
                            directBytes = directB,
                            blockedCount = blocked,
                            connections = snap.connections.sortedByDescending { it.downloadBytes + it.uploadBytes },
                            recentHistory = historyMap.values.toList().reversed(),
                            coreMemoryBytes = mem ?: cur.coreMemoryBytes,
                        )
                    }
                }
                delay(1500L)
            }
        }
    }

    private fun stopObservers() {
        runCatching { trafficSocket?.close(1000, "stopped") }
        trafficSocket = null
        pollJob?.cancel()
        pollJob = null
    }
}
