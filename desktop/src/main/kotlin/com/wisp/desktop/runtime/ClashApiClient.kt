package com.wisp.desktop.runtime

import com.wisp.core.model.WispJson
import com.wisp.desktop.data.DesktopHttp
import com.wisp.desktop.data.LiveConnection
import com.wisp.desktop.data.TrafficSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit

@Serializable
private data class ClashTrafficPayload(
    val up: Long = 0L,
    val down: Long = 0L,
)

@Serializable
private data class ClashMemoryPayload(
    val inuse: Long = 0L,
)

@Serializable
private data class ClashConnectionsResp(
    val downloadTotal: Long = 0L,
    val uploadTotal: Long = 0L,
    val connections: List<ClashConnectionItem> = emptyList(),
)

@Serializable
private data class ClashConnectionItem(
    val id: String = "",
    val metadata: ClashConnMeta = ClashConnMeta(),
    val upload: Long = 0L,
    val download: Long = 0L,
    val start: String = "",
    val chains: List<String> = emptyList(),
    val rule: String = "",
    val rulePayload: String = "",
)

@Serializable
private data class ClashConnMeta(
    val network: String = "",
    val host: String = "",
    val destinationIP: String = "",
    val destinationPort: String = "",
    val processPath: String = "",
)

@Serializable
private data class ClashSelectBody(val name: String)

@Serializable
private data class ClashDelayResp(val delay: Int = 0)

data class ConnectionsSnapshot(
    val downloadTotal: Long,
    val uploadTotal: Long,
    val connections: List<LiveConnection>,
)

/**
 * Loopback Clash API client communicating with the managed `sing-box.exe` process.
 * Always passes bearer credentials via `Authorization` header (never query string).
 */
class ClashApiClient(
    private val hostPort: String,
    private val secret: String,
) {
    private val baseUrl = "http://$hostPort"
    private val wsBaseUrl = "ws://$hostPort"
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    private fun reqBuilder(url: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $secret")

    suspend fun fetchVersion(): String? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(reqBuilder("$baseUrl/version").get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val text = resp.body?.let { DesktopHttp.readLimitedText(it, 64 * 1024) } ?: return@runCatching null
                val obj = json.parseToJsonElement(text) as? JsonObject
                obj?.get("version")?.jsonPrimitive?.content
            }
        }.getOrNull()
    }

    fun openTrafficStream(onSample: (TrafficSample) -> Unit, onClosed: () -> Unit = {}): WebSocket {
        val req = reqBuilder("$wsBaseUrl/traffic").build()
        return wsClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val sample = runCatching { json.decodeFromString(ClashTrafficPayload.serializer(), text) }.getOrNull()
                        ?: return
                    onSample(TrafficSample(downBps = sample.down.coerceAtLeast(0L), upBps = sample.up.coerceAtLeast(0L)))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onClosed()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onClosed()
                }
            },
        )
    }

    suspend fun fetchConnections(): ConnectionsSnapshot? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(reqBuilder("$baseUrl/connections").get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val text = resp.body?.let { DesktopHttp.readLimitedText(it, 4L * 1024L * 1024L) } ?: return@runCatching null
                val parsed = json.decodeFromString(ClashConnectionsResp.serializer(), text)
                val items = parsed.connections.map { c ->
                    val procName = c.metadata.processPath
                        .replace('\\', '/')
                        .substringAfterLast('/')
                        .ifBlank { "System" }
                    val host = c.metadata.host.ifBlank { c.metadata.destinationIP }
                    val startMs = runCatching { Instant.parse(c.start).toEpochMilli() }.getOrDefault(System.currentTimeMillis())
                    LiveConnection(
                        id = c.id,
                        process = procName,
                        host = host,
                        port = c.metadata.destinationPort,
                        network = c.metadata.network.uppercase().ifBlank { "TCP" },
                        rule = c.rule,
                        rulePayload = c.rulePayload,
                        chains = c.chains,
                        downloadBytes = c.download,
                        uploadBytes = c.upload,
                        startEpochMs = startMs,
                        destinationIp = c.metadata.destinationIP,
                    )
                }
                ConnectionsSnapshot(parsed.downloadTotal, parsed.uploadTotal, items)
            }
        }.getOrNull()
    }

    suspend fun closeConnection(id: String): Boolean = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(id, Charsets.UTF_8.name())
        runCatching {
            client.newCall(reqBuilder("$baseUrl/connections/$enc").delete().build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun closeAllConnections(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(reqBuilder("$baseUrl/connections").delete().build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchMemoryBytes(): Long? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(reqBuilder("$baseUrl/memory").get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val text = resp.body?.let { DesktopHttp.readLimitedText(it, 64 * 1024) } ?: return@runCatching null
                json.decodeFromString(ClashMemoryPayload.serializer(), text).inuse
            }
        }.getOrNull()
    }

    suspend fun selectGroupProxy(groupTag: String, targetTag: String): Boolean = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(groupTag, Charsets.UTF_8.name()).replace("+", "%20")
        val body = WispJson.compact.encodeToString(ClashSelectBody.serializer(), ClashSelectBody(targetTag))
        runCatching {
            client.newCall(reqBuilder("$baseUrl/proxies/$enc").put(body.toRequestBody(jsonMedia)).build()).execute().use {
                it.isSuccessful
            }
        }.getOrDefault(false)
    }

    suspend fun testProxyDelay(
        tag: String,
        url: String = "https://www.gstatic.com/generate_204",
        timeoutMs: Int = 4500,
    ): Int? = withContext(Dispatchers.IO) {
        val encTag = URLEncoder.encode(tag, Charsets.UTF_8.name()).replace("+", "%20")
        val encUrl = URLEncoder.encode(url, Charsets.UTF_8.name())
        runCatching {
            client.newCall(reqBuilder("$baseUrl/proxies/$encTag/delay?url=$encUrl&timeout=$timeoutMs").get().build())
                .execute()
                .use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val text = resp.body?.let { DesktopHttp.readLimitedText(it, 64 * 1024) } ?: return@runCatching null
                    json.decodeFromString(ClashDelayResp.serializer(), text).delay.takeIf { it > 0 }
                }
        }.getOrNull()
    }

    fun close() {
        wsClient.dispatcher.executorService.shutdown()
        client.dispatcher.executorService.shutdown()
    }
}
