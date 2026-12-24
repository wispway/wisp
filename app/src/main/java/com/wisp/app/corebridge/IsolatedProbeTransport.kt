package com.wisp.app.corebridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeSessionControl
import com.wisp.app.data.Redactor
import com.wisp.app.data.ProbeTransport
import com.wisp.app.service.ProbeHostService
import com.wisp.app.service.ProbeIpc
import com.wisp.core.compile.ProbeCompiler
import com.wisp.core.compile.ProbeOutboundSpec
import com.wisp.core.compile.ProbeSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transport for cross-profile manual probes through the isolated `:probe` process.
 * Holds up to 4 loopback SOCKS slots; configuring a new catalog signature reloads only that
 * isolated box and never touches the running VPN or the app's selections.
 */
class IsolatedProbeTransport(
    private val context: Context,
    private val scope: CoroutineScope,
) : ProbeTransport, ProbeSessionControl {
    private val appContext = context.applicationContext
    private val slots = Channel<Int>(ProbeSpec.SLOT_COUNT).also { ch ->
        repeat(ProbeSpec.SLOT_COUNT) { ch.trySend(it) }
    }
    private val slotPorts: IntArray = allocateDistinctPorts(ProbeSpec.SLOT_COUNT)
    private val socksPassword = UUID.randomUUID().toString().replace("-", "")

    private val configureMutex = Mutex()
    private val stateLock = Any()
    private var binding: ProbeBinding? = null
    private var configuredSignature: String? = null
    private val requestSeq = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()

    private val replyHandler = Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == ProbeIpc.MSG_REPLY) {
            pending.remove(msg.arg1)?.complete(msg.data)
            true
        } else false
    }
    private val replyMessenger = Messenger(replyHandler)

    // Each bind owns its callbacks: a late disconnect must not invalidate a subsequent run.
    private inner class ProbeBinding : ServiceConnection {
        val ready = CompletableDeferred<Messenger>()
        var messenger: Messenger? = null

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) return unbindInternal(this)
            synchronized(stateLock) {
                if (binding !== this) return
                val remote = Messenger(service)
                messenger = remote
                ready.complete(remote)
            }
        }

        // Android retains an auto-create binding even when the remote process dies.
        override fun onServiceDisconnected(name: ComponentName?) = unbindInternal(this)
        override fun onBindingDied(name: ComponentName?) = unbindInternal(this)
        override fun onNullBinding(name: ComponentName?) = unbindInternal(this)
    }

    override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T {
        val slot = slots.receive()
        try {
            val messenger = synchronized(stateLock) {
                binding?.messenger?.takeIf { configuredSignature != null }
            } ?: throw IllegalStateException("独立探测服务已断开")
            val ok = request(
                messenger = messenger,
                what = ProbeIpc.MSG_SELECT,
                timeoutMs = SELECT_TIMEOUT_MS,
            ) {
                putInt(ProbeIpc.KEY_SLOT, slot)
                putString(ProbeIpc.KEY_TAG, nodeId)
            }
            val error = ok.getString(ProbeIpc.KEY_ERROR)?.let { Redactor.sanitize(it).take(120) }
            if (!ok.getBoolean(ProbeIpc.KEY_OK, false) || error != null) {
                throw IllegalStateException(error ?: "探测出站选择失败")
            }
            return block(ProbeEndpoint(slotPorts[slot], ProbeSpec.USERNAME, socksPassword))
        } finally {
            slots.trySend(slot)
        }
    }

    override suspend fun configure(outbounds: List<ProbeOutboundSpec>, signature: String) {
        configureMutex.withLock {
            val messenger = ensureBound()
            synchronized(stateLock) { if (configuredSignature == signature) return@withLock }
            val configJson = ProbeCompiler.compile(
                outbounds = outbounds,
                slotPorts = slotPorts.toList(),
                secret = socksPassword,
            )
            val reply = request(
                messenger = messenger,
                what = ProbeIpc.MSG_CONFIGURE,
                timeoutMs = CONFIGURE_TIMEOUT_MS,
            ) {
                putString(ProbeIpc.KEY_CONFIG, configJson)
            }
            if (!reply.getBoolean(ProbeIpc.KEY_OK, false)) {
                val detail = reply.getString(ProbeIpc.KEY_ERROR)?.let { Redactor.sanitize(it).take(120) }
                throw IllegalStateException(detail ?: "独立探测内核启动失败")
            }
            synchronized(stateLock) {
                check(binding?.messenger === messenger) { "独立探测服务已断开" }
                configuredSignature = signature
            }
        }
    }

    override suspend fun reset() {
        configureMutex.withLock {
            val messenger = synchronized(stateLock) {
                configuredSignature = null
                binding?.messenger
            }
            if (messenger != null) {
                runCatching { request(messenger, ProbeIpc.MSG_RESET, RESET_TIMEOUT_MS) {} }
            }
        }
    }

    override suspend fun release() {
        try {
            reset()
        } finally {
            unbindInternal()
        }
    }

    /** Tears down the probe service and lets the OS reclaim its process memory. */
    fun closeNow() {
        synchronized(stateLock) { configuredSignature = null }
        scope.launch(Dispatchers.IO) {
            val messenger = synchronized(stateLock) { binding?.messenger }
            if (messenger != null) {
                runCatching { messenger.send(Message.obtain(null, ProbeIpc.MSG_SHUTDOWN)) }
            }
            unbindInternal()
        }
    }

    private suspend fun ensureBound(): Messenger {
        val signal = synchronized(stateLock) {
            val active = binding ?: ProbeBinding().also { connection ->
                val intent = Intent(appContext, ProbeHostService::class.java)
                val started = runCatching {
                    appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                if (!started) {
                    runCatching { appContext.unbindService(connection) }
                    throw IllegalStateException("无法绑定独立探测服务")
                }
                binding = connection
            }
            active.ready
        }
        return withTimeoutOrNull(BIND_TIMEOUT_MS) { signal.await() }
            ?: throw IllegalStateException("独立探测服务连接超时")
    }

    private suspend fun request(
        messenger: Messenger,
        what: Int,
        timeoutMs: Long,
        fill: Bundle.() -> Unit,
    ): Bundle {
        val id = requestSeq.getAndIncrement()
        val deferred = CompletableDeferred<Bundle>()
        val bundle = Bundle().apply(fill)
        val message = Message.obtain(null, what).apply {
            arg1 = id
            data = bundle
            replyTo = replyMessenger
        }
        try {
            synchronized(stateLock) {
                check(binding?.messenger === messenger) { "独立探测服务已断开" }
                pending[id] = deferred
            }
            messenger.send(message)
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: throw IllegalStateException("独立探测请求超时")
        } finally {
            pending.remove(id)
        }
    }

    private fun unbindInternal(expected: ProbeBinding? = null) {
        val connection = synchronized(stateLock) {
            val active = binding ?: return
            if (expected != null && expected !== active) return
            binding = null
            configuredSignature = null
            val error = IllegalStateException("独立探测会话已结束")
            active.ready.completeExceptionally(error)
            for (id in pending.keys.toList()) pending.remove(id)?.completeExceptionally(error)
            active
        }
        runCatching { appContext.unbindService(connection) }
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val CONFIGURE_TIMEOUT_MS = 25_000L
        private const val SELECT_TIMEOUT_MS = 8_000L
        private const val RESET_TIMEOUT_MS = 4_000L

        private fun allocateDistinctPorts(count: Int): IntArray {
            val sockets = mutableListOf<ServerSocket>()
            val ports = LinkedHashSet<Int>()
            try {
                while (ports.size < count) {
                    val ss = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                    val p = ss.localPort
                    if (p in ProbeSpec.BASE_PORT until (ProbeSpec.BASE_PORT + ProbeSpec.SLOT_COUNT) || !ports.add(p)) {
                        runCatching { ss.close() }
                    } else {
                        sockets += ss
                    }
                }
            } finally {
                sockets.forEach { runCatching { it.close() } }
            }
            return ports.toIntArray()
        }
    }
}
