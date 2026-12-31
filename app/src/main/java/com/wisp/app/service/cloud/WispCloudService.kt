package com.wisp.app.service.cloud

import android.os.Build
import com.wisp.app.BuildConfig
import com.wisp.app.data.NetworkScene
import com.wisp.app.data.NetworkSceneState
import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeTransport
import com.wisp.app.data.ProxyRemoteDns
import com.wisp.app.data.SceneTrigger
import com.wisp.app.data.Socks5TunnelSocketFactory
import com.wisp.app.data.SyncUiStatus
import com.wisp.app.data.WispAccountSession
import com.wisp.app.data.WispAccountState
import com.wisp.app.data.WispAccountStore
import com.wisp.app.data.WispDeviceSession
import com.wisp.app.data.WispHttp
import com.wisp.app.data.readLimitedText
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.sync.CloudVaultCrypto
import com.wisp.core.sync.EncryptedVaultBlob
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncRuleSetDef
import com.wisp.core.sync.SyncSceneRecord
import com.wisp.core.sync.VaultMergeEngine
import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.sync.importVaultProfiles
import com.wisp.core.util.AvatarPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Cloud service endpoint configuration.
 * Account settings can override the built-in endpoint with a self-hosted server.
 */
data class WispCloudConfig(
    val officialBaseUrl: String? = DEFAULT_OFFICIAL_BASE_URL,
) {
    companion object {
        const val DEFAULT_OFFICIAL_BASE_URL = "https://wisp.papicure.de"
    }
}

@Serializable
data class CloudAnnouncement(
    val id: String = "",
    val title: String = "",
    val body: String = "",
    val level: String = "info",
    val active: Boolean = true,
    val updatedAt: String = "",
) {
    fun dismissKey(endpoint: String): String = com.wisp.core.util.Hashing.sha256Hex("$endpoint\u0000$id\u0000$updatedAt".toByteArray())
}

@Serializable
data class CloudPolicyBundleMeta(
    val version: String = "",
    val sha256: String = "",
    val downloadUrl: String = "",
    val notes: String = "",
)

@Serializable
private data class AnnouncementsResponseBody(
    val announcements: List<CloudAnnouncement> = emptyList(),
)

sealed interface CloudResult<out T> {
    data class Success<T>(val data: T) : CloudResult<T>
    data class Unavailable(val message: String) : CloudResult<Nothing>
    data class Error(val message: String) : CloudResult<Nothing>
}

data class SyncOutcome(
    val revision: Long,
    val remoteChangesApplied: Int,
    val localChangesPushed: Int,
    val vaultUploaded: Boolean,
)

@Serializable
data class CloudAuthProvider(
    val id: String = "",
    val label: String = "",
    val authUrl: String = "",
)

@Serializable
data class CloudAuthConfig(
    val requireInvite: Boolean,
    val providers: List<CloudAuthProvider> = emptyList(),
) {
    val browserProviders: List<CloudAuthProvider>
        get() = providers.mapNotNull { provider ->
            if (provider.label.isBlank()) return@mapNotNull null
            val url = com.wisp.core.util.NetUtil.providerBrowserUrl(provider.authUrl) ?: return@mapNotNull null
            provider.copy(authUrl = url)
        }
}

@Serializable
data class SyncSnapshotItem(
    val id: Long = 0L,
    val revision: Long = 0L,
    val schemaVersion: Int = 2,
    val deviceId: String = "",
    val createdAtMs: Long = 0L,
    val hasVault: Boolean = false,
)

@Serializable
private data class AuthRequestBody(
    val username: String? = null,
    val password: String,
    val email: String? = null,
    val inviteCode: String? = null,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android",
    val appVersion: String = BuildConfig.VERSION_NAME,
)

@Serializable
private data class RefreshRequestBody(
    val refreshToken: String,
)

@Serializable
private data class OAuthExchangeRequestBody(
    val code: String,
    val codeVerifier: String,
    val redirectUri: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android",
    val appVersion: String = BuildConfig.VERSION_NAME,
)

@Serializable
private data class LogoutRequestBody(
    val refreshToken: String? = null,
)

@Serializable
private data class ChangePasswordRequestBody(
    val currentPassword: String,
    val newPassword: String,
)

@Serializable
private data class AuthResponseBody(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val avatarUrl: String? = null,
    val role: String = "user",
    val token: String = "",
    val refreshToken: String? = null,
    val createdAtMs: Long = 0L,
    val devices: List<WispDeviceSession> = emptyList(),
    val hasPassword: Boolean = true,
    val oauthProviders: List<String> = emptyList(),
)

@Serializable
private data class AccountMeResponseBody(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val avatarUrl: String? = null,
    val role: String? = null,
    val hasPassword: Boolean? = null,
    val oauthProviders: List<String>? = null,
)

@Serializable
private data class DevicesResponseBody(
    val devices: List<WispDeviceSession> = emptyList(),
)

@Serializable
private data class SyncStateEnvelope(
    val payload: SyncPayload,
    val vault: EncryptedVaultBlob? = null,
)

@Serializable
private data class SyncPushRequestBody(
    val payload: SyncPayload,
    val vault: EncryptedVaultBlob? = null,
    val expectedRevision: Long? = null,
)

@Serializable
private data class SyncPushResponse(
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
)

@Serializable
private data class SyncConflictBody(
    val message: String? = null,
    val state: SyncStateEnvelope? = null,
)

@Serializable
private data class SnapshotsResponseBody(
    val snapshots: List<SyncSnapshotItem> = emptyList(),
)

@Serializable
private data class RollbackResponseBody(
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val state: SyncStateEnvelope? = null,
)

@Serializable
private data class CloudErrorBody(
    val message: String? = null,
    val error: String? = null,
)

/**
 * Pluggable Wisp Account & cross-platform Cloud Sync service:
 * - Local-first: never invoked automatically while signed out; never blocks local VPN features.
 * - Supports self-hosted Docker Compose servers (HTTPS or loopback HTTP) with Email + Password + Invite Code,
 *   rotating Refresh Tokens, 409 Conflict optimistic-lock re-merge, and rolling snapshots.
 * - Routes requests through the active proxy node over loopback SOCKS5 when VPN is connected
 *   (with automatic direct fallback), bypassing Android's VPN self-exclusion.
 */
class WispCloudService(
    private val accountStore: WispAccountStore,
    private val policyStore: PolicyStore,
    private val sceneStore: NetworkSceneStore,
    private val config: WispCloudConfig = WispCloudConfig(),
    private val probeTransport: ProbeTransport? = null,
    private val activeProxyNodeId: () -> String? = { null },
    private val vaultExportProvider: suspend () -> String? = { null },
    private val vaultImportHandler: suspend (List<VaultProfileEntry>) -> Int = { 0 },
    private val onLocalPolicySynced: suspend () -> Unit = {},
    private val favoriteSnapshotProvider: (suspend () -> com.wisp.app.data.NodeFavoriteSnapshot)? = null,
    private val applyFavoriteKeys: (suspend (Set<String>) -> Boolean)? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val deviceNameProvider: () -> String = { defaultDeviceName() },
) {
    private val profileMutex = Mutex()
    private val syncMutex = Mutex()
    private val refreshMutex = Mutex()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val directClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun effectiveBaseUrl(): String? = effectiveBaseUrl(accountStore.current())

    internal fun effectiveBaseUrl(state: WispAccountState): String? =
        WispAccountStore.normalizeBaseUrl(state.customServerUrl)
            ?: WispAccountStore.normalizeBaseUrl(config.officialBaseUrl)

    val isServiceConfigured: Boolean get() = effectiveBaseUrl() != null

    /** Queries the server's live registration policy (`GET /v1/auth/config`). */
    suspend fun fetchAuthConfig(): CloudAuthConfig? = withContext(Dispatchers.IO) {
        val baseUrl = effectiveBaseUrl(accountStore.current()) ?: return@withContext null
        when (val res = executeRequest("GET", "$baseUrl/v1/auth/config", bodyJson = null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(CloudAuthConfig.serializer(), res.body)
            }.getOrNull()
            is HttpOutcome.Failure -> null
        }
    }

    suspend fun fetchAnnouncements(endpoint: String? = effectiveBaseUrl()): List<CloudAnnouncement> = withContext(Dispatchers.IO) {
        val baseUrl = endpoint?.takeIf { it == effectiveBaseUrl() } ?: return@withContext emptyList()
        when (val res = executeRequest("GET", "$baseUrl/v1/announcements", bodyJson = null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(AnnouncementsResponseBody.serializer(), res.body)
                    .announcements
                    .filter { it.active && it.id.isNotBlank() && it.title.isNotBlank() }
            }.getOrDefault(emptyList())
            is HttpOutcome.Failure -> emptyList()
        }
    }

    suspend fun fetchPolicyBundleMeta(): CloudPolicyBundleMeta? = withContext(Dispatchers.IO) {
        val baseUrl = effectiveBaseUrl(accountStore.current()) ?: return@withContext null
        when (val res = executeRequest("GET", "$baseUrl/v1/policy-data/latest", bodyJson = null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(CloudPolicyBundleMeta.serializer(), res.body)
            }.getOrNull()?.takeIf { it.version.isNotBlank() && it.downloadUrl.startsWith("https://") }
            is HttpOutcome.Failure -> null
        }
    }

    suspend fun register(
        username: String,
        password: String,
        email: String? = null,
        inviteCode: String? = null,
    ): CloudResult<WispAccountSession> = authenticate(
        path = "/v1/auth/register",
        identifier = username,
        password = password,
        email = email?.trim()?.takeIf { it.isNotEmpty() },
        inviteCode = inviteCode?.trim()?.uppercase()?.takeIf { it.isNotEmpty() },
        isRegister = true,
    )

    suspend fun login(
        identifier: String,
        password: String,
    ): CloudResult<WispAccountSession> = authenticate(
        path = "/v1/auth/login",
        identifier = identifier,
        password = password,
        email = null,
        inviteCode = null,
        isRegister = false,
    )

    suspend fun exchangeOAuthCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        expectedEpoch: Long,
    ): CloudResult<WispAccountSession> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        if (state.sessionEpoch != expectedEpoch) return@withContext CloudResult.Error("账号或服务器已变更，请重新登录")
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("云端服务筹备中，开放或配置自建服务器后即可登录")
        val deviceId = state.deviceId.ifBlank { "and_local" }
        val bodyJson = WispJson.json.encodeToString(
            OAuthExchangeRequestBody.serializer(),
            OAuthExchangeRequestBody(
                code = code.trim(),
                codeVerifier = codeVerifier.trim(),
                redirectUri = redirectUri.trim(),
                deviceId = deviceId,
                deviceName = deviceNameProvider(),
                platform = "android",
            ),
        )
        when (val res = executeRequest("POST", "$baseUrl/v1/auth/oauth/exchange", bodyJson, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching {
                    WispJson.json.decodeFromString(AuthResponseBody.serializer(), res.body)
                }.getOrNull()
                if (parsed == null || parsed.accountId.isBlank() || parsed.token.isBlank()) {
                    return@withContext CloudResult.Error("服务器返回数据无效")
                }
                val devices = parsed.devices.ifEmpty {
                    listOf(
                        WispDeviceSession(
                            deviceId = deviceId,
                            name = deviceNameProvider(),
                            platform = "android",
                            lastSeenAtMs = clock(),
                            current = true,
                        ),
                    )
                }.map { it.copy(current = it.deviceId == deviceId) }
                val session = WispAccountSession(
                    accountId = parsed.accountId,
                    username = parsed.username.ifBlank { parsed.email?.substringBefore("@").orEmpty().ifBlank { "Wisp" } },
                    email = parsed.email,
                    avatarUrl = AvatarPolicy.trustedUrl(parsed.avatarUrl),
                    role = parsed.role.ifBlank { "user" },
                    createdAtMs = parsed.createdAtMs.takeIf { it > 0L } ?: clock(),
                    syncEnabled = true,
                    vaultEnabled = false,
                    devices = devices,
                    hasPassword = parsed.hasPassword,
                    oauthProviders = parsed.oauthProviders.filter { it.isNotBlank() }.distinct(),
                )
                if (!accountStore.saveSession(session, parsed.token, parsed.refreshToken, state)) {
                    return@withContext CloudResult.Error("本机保存登录状态失败")
                }
                CloudResult.Success(session)
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    private suspend fun authenticate(
        path: String,
        identifier: String,
        password: String,
        email: String?,
        inviteCode: String?,
        isRegister: Boolean,
    ): CloudResult<WispAccountSession> = withContext(Dispatchers.IO) {
        val cleanId = identifier.trim()
        val cleanEmail = email?.trim()?.takeIf { it.isNotEmpty() }
            ?: cleanId.takeIf { it.contains("@") }
        val cleanUser = cleanId.takeIf { it.isNotEmpty() && (email != null || !it.contains("@")) }

        if (isRegister) {
            if (cleanEmail != null && !isLikelyEmail(cleanEmail)) {
                return@withContext CloudResult.Error("请输入有效邮箱地址")
            }
            if (cleanUser != null && !validUsername(cleanUser)) {
                return@withContext CloudResult.Error("用户名需为 3 至 32 位字符")
            }
            if (cleanEmail == null && cleanUser == null) {
                return@withContext CloudResult.Error("请输入邮箱或用户名")
            }
        } else {
            if (cleanId.isEmpty()) {
                return@withContext CloudResult.Error("请输入有效邮箱或用户名")
            }
        }
        if (password.isEmpty() || (isRegister && !validNewPassword(password))) {
            return@withContext CloudResult.Error(if (isRegister) "密码长度需为 8 至 128 字节" else "请输入密码")
        }
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("云端服务筹备中，开放或配置自建服务器后即可登录")

        val deviceId = state.deviceId.ifBlank { "and_local" }
        val bodyJson = WispJson.json.encodeToString(
            AuthRequestBody.serializer(),
            AuthRequestBody(
                username = cleanUser,
                password = password,
                email = cleanEmail,
                inviteCode = inviteCode,
                deviceId = deviceId,
                deviceName = deviceNameProvider(),
                platform = "android",
            ),
        )
        when (val res = executeRequest("POST", "$baseUrl$path", bodyJson, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching {
                    WispJson.json.decodeFromString(AuthResponseBody.serializer(), res.body)
                }.getOrNull()
                if (parsed == null || parsed.accountId.isBlank() || parsed.token.isBlank()) {
                    return@withContext CloudResult.Error("服务器返回数据无效")
                }
                val fallbackName = cleanUser ?: cleanEmail?.substringBefore("@").orEmpty().ifBlank { "Wisp" }
                val devices = parsed.devices.ifEmpty {
                    listOf(
                        WispDeviceSession(
                            deviceId = deviceId,
                            name = deviceNameProvider(),
                            platform = "android",
                            lastSeenAtMs = clock(),
                            current = true,
                        ),
                    )
                }.map { it.copy(current = it.deviceId == deviceId) }
                val session = WispAccountSession(
                    accountId = parsed.accountId,
                    username = parsed.username.ifBlank { fallbackName },
                    email = parsed.email ?: cleanEmail,
                    avatarUrl = AvatarPolicy.trustedUrl(parsed.avatarUrl),
                    role = parsed.role.ifBlank { "user" },
                    createdAtMs = parsed.createdAtMs.takeIf { it > 0L } ?: clock(),
                    syncEnabled = true,
                    vaultEnabled = false,
                    devices = devices,
                    hasPassword = parsed.hasPassword,
                    oauthProviders = parsed.oauthProviders.filter { it.isNotBlank() }.distinct(),
                )
                if (!accountStore.saveSession(session, parsed.token, parsed.refreshToken, state)) {
                    return@withContext CloudResult.Error("本机保存登录状态失败")
                }
                CloudResult.Success(session)
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    suspend fun refreshProfile(): CloudResult<Unit> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext CloudResult.Unavailable("云端服务未配置")
        if (!state.isSignedIn) return@withContext CloudResult.Error("未登录")
        profileMutex.withLock {
            when (val res = executeAuthedRequest(state, "GET", "$baseUrl/v1/account/me", bodyJson = null)) {
                is HttpOutcome.Success -> {
                    val parsed = runCatching { WispJson.json.decodeFromString(AccountMeResponseBody.serializer(), res.body) }.getOrNull()
                        ?: return@withContext CloudResult.Error("无法解析账号信息")
                    if (parsed.accountId.isBlank() || parsed.accountId != state.session?.accountId) {
                        return@withContext CloudResult.Error("账号信息不匹配")
                    }
                    val saved = accountStore.updateProfile(
                        username = parsed.username.takeIf { it.isNotBlank() },
                        email = parsed.email?.takeIf { it.isNotBlank() },
                        avatarUrl = parsed.avatarUrl?.let { AvatarPolicy.trustedUrl(it).orEmpty() },
                        role = parsed.role?.takeIf { it == "user" || it == "admin" },
                        hasPassword = parsed.hasPassword,
                        oauthProviders = parsed.oauthProviders?.filter { it.isNotBlank() }?.distinct(),
                        expected = state,
                    )
                    if (!saved) return@withContext CloudResult.Error("无法保存账号信息")
                    CloudResult.Success(Unit)
                }
                is HttpOutcome.Failure -> CloudResult.Error(res.message)
            }
        }
    }

    /** Signs out locally in all cases and notifies remote server best-effort without deleting local data. */
    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
        if (baseUrl != null && state.isSignedIn) {
            val refresh = accountStore.readRefreshToken(state)
            val payload = WispJson.json.encodeToString(
                LogoutRequestBody.serializer(),
                LogoutRequestBody(refreshToken = refresh),
            )
            runCatching { executeAuthedRequest(state, "POST", "$baseUrl/v1/auth/logout", payload) }
        }
        withContext(NonCancellable) { accountStore.signOut(state) }
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): CloudResult<Unit> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val hasPassword = state.session?.hasPassword != false
        if (!validNewPassword(newPassword)) {
            return@withContext CloudResult.Error("新密码长度需为 8 至 128 字节")
        }
        if (hasPassword && currentPassword.isEmpty()) {
            return@withContext CloudResult.Error("请输入当前密码")
        }
        if (hasPassword && currentPassword == newPassword) {
            return@withContext CloudResult.Error("新密码不能与当前密码相同")
        }
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("未配置云端服务器")
        val body = WispJson.json.encodeToString(
            ChangePasswordRequestBody.serializer(),
            ChangePasswordRequestBody(
                currentPassword = if (hasPassword) currentPassword else "",
                newPassword = newPassword,
            ),
        )
        when (val res = executeAuthedRequest(state, "POST", "$baseUrl/v1/auth/change-password", body)) {
            is HttpOutcome.Success -> {
                if (withContext(NonCancellable) { accountStore.markPasswordSet(state) }) {
                    CloudResult.Success(Unit)
                } else {
                    CloudResult.Error("密码已更新，但本机账号信息保存失败，请刷新账号信息")
                }
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    suspend fun refreshDevices(): CloudResult<List<WispDeviceSession>> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("未配置云端服务器")
        val myDeviceId = state.deviceId
        when (val res = executeAuthedRequest(state, "GET", "$baseUrl/v1/account/devices", bodyJson = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching {
                    WispJson.json.decodeFromString(DevicesResponseBody.serializer(), res.body)
                }.getOrNull() ?: return@withContext CloudResult.Error("无法解析设备列表")
                val marked = parsed.devices.map { it.copy(current = it.deviceId == myDeviceId) }
                if (!accountStore.updateDevices(marked, state)) return@withContext CloudResult.Error("本机保存登录状态失败")
                CloudResult.Success(marked)
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    suspend fun revokeDevice(targetDeviceId: String): CloudResult<Unit> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("未配置云端服务器")
        when (val res = executeAuthedRequest(state, "DELETE", "$baseUrl/v1/account/devices/$targetDeviceId", bodyJson = null)) {
            is HttpOutcome.Success -> {
                val remaining = accountStore.current().session?.devices.orEmpty().filterNot { it.deviceId == targetDeviceId }
                if (!accountStore.updateDevices(remaining, state)) return@withContext CloudResult.Error("本机保存登录状态失败")
                CloudResult.Success(Unit)
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    suspend fun listSyncSnapshots(limit: Int = 20): CloudResult<List<SyncSnapshotItem>> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("未配置云端服务器")
        when (val res = executeAuthedRequest(state, "GET", "$baseUrl/v1/sync/snapshots?limit=${limit.coerceIn(1, 50)}", bodyJson = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching {
                    WispJson.json.decodeFromString(SnapshotsResponseBody.serializer(), res.body)
                }.getOrNull() ?: return@withContext CloudResult.Error("无法解析历史快照")
                CloudResult.Success(parsed.snapshots)
            }
            is HttpOutcome.Failure -> CloudResult.Error(res.message)
        }
    }

    suspend fun rollbackSyncSnapshot(targetRevision: Long): CloudResult<SyncOutcome> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val state = accountStore.current()
            val session = state.session ?: return@withContext CloudResult.Error("请先登录 Wisp 账号")
            val baseUrl = effectiveBaseUrl(state)
                ?: return@withContext CloudResult.Unavailable("未配置云端服务器")
            val policy = policyStore.current()
            val scenes = sceneStore.current()
            when (val res = executeAuthedRequest(state, "POST", "$baseUrl/v1/sync/snapshots/$targetRevision/rollback", "{}")) {
                is HttpOutcome.Success -> {
                    val parsed = runCatching {
                        WispJson.json.decodeFromString(RollbackResponseBody.serializer(), res.body)
                    }.getOrNull()
                    val rolledPayload = parsed?.state?.payload
                    if (parsed == null || rolledPayload == null || !rolledPayload.isSupported()) {
                        return@withContext CloudResult.Error("服务器返回数据无效")
                    }
                    val rev = parsed.revision.takeIf { it > 0L } ?: rolledPayload.revision
                    if (rev !in 1 until Long.MAX_VALUE || hasUnknownSceneTrigger(rolledPayload)) {
                        return@withContext CloudResult.Error("服务器返回数据无效")
                    }
                    val syncedAt = parsed.updatedAtMs.takeIf { it > 0L } ?: clock()
                    val saved = accountStore.recordSyncComplete(rev, syncedAt, rolledPayload.copy(revision = rev), session.accountId, state) { commit ->
                        applyMergedPayload(rolledPayload, policyStore, sceneStore, policy, scenes, rollback = true, commit = commit)
                    }
                    if (!saved) return@withContext CloudResult.Error("本地应用快照失败")
                    applyFavoriteKeys?.let { apply ->
                        val rolledFavs = SyncMergeEngine.mergeRecords(rolledPayload.favoriteNodes, emptyList()).first
                            .filter { !it.deleted && it.value == true }
                            .map { it.id }
                            .toSet()
                        runCatching { apply(rolledFavs) }
                    }
                    runCatching { onLocalPolicySynced() }
                    CloudResult.Success(
                        SyncOutcome(
                            revision = rev,
                            remoteChangesApplied = 1,
                            localChangesPushed = 0,
                            vaultUploaded = false,
                        ),
                    )
                }
                is HttpOutcome.Failure -> CloudResult.Error(res.message)
            }
        }
    }

    /**
     * Two-way deterministic sync (Pull -> `:core` LWW/Tombstone Merge -> Local Apply -> Optional E2EE Vault -> Push).
     * Automatically resolves HTTP 409 optimistic-lock conflicts by re-merging against the returned server state once.
     */
    suspend fun syncNow(
        vaultPassphrase: String? = null,
        expected: WispAccountState = accountStore.current(),
        automatic: Boolean = false,
    ): CloudResult<SyncOutcome> = syncMutex.withLock {
        val state = accountStore.current()
        if (state.sessionEpoch != expected.sessionEpoch) return@withLock CloudResult.Error("账号状态已变更")
        if (automatic && state.session?.syncEnabled != true) return@withLock CloudResult.Error("云同步已关闭")
        if (vaultPassphrase != null && (state.session?.vaultEnabled != true || vaultPassphrase.isBlank())) {
            return@withLock CloudResult.Error("请开启加密配置库并输入口令")
        }
        try {
            syncLocked(state, vaultPassphrase)
        } finally {
            if (state.session != null && accountStore.current().syncStatus == SyncUiStatus.SYNCING) {
                withContext(NonCancellable) {
                    accountStore.setSyncStatus(state, state.syncStatus, state.lastError)
                }
            }
        }
    }

    private suspend fun syncLocked(state: WispAccountState, vaultPassphrase: String?): CloudResult<SyncOutcome> = withContext(Dispatchers.IO) {
        val session = state.session ?: return@withContext CloudResult.Error("请先登录 Wisp 账号")
        val baseUrl = effectiveBaseUrl(state)
            ?: return@withContext CloudResult.Unavailable("云端服务筹备中")
        if (accountStore.readAuthToken(state).isNullOrBlank()) {
            return@withContext CloudResult.Error("登录凭据已失效，请重新登录")
        }

        fun sameAccount() = accountStore.current().sessionEpoch == state.sessionEpoch
        suspend fun fail(message: String): CloudResult.Error {
            accountStore.setSyncStatus(state, SyncUiStatus.ERROR, message)
            return CloudResult.Error(message)
        }
        if (!accountStore.setSyncStatus(state, SyncUiStatus.SYNCING)) {
            return@withContext CloudResult.Error("请先登录 Wisp 账号")
        }
        var remoteEnvelope = when (val pull = executeAuthedRequest(state, "GET", "$baseUrl/v1/sync/state", bodyJson = null)) {
            is HttpOutcome.Success -> {
                runCatching {
                    WispJson.json.decodeFromString(SyncStateEnvelope.serializer(), pull.body)
                }.getOrNull() ?: return@withContext fail("服务器返回数据无效")
            }
            is HttpOutcome.Failure -> return@withContext fail(pull.message)
        }
        if (!sameAccount()) return@withContext CloudResult.Error("请先登录 Wisp 账号")
        if (state.lastSyncPayload?.isSupported() == false || hasUnknownSceneTrigger(remoteEnvelope.payload)) {
            return@withContext fail("服务器返回数据无效")
        }

        var vaultBlob: EncryptedVaultBlob? = null
        var mergedVaultProfiles: List<VaultProfileEntry>? = null
        var vaultPrepared = false
        val now = clock()

        for (attempt in 0..1) {
            val policy = policyStore.current()
            val scenes = sceneStore.current()
            val localFavSnap = favoriteSnapshotProvider?.invoke()
            val localPayload = buildLocalPayload(
                policyState = policy,
                sceneState = scenes,
                previous = state.lastSyncPayload,
                deviceId = state.deviceId,
                nowMs = now,
                favoriteSnapshot = localFavSnap,
                favoriteNodes = remoteEnvelope.payload.favoriteNodes,
            )

            val mergedResult = try {
                SyncMergeEngine.merge(localPayload, remoteEnvelope.payload)
            } catch (_: IllegalArgumentException) {
                return@withContext fail("服务器返回数据无效")
            }
            if (!vaultPrepared && session.vaultEnabled && !vaultPassphrase.isNullOrBlank()) {
                val remoteDecrypted = if (remoteEnvelope.vault != null) {
                    CloudVaultCrypto.decrypt(remoteEnvelope.vault!!, vaultPassphrase, session.accountId)
                        ?: return@withContext fail("加密配置库口令不正确")
                } else null
                val remoteVaultPayload = remoteDecrypted?.let {
                    VaultPayload.decodeOrNull(it) ?: return@withContext fail("云端加密配置库格式不受支持")
                }
                val localPlain = try {
                    vaultExportProvider()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@withContext fail("本地保存同步结果失败")
                }
                val localVaultPayload = localPlain?.let { VaultPayload.decodeOrNull(it) }
                if (remoteVaultPayload != null && !localPlain.isNullOrBlank() && localVaultPayload == null) {
                    return@withContext fail("本地加密配置库格式不受支持")
                }
                val uploadPlaintext: String? = when {
                    localVaultPayload != null || remoteVaultPayload != null -> {
                        val merged = VaultMergeEngine.merge(
                            local = localVaultPayload ?: VaultPayload(updatedAtMs = now, profiles = emptyList()),
                            remote = remoteVaultPayload ?: VaultPayload(updatedAtMs = 0L, profiles = emptyList()),
                        )
                        mergedVaultProfiles = merged.profiles
                        WispJson.compact.encodeToString(VaultPayload.serializer(), merged)
                    }
                    !localPlain.isNullOrBlank() -> localPlain
                    else -> null
                }
                if (!uploadPlaintext.isNullOrBlank()) {
                    vaultBlob = runCatching {
                        CloudVaultCrypto.encrypt(
                            plaintext = uploadPlaintext,
                            passphrase = vaultPassphrase,
                            accountId = session.accountId,
                        )
                    }.getOrElse { return@withContext fail("本地保存同步结果失败") }
                }
                vaultPrepared = true
            }

            if (!sameAccount()) return@withContext CloudResult.Error("请先登录 Wisp 账号")
            currentCoroutineContext().ensureActive()
            val pushPayload = mergedResult.merged
            val pushBody = WispJson.json.encodeToString(
                SyncPushRequestBody.serializer(),
                SyncPushRequestBody(
                    payload = pushPayload,
                    vault = vaultBlob ?: remoteEnvelope.vault,
                    expectedRevision = remoteEnvelope.payload.revision,
                ),
            )
            when (val push = executeAuthedRequest(state, "PUT", "$baseUrl/v1/sync/state", pushBody)) {
                is HttpOutcome.Success -> {
                    val resp = runCatching {
                        WispJson.json.decodeFromString(SyncPushResponse.serializer(), push.body)
                    }.getOrNull()
                    if (push.body.isNotBlank() && (resp == null || resp.revision !in 1 until Long.MAX_VALUE)) {
                        return@withContext fail("服务器返回数据无效")
                    }
                    val nextRev = resp?.revision ?: pushPayload.revision
                    val finalPayload = pushPayload.copy(revision = nextRev)
                    val syncedAt = resp?.updatedAtMs?.takeIf { it > 0L } ?: now
                    val applyRemote = mergedResult.remoteChangesApplied > 0
                    val saved = accountStore.recordSyncComplete(nextRev, syncedAt, finalPayload, session.accountId, state, importPending = mergedVaultProfiles != null) { commit ->
                        if (applyRemote) applyMergedPayload(finalPayload, policyStore, sceneStore, policy, scenes, commit = commit) else commit()
                    }
                    if (!saved) return@withContext fail("本地保存同步结果失败")
                    val mergedFavs = if (applyFavoriteKeys != null && (finalPayload.favoriteNodes.isNotEmpty() || applyRemote)) {
                        SyncMergeEngine.mergeRecords(finalPayload.favoriteNodes, emptyList()).first
                            .filter { !it.deleted && it.value == true }
                            .map { it.id }
                            .toSet()
                    } else null
                    if (mergedFavs != null) {
                        runCatching { applyFavoriteKeys?.invoke(mergedFavs) }
                    }
                    var importedProfiles = 0
                    val profiles = mergedVaultProfiles
                    try {
                        if (profiles != null) {
                            importedProfiles = importVaultProfiles(profiles, accountStore.state, {
                                it.sessionEpoch == state.sessionEpoch && it.session?.vaultEnabled == true
                            }, vaultImportHandler)
                            if (importedProfiles > 0 && mergedFavs != null) {
                                runCatching { applyFavoriteKeys?.invoke(mergedFavs) }
                            }
                            if (!accountStore.setSyncStatus(state, SyncUiStatus.SYNCED)) {
                                return@withContext CloudResult.Error("账号状态已变更")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@withContext fail("已同步规则，但加密配置库导入失败")
                    } finally {
                        // Starred nodes are UI-only preferences; only restart VPN when routing policy/scenes or profiles changed.
                        val routingChanged = policyStore.current() != policy || sceneStore.current() != scenes
                        if ((applyRemote && routingChanged) || importedProfiles > 0) {
                            withContext(NonCancellable) { runCatching { onLocalPolicySynced() } }
                        }
                    }
                    return@withContext CloudResult.Success(
                        SyncOutcome(
                            revision = nextRev,
                            remoteChangesApplied = mergedResult.remoteChangesApplied,
                            localChangesPushed = mergedResult.localOnlyChanges,
                            vaultUploaded = vaultBlob != null,
                        ),
                    )
                }
                is HttpOutcome.Failure -> {
                    if (attempt == 0 && push.statusCode == 409 && !push.rawBody.isNullOrBlank()) {
                        val conflictState = runCatching {
                            WispJson.json.decodeFromString(SyncConflictBody.serializer(), push.rawBody).state
                        }.getOrNull()
                        if (conflictState != null && conflictState.payload.isSupported() && !hasUnknownSceneTrigger(conflictState.payload)) {
                            if (vaultBlob != null && conflictState.vault != remoteEnvelope.vault && conflictState.vault != vaultBlob) {
                                return@withContext fail(push.message)
                            }
                            remoteEnvelope = conflictState
                            continue
                        }
                    }
                    return@withContext fail(push.message)
                }
            }
        }
        fail("云端配置存在并发冲突，请稍后重试")
    }

    internal fun hasUnknownSceneTrigger(payload: SyncPayload): Boolean =
        payload.scenes.any { rec -> !rec.deleted && SceneTrigger.entries.none { it.name == rec.value?.trigger } }

    /**
     * Executes an authenticated API call with transparent, mutex-serialized refresh token rotation on HTTP 401.
     */
    private suspend fun executeAuthedRequest(
        state: WispAccountState,
        method: String,
        url: String,
        bodyJson: String?,
    ): HttpOutcome {
        val token = accountStore.readAuthToken(state)
            ?: return HttpOutcome.Failure("登录凭据已失效，请重新登录", statusCode = 401)
        val first = executeRequest(method, url, bodyJson, token = token)
        val result = if (first is HttpOutcome.Failure && first.statusCode == 401) {
            val refreshedToken = tryRefreshSession(state, failedToken = token) ?: return first
            executeRequest(method, url, bodyJson, token = refreshedToken)
        } else first
        if (accountStore.current().sessionEpoch != state.sessionEpoch) return HttpOutcome.Failure("请先登录 Wisp 账号")
        return result
    }

    private suspend fun tryRefreshSession(state: WispAccountState, failedToken: String): String? = refreshMutex.withLock {
        val currentAccountId = state.session?.accountId ?: return@withLock null
        // Another concurrent request may have already rotated the token while we waited for refreshMutex.
        val latestAccess = accountStore.readAuthToken(state)
        if (!latestAccess.isNullOrBlank() && latestAccess != failedToken) {
            return@withLock latestAccess
        }
        val baseUrl = effectiveBaseUrl(state) ?: return@withLock null
        val refreshToken = accountStore.readRefreshToken(state) ?: return@withLock null
        val body = WispJson.json.encodeToString(
            RefreshRequestBody.serializer(),
            RefreshRequestBody(refreshToken = refreshToken),
        )
        when (val res = executeRequest("POST", "$baseUrl/v1/auth/refresh", body, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching {
                    WispJson.json.decodeFromString(AuthResponseBody.serializer(), res.body)
                }.getOrNull()
                if (parsed == null || parsed.accountId != currentAccountId || parsed.token.isBlank() || parsed.refreshToken.isNullOrBlank()) return@withLock null
                val saved = withContext(NonCancellable) {
                    accountStore.updateTokens(parsed.token, parsed.refreshToken, currentAccountId, state)
                }
                if (!saved) return@withLock null
                parsed.token
            }
            is HttpOutcome.Failure -> null
        }
    }

    private sealed interface HttpOutcome {
        data class Success(val body: String) : HttpOutcome
        data class Failure(
            val message: String,
            val retryable: Boolean = false,
            val statusCode: Int = 0,
            val rawBody: String? = null,
        ) : HttpOutcome
    }

    private suspend fun executeRequest(
        method: String,
        url: String,
        bodyJson: String?,
        token: String?,
    ): HttpOutcome {
        val isLoopback = WispHttp.isLoopbackUrl(url)
        val hasProxy = !isLoopback && probeTransport != null && !activeProxyNodeId().isNullOrBlank()
        val first = executeOnce(method, url, bodyJson, token, allowProxy = hasProxy)
        if (hasProxy && first is HttpOutcome.Failure && first.retryable) {
            return executeOnce(method, url, bodyJson, token, allowProxy = false)
        }
        return first
    }

    private suspend fun executeOnce(
        method: String,
        url: String,
        bodyJson: String?,
        token: String?,
        allowProxy: Boolean,
    ): HttpOutcome {
        currentCoroutineContext().ensureActive()
        var started = false
        return try {
            withClient(allowProxy) { client ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Wisp-Android/${BuildConfig.VERSION_NAME}")
                if (!token.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $token")
                }
                when (method) {
                    "GET" -> reqBuilder.get()
                    "DELETE" -> reqBuilder.delete()
                    "PUT" -> reqBuilder.put((bodyJson ?: "{}").toRequestBody(jsonMedia))
                    else -> reqBuilder.post((bodyJson ?: "{}").toRequestBody(jsonMedia))
                }
                started = true
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val text = resp.body?.let { body ->
                        body.readLimitedText(16 * 1024 * 1024) ?: return@withClient HttpOutcome.Failure("服务器返回数据无效", statusCode = resp.code)
                    }.orEmpty()
                    if (resp.isSuccessful) {
                        HttpOutcome.Success(text)
                    } else {
                        val serverMsg = runCatching {
                            WispJson.json.decodeFromString(CloudErrorBody.serializer(), text)
                        }.getOrNull()?.let { it.message ?: it.error }?.takeIf { it.isNotBlank() }
                        val msg = serverMsg ?: when (resp.code) {
                            401 -> "登录凭据无效或已过期"
                            403 -> "无权限执行该操作"
                            409 -> "数据冲突或已被使用"
                            429 -> "请求过于频繁，请稍后重试"
                            else -> "云端请求失败（HTTP ${resp.code}）"
                        }
                        HttpOutcome.Failure(
                            message = msg,
                            retryable = method == "GET" && resp.code >= 500,
                            statusCode = resp.code,
                            rawBody = text,
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            HttpOutcome.Failure("无法连接云端服务，请检查网络后重试", retryable = !started || method == "GET")
        }
    }

    private suspend fun <T> withClient(allowProxy: Boolean, block: suspend (OkHttpClient) -> T): T {
        val nodeId = if (allowProxy) activeProxyNodeId()?.takeIf { it.isNotBlank() } else null
        val transport = probeTransport
        if (transport != null && nodeId != null) {
            return transport.withNode(nodeId) { endpoint: ProbeEndpoint ->
                val pool = ConnectionPool(2, 10, TimeUnit.SECONDS)
                val proxied = directClient.newBuilder()
                    .connectionPool(pool)
                    .socketFactory(Socks5TunnelSocketFactory(endpoint))
                    .dns(ProxyRemoteDns)
                    .build()
                try {
                    block(proxied)
                } finally {
                    pool.evictAll()
                }
            }
        }
        return block(directClient)
    }

    companion object {
        internal fun validUsername(value: String) =
            value.toByteArray(Charsets.UTF_8).size in 3..32 && value.none(Char::isWhitespace)

        internal fun validNewPassword(value: String) = value.toByteArray(Charsets.UTF_8).size in 8..128

        internal fun isLikelyEmail(raw: String): Boolean {
            val at = raw.indexOf('@')
            if (at <= 0 || at != raw.lastIndexOf('@')) return false
            val domain = raw.substring(at + 1)
            return domain.contains('.') && !domain.startsWith('.') && !domain.endsWith('.') && !raw.any { it.isWhitespace() }
        }

        private fun defaultDeviceName(): String {
            val brand = Build.BRAND?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            val combined = when {
                model.isBlank() -> "Android 设备"
                brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
                else -> model
            }
            return combined.take(36)
        }

        /**
         * Builds a deterministic [SyncPayload] from local [PolicyState] & [NetworkSceneState],
         * preserving timestamps for unchanged items and emitting tombstones for deleted items
         * compared to [previous] so deletions propagate cleanly across devices.
         */
        fun buildLocalPayload(
            policyState: PolicyState,
            sceneState: NetworkSceneState,
            previous: SyncPayload?,
            deviceId: String,
            nowMs: Long,
            favoriteSnapshot: com.wisp.app.data.NodeFavoriteSnapshot? = null,
            favoriteNodes: List<SyncRecord<Boolean>> = previous?.favoriteNodes.orEmpty(),
        ): SyncPayload {
            val prevRules = previous?.globalRules.orEmpty().associateBy { it.id }
            val currentGlobalRules = policyState.global.personalRules
            val currentRuleIds = currentGlobalRules.map { it.id }.toSet()
            val ruleRecords = buildList<SyncRecord<com.wisp.core.policy.PersonalRule>> {
                for (r in currentGlobalRules) {
                    val prev = prevRules[r.id]
                    if (prev != null && !prev.deleted && prev.value == r) {
                        add(prev)
                    } else {
                        add(SyncRecord(id = r.id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = r))
                    }
                }
                for ((id, prev) in prevRules) {
                    if (id !in currentRuleIds) {
                        add(if (prev.deleted) prev else SyncRecord(id = id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevApps = previous?.androidAppPolicies.orEmpty().associateBy { it.id }
            val currentGlobalApps = policyState.global.appPolicies.filterValues { PolicyTargets.isGlobalAllowed(it) }
            val appRecords = buildList<SyncRecord<String>> {
                for ((pkg, target) in currentGlobalApps) {
                    val prev = prevApps[pkg]
                    if (prev != null && !prev.deleted && prev.value == target) {
                        add(prev)
                    } else {
                        add(SyncRecord(id = pkg, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = target))
                    }
                }
                for ((pkg, prev) in prevApps) {
                    if (pkg !in currentGlobalApps) {
                        add(if (prev.deleted) prev else SyncRecord(id = pkg, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevAd = previous?.adSettings
            val adRecord = when {
                prevAd?.deleted == true && policyState.adSettings == AdSettings() -> prevAd
                prevAd != null && !prevAd.deleted && prevAd.value == policyState.adSettings -> prevAd
                prevAd == null && policyState.adSettings == AdSettings() -> null
                else -> SyncRecord(id = "ad_settings", updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = policyState.adSettings)
            }

            val prevScenes = previous?.scenes.orEmpty().associateBy { it.id }
            val currentSceneIds = sceneState.scenes.map { it.id }.toSet()
            val sceneRecords = buildList<SyncRecord<SyncSceneRecord>> {
                for (sc in sceneState.scenes) {
                    val mapped = SyncSceneRecord(
                        id = sc.id,
                        name = sc.name,
                        enabled = sc.enabled,
                        trigger = sc.trigger.name,
                        ssid = sc.ssid,
                        scheme = sc.scheme,
                        mode = sc.mode,
                        allowLan = prevScenes[sc.id]?.value?.allowLan,
                        appOverrides = sc.appOverrides.filterValues { PolicyTargets.isGlobalAllowed(it) },
                    )
                    val prev = prevScenes[sc.id]
                    if (prev != null && !prev.deleted && prev.value == mapped) {
                        add(prev)
                    } else {
                        add(SyncRecord(id = sc.id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = mapped))
                    }
                }
                for ((id, prev) in prevScenes) {
                    if (id !in currentSceneIds) {
                        add(if (prev.deleted) prev else SyncRecord(id = id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevGroups = previous?.customGroups.orEmpty().associateBy { it.id }
            val currentGroups = policyState.customGroups
            val currentGroupIds = currentGroups.mapTo(HashSet()) { it.id }
            val groupRecords = buildList<SyncRecord<com.wisp.core.policy.CustomGroupDef>> {
                for (g in currentGroups) {
                    val prev = prevGroups[g.id]
                    if (prev != null && !prev.deleted && prev.value == g) add(prev)
                    else add(SyncRecord(id = g.id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = g))
                }
                for ((id, prev) in prevGroups) {
                    if (id !in currentGroupIds) {
                        add(if (prev.deleted) prev else SyncRecord(id = id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevServices = previous?.servicePolicies.orEmpty().associateBy { it.id }
            val currentServices = policyState.servicePolicies.filterValues { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) }
            val serviceRecords = buildList<SyncRecord<com.wisp.core.policy.ServicePolicy>> {
                for ((sid, sp) in currentServices) {
                    val prev = prevServices[sid]
                    if (prev != null && !prev.deleted && prev.value == sp) add(prev)
                    else add(SyncRecord(id = sid, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = sp))
                }
                for ((sid, prev) in prevServices) {
                    if (sid !in currentServices) {
                        add(if (prev.deleted) prev else SyncRecord(id = sid, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevChains = previous?.proxyChains.orEmpty().associateBy { it.id }
            val currentChains = policyState.proxyChains
            val currentChainIds = currentChains.mapTo(HashSet()) { it.id }
            val chainRecords = buildList<SyncRecord<com.wisp.core.policy.ProxyChainDef>> {
                for (ch in currentChains) {
                    val prev = prevChains[ch.id]
                    if (prev != null && !prev.deleted && prev.value == ch) add(prev)
                    else add(SyncRecord(id = ch.id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = ch))
                }
                for ((id, prev) in prevChains) {
                    if (id !in currentChainIds) {
                        add(if (prev.deleted) prev else SyncRecord(id = id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevRuleSets = previous?.customRuleSets.orEmpty().associateBy { it.id }
            val currentGlobalRuleSets = policyState.customRuleSets.filter { it.profileId == null }
            val currentRuleSetIds = currentGlobalRuleSets.mapTo(HashSet()) { it.id }
            val ruleSetRecords = buildList<SyncRecord<SyncRuleSetDef>> {
                for (rs in currentGlobalRuleSets) {
                    val def = SyncRuleSetDef.from(rs)
                    if (!def.isValid()) continue
                    val prev = prevRuleSets[rs.id]
                    if (prev != null && !prev.deleted && prev.value == def) add(prev)
                    else add(SyncRecord(id = rs.id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = def))
                }
                for ((id, prev) in prevRuleSets) {
                    if (id !in currentRuleSetIds) {
                        add(if (prev.deleted) prev else SyncRecord(id = id, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val prevDns = previous?.dnsMappings.orEmpty().associateBy { it.id }
            val currentDns = policyState.dnsMappings
            val dnsRecords = buildList<SyncRecord<String>> {
                for ((dom, srv) in currentDns) {
                    val prev = prevDns[dom]
                    if (prev != null && !prev.deleted && prev.value == srv) add(prev)
                    else add(SyncRecord(id = dom, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = false, value = srv))
                }
                for ((dom, prev) in prevDns) {
                    if (dom !in currentDns) {
                        add(if (prev.deleted) prev else SyncRecord(id = dom, updatedAtMs = nowMs, originDeviceId = deviceId, deleted = true, value = null))
                    }
                }
            }

            val favRecords = if (favoriteSnapshot != null) {
                val prevFavs = SyncMergeEngine.mergeRecords(previous?.favoriteNodes.orEmpty(), emptyList()).first
                    .associateBy { it.id }
                (favoriteSnapshot.starred + prevFavs.keys).map { key ->
                    val prev = prevFavs[key]
                    // If this device does not have a matching node installed, never emit a false tombstone.
                    if (prev != null && key !in favoriteSnapshot.known && key !in favoriteSnapshot.starred) {
                        prev
                    } else {
                        val active = key in favoriteSnapshot.starred
                        if (prev != null && active == (!prev.deleted && prev.value == true)) {
                            prev
                        } else {
                            val stamp = if (prev == null || prev.updatedAtMs < nowMs) nowMs
                            else prev.updatedAtMs.coerceAtMost(Long.MAX_VALUE - 1) + 1
                            SyncRecord(key, stamp, deviceId, !active, true.takeIf { active })
                        }
                    }
                }
            } else favoriteNodes

            return SyncPayload(
                schemaVersion = SyncPayload.SCHEMA_VERSION,
                revision = previous?.revision ?: 0L,
                updatedAtMs = nowMs,
                globalRules = ruleRecords,
                adSettings = adRecord,
                androidAppPolicies = appRecords,
                windowsAppPolicies = previous?.windowsAppPolicies.orEmpty(),
                scenes = sceneRecords,
                customGroups = groupRecords,
                servicePolicies = serviceRecords,
                proxyChains = chainRecords,
                customRuleSets = ruleSetRecords,
                dnsMappings = dnsRecords,
                favoriteNodes = favRecords,
            )
        }

        /**
         * Applies merged [SyncPayload] back into local [PolicyStore] & [NetworkSceneStore],
         * preserving local profile-specific rules, attached nodes, and profile-bound scene targets.
         */
        suspend fun applyMergedPayload(
            merged: SyncPayload,
            policyStore: PolicyStore,
            sceneStore: NetworkSceneStore,
            expectedPolicy: PolicyState = policyStore.current(),
            curSceneState: NetworkSceneState = sceneStore.current(),
            rollback: Boolean = false,
            commit: () -> Boolean = { true },
        ): Boolean {
            val ruleOrder = expectedPolicy.global.personalRules.withIndex().associate { it.value.id to it.index }
            val mergedGlobalRules = merged.globalRules.filterNot { it.deleted }.mapNotNull { it.value }
                .sortedBy { ruleOrder[it.id] ?: Int.MAX_VALUE }
            val mergedGlobalApps = merged.androidAppPolicies
                .filter { !it.deleted && !it.value.isNullOrBlank() && PolicyTargets.isGlobalAllowed(it.value!!) }
                .associate { it.id to it.value!! }
            val mergedAds = when {
                merged.adSettings?.deleted == true -> AdSettings()
                rollback -> merged.adSettings?.value ?: AdSettings()
                else -> merged.adSettings?.value ?: expectedPolicy.adSettings
            }
            val mergedGroups = if (merged.schemaVersion >= 2 || merged.customGroups.isNotEmpty()) {
                merged.customGroups.filter { !it.deleted && it.value != null }.mapNotNull { it.value }
            } else expectedPolicy.customGroups
            val mergedServices = if (merged.schemaVersion >= 2 || merged.servicePolicies.isNotEmpty()) {
                merged.servicePolicies
                    .filter { !it.deleted && it.value != null }
                    .mapNotNull { rec -> rec.value?.takeIf { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) }?.let { rec.id to it } }
                    .toMap()
            } else expectedPolicy.servicePolicies
            val mergedChains = if (merged.schemaVersion >= 2 || merged.proxyChains.isNotEmpty()) {
                merged.proxyChains.filter { !it.deleted && it.value != null }.mapNotNull { it.value }
            } else expectedPolicy.proxyChains
            val existingRuleSetsById = expectedPolicy.customRuleSets.associateBy { it.id }
            // Definitions outside the sync contract (e.g. local HTTP sources) are
            // not tombstones. Keep them and profile-scoped rules across sync/rollback.
            val localOnly = expectedPolicy.customRuleSets.filter { it.profileId != null || !SyncRuleSetDef.from(it).isValid() }
            val mergedRuleSets = if (merged.customRuleSets.isNotEmpty() || rollback) {
                val syncedGlobals = merged.customRuleSets
                    .filter { !it.deleted && it.value != null && it.value!!.isValid() }
                    .mapNotNull { rec -> rec.value?.toCustomRuleSet(existingRuleSetsById[rec.id]) }
                if (syncedGlobals.any { global -> localOnly.any { it.id == global.id } }) return false
                syncedGlobals + localOnly
            } else expectedPolicy.customRuleSets
            val mergedDns = if (merged.dnsMappings.isNotEmpty() || rollback) {
                merged.dnsMappings
                    .filter { !it.deleted && !it.value.isNullOrBlank() }
                    .associate { it.id to it.value!! }
            } else expectedPolicy.dnsMappings

            val nextPolicy = expectedPolicy.copy(
                global = expectedPolicy.global.copy(
                    personalRules = mergedGlobalRules,
                    appPolicies = mergedGlobalApps,
                ),
                adSettings = mergedAds,
                customGroups = mergedGroups,
                servicePolicies = mergedServices,
                proxyChains = mergedChains,
                customRuleSets = mergedRuleSets,
                dnsMappings = mergedDns,
            )
            val existingById = curSceneState.scenes.associateBy { it.id }
            val nextScenes = merged.scenes.filter { !it.deleted && it.value != null }.mapNotNull { rec ->
                val v = rec.value ?: return@mapNotNull null
                val trigger = runCatching { SceneTrigger.valueOf(v.trigger) }.getOrNull() ?: return@mapNotNull null
                val existing = existingById[v.id]
                NetworkScene(
                    id = v.id,
                    name = v.name,
                    enabled = v.enabled,
                    trigger = trigger,
                    ssid = v.ssid,
                    scheme = v.scheme,
                    mode = v.mode,
                    targetOutbound = existing?.targetOutbound,
                    targetProfileId = existing?.targetProfileId,
                    targetNodeParamHash = existing?.targetNodeParamHash,
                    targetLabel = existing?.targetLabel,
                    appOverrides = v.appOverrides.filterValues { PolicyTargets.isGlobalAllowed(it) } +
                        existing?.appOverrides.orEmpty().filterValues { !PolicyTargets.isGlobalAllowed(it) },
                    allowLan = existing?.allowLan?.takeIf { !it || (existing.trigger == trigger && existing.ssid == v.ssid) },
                )
            }
            val sceneOrder = curSceneState.scenes.withIndex().associate { it.value.id to it.index }
            val nextSceneState = curSceneState.copy(scenes = nextScenes.sortedBy { sceneOrder[it.id] ?: Int.MAX_VALUE })
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                if (nextPolicy != expectedPolicy && !policyStore.replaceState(expectedPolicy, nextPolicy, local = false)) return@withContext false
                if (nextSceneState != curSceneState && !sceneStore.replaceState(curSceneState, nextSceneState)) {
                    if (nextPolicy != expectedPolicy) policyStore.replaceState(nextPolicy, expectedPolicy, local = false)
                    return@withContext false
                }
                if (commit()) return@withContext true
                if (nextSceneState != curSceneState) sceneStore.replaceState(nextSceneState, curSceneState)
                if (nextPolicy != expectedPolicy) policyStore.replaceState(nextPolicy, expectedPolicy, local = false)
                false
            }
        }
    }
}
