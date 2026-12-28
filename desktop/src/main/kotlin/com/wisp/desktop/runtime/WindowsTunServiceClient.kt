package com.wisp.desktop.runtime

import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import com.wisp.core.model.WispJson
import com.wisp.desktop.data.DesktopPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
data class TunServiceStatus(
    val running: Boolean = false,
    val pid: Int = 0,
    val clashApiAddr: String = "",
    val version: String = "",
)

@Serializable
private data class TunServiceStartReq(
    val configJson: String,
    val ruleSetFiles: Map<String, String> = emptyMap(),
    val clashApiAddr: String,
)

@Serializable
data class TunServiceLogsResp(
    val nextSeq: Long = 0L,
    val lines: List<String> = emptyList(),
)

/**
 * Client for Wisp's optional privileged Windows TUN Service (`wisp-service.exe`).
 * When installed once via UAC, standard-user Wisp Desktop sessions can toggle TUN mode
 * smoothly without triggering UAC prompts or restarting the app.
 */
class WindowsTunServiceClient(
    private val paths: DesktopPaths,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val tokenFile: File = defaultTokenFile(),
) {
    private interface Shell32Exec : StdCallLibrary {
        fun ShellExecuteW(
            hwnd: Pointer?,
            lpOperation: String,
            lpFile: String,
            lpParameters: String?,
            lpDirectory: String?,
            nShowCmd: Int,
        ): Pointer?
    }

    private val shell32: Shell32Exec by lazy {
        com.sun.jna.Native.load("shell32", Shell32Exec::class.java, W32APIOptions.UNICODE_OPTIONS)
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun findServiceBinary(): File? = System.getProperty("compose.application.resources.dir")
        ?.takeIf { it.isNotBlank() }?.let { File(it, "wisp-service.exe") }?.takeIf { it.isFile }

    private data class Channel(val token: String, val client: OkHttpClient)
    private var cached: Pair<String, Channel>? = null

    // Read both halves atomically. Never send an installation token or a profile
    // to an unauthenticated listener, even if it has acquired the service port.
    @Synchronized
    private fun channel(): Channel? = runCatching {
        if (!tokenFile.isFile) return null
        val raw = tokenFile.readText().trim()
        cached?.takeIf { it.first == raw }?.let { return it.second }
        val token = raw.substringBefore('\n').trim()
        require(token.length >= 32)
        require(Regex("https://127[.]0[.]0[.]1:[0-9]{1,5}").matches(baseUrl))
        val der = Base64.getDecoder().decode(raw.substringAfter('\n', ""))
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("service", cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(store)
        }.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = http.newBuilder().sslSocketFactory(tls.socketFactory, trust).build()
        Channel(token, client).also { cached = raw to it }
    }.getOrNull()

    suspend fun status(): TunServiceStatus? = withContext(Dispatchers.IO) {
        val (token, client) = channel() ?: return@withContext null
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/status")
                .header("X-Wisp-Service-Token", token)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val txt = resp.body?.string().orEmpty()
                WispJson.json.decodeFromString(TunServiceStatus.serializer(), txt)
            }
        }.getOrNull()
    }

    suspend fun isReady(): Boolean = status() != null

    suspend fun startCore(
        configJson: String,
        ruleSetFiles: Map<String, ByteArray>,
        clashApiAddr: String,
    ): Result<TunServiceStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val (token, client) = channel() ?: error("未找到 TUN 服务授权令牌，请重新安装 TUN 服务")
            val encoded = ruleSetFiles.mapValues { (_, bytes) -> Base64.getEncoder().encodeToString(bytes) }
            val body = WispJson.compact.encodeToString(
                TunServiceStartReq.serializer(),
                TunServiceStartReq(configJson = configJson, ruleSetFiles = encoded, clashApiAddr = clashApiAddr),
            )
            val req = Request.Builder()
                .url("$baseUrl/start")
                .header("X-Wisp-Service-Token", token)
                .post(body.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("TUN 服务启动内核失败（HTTP ${resp.code}）")
                WispJson.json.decodeFromString(TunServiceStatus.serializer(), txt)
            }
        }
    }

    suspend fun stopCore(expectedController: String? = null): Boolean = withContext(Dispatchers.IO) {
        val (token, client) = channel() ?: return@withContext false
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/stop")
                .apply { if (expectedController != null) header("X-Wisp-Expected-Controller", expectedController) }
                .header("X-Wisp-Service-Token", token)
                .post("{}".toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchLogs(since: Long): TunServiceLogsResp? = withContext(Dispatchers.IO) {
        val (token, client) = channel() ?: return@withContext null
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/logs?since=$since")
                .header("X-Wisp-Service-Token", token)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val txt = resp.body?.string().orEmpty()
                WispJson.json.decodeFromString(TunServiceLogsResp.serializer(), txt)
            }
        }.getOrNull()
    }

    suspend fun installService(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!Platform.isWindows()) error("仅支持 Windows 平台")
            val helper = findServiceBinary() ?: error("未找到 wisp-service.exe 组件")
            val sb = File(helper.parentFile, "sing-box.exe").takeIf { it.isFile } ?: error("未找到 sing-box.exe 内核文件")
            val sid = currentWindowsUserSid() ?: error("无法读取当前 Windows 用户 SID")
            val params = buildString {
                append("install -singbox ")
                append('"').append(sb.absolutePath).append('"')
                append(" -user-sid ")
                append(sid)
            }
            val result = shell32.ShellExecuteW(
                null,
                "runas",
                helper.absolutePath,
                params,
                helper.parentFile?.absolutePath,
                WinUser.SW_HIDE,
            )
            val code = Pointer.nativeValue(result)
            if (code <= 32L) error("已取消或未能获取管理员授权")
            repeat(24) {
                delay(350L)
                if (isReady()) return@runCatching
            }
            error("TUN 服务安装超时，请重试")
        }
    }

    suspend fun uninstallService(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!Platform.isWindows()) error("仅支持 Windows 平台")
            val helper = findServiceBinary() ?: error("未找到 wisp-service.exe 组件")
            val result = shell32.ShellExecuteW(
                null,
                "runas",
                helper.absolutePath,
                "uninstall",
                helper.parentFile?.absolutePath,
                WinUser.SW_HIDE,
            )
            val code = Pointer.nativeValue(result)
            if (code <= 32L) error("已取消或未能获取管理员授权")
            repeat(20) {
                delay(300L)
                if (!isReady()) return@runCatching
            }
            error("卸载 TUN 服务超时")
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://127.0.0.1:47891"

        fun defaultTokenFile(): File {
            val pd = System.getenv("ProgramFiles")?.takeIf { it.isNotBlank() } ?: "C:\\Program Files"
            return File(File(pd, "WispTunService"), "auth.token")
        }

        internal fun currentWindowsUserSid(): String? {
            if (!Platform.isWindows()) return null
            return runCatching {
                val handle = WinNT.HANDLEByReference()
                val kernel = Kernel32.INSTANCE
                if (!Advapi32.INSTANCE.OpenProcessToken(kernel.GetCurrentProcess(), WinNT.TOKEN_QUERY, handle)) return null
                try {
                    Advapi32Util.getTokenAccount(handle.value).sidString
                } finally {
                    kernel.CloseHandle(handle.value)
                }
            }.getOrNull()?.takeIf { it.startsWith("S-1-5-21-") }
        }
    }
}
