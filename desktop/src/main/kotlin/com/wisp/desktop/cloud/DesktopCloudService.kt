package com.wisp.desktop.cloud

import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.sync.CloudVaultCrypto
import com.wisp.core.sync.EncryptedVaultBlob
import com.wisp.core.sync.SyncMergeEngine
import com.wisp.core.sync.SyncPayload
import com.wisp.core.sync.SyncRecord
import com.wisp.core.sync.SyncRuleSetDef
import com.wisp.core.sync.VaultMergeEngine
import com.wisp.core.sync.VaultPayload
import com.wisp.core.sync.VaultProfileEntry
import com.wisp.core.sync.importVaultProfiles
import com.wisp.desktop.data.DesktopAccountSession
import com.wisp.desktop.data.DesktopAccountState
import com.wisp.desktop.data.DesktopAccountStore
import com.wisp.desktop.data.DesktopDeviceSession
import com.wisp.desktop.data.DesktopHttp
import com.wisp.desktop.data.DesktopPolicyState
import com.wisp.desktop.data.DesktopPolicyStore
import com.wisp.desktop.data.DesktopSyncStatus
import com.wisp.core.util.AvatarPolicy
import kotlinx.coroutines.CancellationException
import com.wisp.desktop.runtime.DesktopUpdateChecker
import com.wisp.desktop.runtime.DesktopUpdateHttp
import com.wisp.desktop.runtime.SystemProxySnapshot
import com.wisp.desktop.runtime.readUpdateNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.util.concurrent.TimeUnit

sealed interface DesktopCloudResult<out T> {
    data class Success<T>(val data: T) : DesktopCloudResult<T>
    data class Error(val message: String) : DesktopCloudResult<Nothing>
}

data class DesktopSyncOutcome(
    val revision: Long,
    val remoteChangesApplied: Int,
    val localChangesPushed: Int,
    val vaultSynced: Boolean = false,
    val vaultProfilesImported: Int = 0,
)

@Serializable
data class DesktopAuthProvider(
    val id: String = "",
    val label: String = "",
    val authUrl: String = "",
)

@Serializable
data class DesktopAuthConfig(
    val requireInvite: Boolean,
    val providers: List<DesktopAuthProvider> = emptyList(),
) {
    val browserProviders: List<DesktopAuthProvider>
        get() = providers.mapNotNull { provider ->
            if (provider.label.isBlank()) return@mapNotNull null
            val url = com.wisp.core.util.NetUtil.providerBrowserUrl(provider.authUrl) ?: return@mapNotNull null
            provider.copy(authUrl = url)
        }
}

@Serializable
data class DesktopSnapshotItem(
    val id: Long = 0L,
    val revision: Long = 0L,
    val schemaVersion: Int = 2,
    val deviceId: String = "",
    val createdAtMs: Long = 0L,
    val hasVault: Boolean = false,
)

@Serializable
data class DesktopAnnouncement(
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
data class DesktopPolicyBundleMeta(
    val version: String = "",
    val sha256: String = "",
    val downloadUrl: String = "",
    val notes: String = "",
)

@Serializable
private data class AnnouncementsResp(
    val announcements: List<DesktopAnnouncement> = emptyList(),
)

@Serializable
private data class AuthReq(
    val email: String? = null,
    val username: String? = null,
    val password: String,
    val inviteCode: String? = null,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "windows",
    val appVersion: String = DesktopUpdateChecker.CURRENT_VERSION,
)

@Serializable
private data class AuthResp(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val avatarUrl: String? = null,
    val role: String = "user",
    val token: String = "",
    val refreshToken: String? = null,
    val createdAtMs: Long = 0L,
    val devices: List<DesktopDeviceSession> = emptyList(),
    val hasPassword: Boolean = true,
    val oauthProviders: List<String> = emptyList(),
)

@Serializable
private data class AccountMeResp(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val avatarUrl: String? = null,
    val role: String? = null,
    val hasPassword: Boolean? = null,
    val oauthProviders: List<String>? = null,
)

@Serializable
private data class RefreshReq(val refreshToken: String)

@Serializable
private data class OAuthExchangeReq(
    val code: String,
    val codeVerifier: String,
    val redirectUri: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "windows",
    val appVersion: String = DesktopUpdateChecker.CURRENT_VERSION,
)

@Serializable
private data class ChangePasswordReq(val currentPassword: String, val newPassword: String)

@Serializable
private data class DevicesResp(val devices: List<DesktopDeviceSession> = emptyList())

@Serializable
private data class SyncStateEnvelope(
    val payload: SyncPayload,
    val vault: EncryptedVaultBlob? = null,
)

@Serializable
private data class SyncPushReq(
    val payload: SyncPayload,
    val vault: EncryptedVaultBlob? = null,
    val expectedRevision: Long? = null,
)

@Serializable
private data class SyncPushResp(
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
)

@Serializable
private data class SyncConflictResp(
    val message: String? = null,
    val state: SyncStateEnvelope? = null,
)

@Serializable
private data class SnapshotsResp(val snapshots: List<DesktopSnapshotItem> = emptyList())

@Serializable
private data class RollbackResp(
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val state: SyncStateEnvelope? = null,
)

@Serializable
private data class ErrResp(val message: String? = null, val error: String? = null)

/**
 * Built-in cloud endpoint configuration for packaged builds.
 * Self-hosted deployments can inject `-Dwisp.cloud.url=https://...` or set `WISP_CLOUD_URL`
 * instead of exposing a server-address form to end users.
 */
data class DesktopCloudConfig(
    val officialBaseUrl: String? = defaultOfficialBaseUrl(),
) {
    companion object {
        internal const val BUILT_IN_SERVER_URL = "https://wisp.papicure.de"

        fun defaultOfficialBaseUrl(): String? {
            val raw = System.getProperty("wisp.cloud.url")
                ?.takeIf { it.isNotBlank() }
                ?: System.getenv("WISP_CLOUD_URL")?.takeIf { it.isNotBlank() }
                ?: BUILT_IN_SERVER_URL.takeIf { it.isNotBlank() }
            return DesktopHttp.normalizeServerUrl(raw)
        }
    }
}

/**
 * Windows Desktop Cloud Sync service aligned 1:1 with `server/` and Android's hardened contract:
 * - Syncs globalRules, adSettings, windowsAppPolicies, customGroups, servicePolicies, proxyChains.
 * - Strictly preserves androidAppPolicies, scenes, and server-held E2EE vault untouched across round-trips.
 * - Uses sessionEpoch isolation, mutex-serialized 401 refresh rotation, and atomic push-before-apply.
 */
class DesktopCloudService(
    private val accountStore: DesktopAccountStore,
    private val policyStore: DesktopPolicyStore,
    private val config: DesktopCloudConfig = DesktopCloudConfig(),
    private val vaultExportProvider: suspend () -> VaultPayload? = { null },
    private val vaultImportHandler: suspend (List<VaultProfileEntry>) -> Int = { 0 },
    private val onLocalPolicySynced: suspend () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val deviceNameProvider: () -> String = { defaultHostName() },
    private val localMixedPortProvider: () -> Int? = { null },
    private val systemProxyProvider: () -> SystemProxySnapshot? = DesktopUpdateChecker::readWindowsSystemProxy,
) {
    private val profileMutex = Mutex()
    private val syncMutex = Mutex()
    private val refreshMutex = Mutex()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun effectiveBaseUrl(state: DesktopAccountState = accountStore.current()): String? {
        // Deployment defaults can change between launches. Only legacy custom-server
        // sessions have a known endpoint without a persisted session binding.
        val endpoint = if (state.session != null) {
            state.session.serverUrl ?: state.customServerUrl
        } else {
            state.customServerUrl ?: config.officialBaseUrl
        }
        return DesktopHttp.normalizeServerUrl(endpoint)
    }

    /**
     * Fetches the live registration policy (`requireInvite`) from the server so the
     * client registration form automatically toggles invite code between optional and required.
     */
    suspend fun fetchAuthConfig(): DesktopAuthConfig? = withContext(Dispatchers.IO) {
        val baseUrl = effectiveBaseUrl(accountStore.current()) ?: return@withContext null
        when (val res = executeRequest("GET", "$baseUrl/v1/auth/config", null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(DesktopAuthConfig.serializer(), res.body)
            }.getOrNull()
            is HttpOutcome.Failure -> null
        }
    }

    suspend fun fetchAnnouncements(endpoint: String? = effectiveBaseUrl()): List<DesktopAnnouncement> = withContext(Dispatchers.IO) {
        val baseUrl = endpoint?.takeIf { it == effectiveBaseUrl() } ?: return@withContext emptyList()
        when (val res = executeRequest("GET", "$baseUrl/v1/announcements", null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(AnnouncementsResp.serializer(), res.body)
                    .announcements
                    .filter { it.active && it.id.isNotBlank() && it.title.isNotBlank() }
            }.getOrDefault(emptyList())
            is HttpOutcome.Failure -> emptyList()
        }
    }

    suspend fun fetchPolicyBundleMeta(): DesktopPolicyBundleMeta? = withContext(Dispatchers.IO) {
        val baseUrl = effectiveBaseUrl(accountStore.current()) ?: return@withContext null
        when (val res = executeRequest("GET", "$baseUrl/v1/policy-data/latest", null, token = null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(DesktopPolicyBundleMeta.serializer(), res.body)
            }.getOrNull()?.takeIf { it.version.isNotBlank() && it.downloadUrl.startsWith("https://") }
            is HttpOutcome.Failure -> null
        }
    }

    suspend fun register(
        email: String,
        password: String,
        inviteCode: String? = null,
        username: String? = null,
    ): DesktopCloudResult<DesktopAccountSession> = authenticate(
        path = "/v1/auth/register",
        email = email.trim(),
        username = username?.trim()?.takeIf { it.isNotEmpty() },
        password = password,
        inviteCode = inviteCode?.trim()?.uppercase()?.takeIf { it.isNotEmpty() },
    )

    suspend fun login(identifier: String, password: String): DesktopCloudResult<DesktopAccountSession> {
        val clean = identifier.trim()
        return authenticate(
            path = "/v1/auth/login",
            email = clean.takeIf { it.contains("@") },
            username = clean.takeIf { !it.contains("@") },
            password = password,
            inviteCode = null,
        )
    }

    internal val sessionEpoch: Long get() = accountStore.current().sessionEpoch

    suspend fun exchangeOAuthCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        expectedEpoch: Long = sessionEpoch,
    ): DesktopCloudResult<DesktopAccountSession> = withContext(Dispatchers.IO) {
        val snapshot = accountStore.current()
        if (snapshot.sessionEpoch != expectedEpoch) return@withContext DesktopCloudResult.Error("账号或服务器已变更，请重新登录")
        val baseUrl = effectiveBaseUrl(snapshot)
            ?: return@withContext DesktopCloudResult.Error("云服务暂未开放")
        val body = WispJson.compact.encodeToString(
            OAuthExchangeReq.serializer(),
            OAuthExchangeReq(
                code = code.trim(),
                codeVerifier = codeVerifier.trim(),
                redirectUri = redirectUri.trim(),
                deviceId = snapshot.deviceId.ifBlank { "win_local" },
                deviceName = deviceNameProvider(),
            ),
        )
        when (val res = executeRequest("POST", "$baseUrl/v1/auth/oauth/exchange", body, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching { WispJson.json.decodeFromString(AuthResp.serializer(), res.body) }.getOrNull()
                if (parsed == null || parsed.accountId.isBlank() || parsed.token.isBlank()) {
                    return@withContext DesktopCloudResult.Error("服务器返回数据无效")
                }
                val devices = parsed.devices.map { it.copy(current = it.deviceId == snapshot.deviceId) }
                val sess = DesktopAccountSession(
                    accountId = parsed.accountId,
                    serverUrl = baseUrl,
                    username = parsed.username.ifBlank { parsed.email?.substringBefore("@").orEmpty().ifBlank { "Wisp" } },
                    email = parsed.email,
                    avatarUrl = AvatarPolicy.trustedUrl(parsed.avatarUrl),
                    role = parsed.role.ifBlank { "user" },
                    createdAtMs = parsed.createdAtMs.takeIf { it > 0L } ?: clock(),
                    devices = devices,
                    hasPassword = parsed.hasPassword,
                    oauthProviders = parsed.oauthProviders.filter { it.isNotBlank() }.distinct(),
                )
                if (!accountStore.saveSession(sess, parsed.token, parsed.refreshToken, snapshot)) {
                    return@withContext DesktopCloudResult.Error("保存会话失败")
                }
                DesktopCloudResult.Success(sess)
            }
            is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
        }
    }

    private suspend fun authenticate(
        path: String,
        email: String?,
        username: String?,
        password: String,
        inviteCode: String?,
    ): DesktopCloudResult<DesktopAccountSession> = withContext(Dispatchers.IO) {
        val snapshot = accountStore.current()
        val baseUrl = effectiveBaseUrl(snapshot)
            ?: return@withContext DesktopCloudResult.Error("云服务暂未开放")
        if (password.isEmpty() || (path == "/v1/auth/register" && !validNewPassword(password))) {
            return@withContext DesktopCloudResult.Error("密码长度需为 8 至 128 字节")
        }

        val body = WispJson.compact.encodeToString(
            AuthReq.serializer(),
            AuthReq(
                email = email,
                username = username,
                password = password,
                inviteCode = inviteCode,
                deviceId = snapshot.deviceId.ifBlank { "win_local" },
                deviceName = deviceNameProvider(),
            ),
        )
        when (val res = executeRequest("POST", "$baseUrl$path", body, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching { WispJson.json.decodeFromString(AuthResp.serializer(), res.body) }.getOrNull()
                if (parsed == null || parsed.accountId.isBlank() || parsed.token.isBlank()) {
                    return@withContext DesktopCloudResult.Error("服务器返回数据无效")
                }
                val devices = parsed.devices.map { it.copy(current = it.deviceId == snapshot.deviceId) }
                val sess = DesktopAccountSession(
                    accountId = parsed.accountId,
                    serverUrl = baseUrl,
                    username = parsed.username.ifBlank { username ?: email?.substringBefore("@").orEmpty().ifBlank { "Wisp" } },
                    email = parsed.email ?: email,
                    avatarUrl = AvatarPolicy.trustedUrl(parsed.avatarUrl),
                    role = parsed.role.ifBlank { "user" },
                    createdAtMs = parsed.createdAtMs.takeIf { it > 0L } ?: clock(),
                    devices = devices,
                    hasPassword = parsed.hasPassword,
                    oauthProviders = parsed.oauthProviders.filter { it.isNotBlank() }.distinct(),
                )
                if (!accountStore.saveSession(sess, parsed.token, parsed.refreshToken, snapshot)) {
                    return@withContext DesktopCloudResult.Error("保存会话失败")
                }
                DesktopCloudResult.Success(sess)
            }
            is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
        }
    }

    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state)
        val token = accountStore.readAuthToken(state)
        if (baseUrl != null && !token.isNullOrBlank()) {
            runCatching { executeRequest("POST", "$baseUrl/v1/auth/logout", "{}", token) }
        }
        accountStore.signOut(state)
    }

    suspend fun changePassword(currentPassword: String, newPassword: String): DesktopCloudResult<Unit> =
        withContext(Dispatchers.IO) {
            val state = accountStore.current()
            val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放，请退出登录后重试")
            if (state.session?.hasPassword != false && currentPassword.isEmpty()) {
                return@withContext DesktopCloudResult.Error("请输入当前密码")
            }
            if (!validNewPassword(newPassword)) return@withContext DesktopCloudResult.Error("新密码长度需为 8 至 128 字节")
            val body = WispJson.compact.encodeToString(
                ChangePasswordReq.serializer(),
                ChangePasswordReq(currentPassword, newPassword),
            )
            when (val res = executeAuthed(state, "POST", "$baseUrl/v1/auth/change-password", body)) {
                is HttpOutcome.Success -> {
                    if (withContext(NonCancellable) { accountStore.markPasswordSet(state) }) {
                        DesktopCloudResult.Success(Unit)
                    } else {
                        DesktopCloudResult.Error("密码已更新，但本机账号信息保存失败，请刷新账号信息")
                    }
                }
                is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
            }
        }

    suspend fun refreshProfile(): DesktopCloudResult<Unit> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放")
        profileMutex.withLock {
            when (val res = executeAuthed(state, "GET", "$baseUrl/v1/account/me", null)) {
                is HttpOutcome.Success -> {
                    val parsed = runCatching { WispJson.json.decodeFromString(AccountMeResp.serializer(), res.body) }.getOrNull()
                        ?: return@withContext DesktopCloudResult.Error("无法解析账号信息")
                    if (parsed.accountId.isBlank() || parsed.accountId != state.session?.accountId) {
                        return@withContext DesktopCloudResult.Error("账号信息不匹配")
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
                    if (!saved) return@withContext DesktopCloudResult.Error("无法保存账号信息")
                    DesktopCloudResult.Success(Unit)
                }
                is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
            }
        }
    }

    suspend fun refreshDevices(): DesktopCloudResult<List<DesktopDeviceSession>> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放，请退出登录后重试")
        when (val res = executeAuthed(state, "GET", "$baseUrl/v1/account/devices", null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching { WispJson.json.decodeFromString(DevicesResp.serializer(), res.body) }.getOrNull()
                    ?: return@withContext DesktopCloudResult.Error("无法解析设备列表")
                val marked = parsed.devices.map { it.copy(current = it.deviceId == state.deviceId) }
                accountStore.updateDevices(marked, state)
                DesktopCloudResult.Success(marked)
            }
            is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
        }
    }

    suspend fun revokeDevice(targetDeviceId: String): DesktopCloudResult<Unit> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放，请退出登录后重试")
        when (val res = executeAuthed(state, "DELETE", "$baseUrl/v1/account/devices/$targetDeviceId", null)) {
            is HttpOutcome.Success -> {
                val remaining = accountStore.current().session?.devices.orEmpty().filterNot { it.deviceId == targetDeviceId }
                accountStore.updateDevices(remaining, state)
                DesktopCloudResult.Success(Unit)
            }
            is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
        }
    }

    suspend fun listSnapshots(limit: Int = 20): DesktopCloudResult<List<DesktopSnapshotItem>> = withContext(Dispatchers.IO) {
        val state = accountStore.current()
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放，请退出登录后重试")
        when (val res = executeAuthed(state, "GET", "$baseUrl/v1/sync/snapshots?limit=${limit.coerceIn(1, 50)}", null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching { WispJson.json.decodeFromString(SnapshotsResp.serializer(), res.body) }.getOrNull()
                    ?: return@withContext DesktopCloudResult.Error("无法解析历史快照")
                DesktopCloudResult.Success(parsed.snapshots)
            }
            is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
        }
    }

    suspend fun rollbackSnapshot(revision: Long): DesktopCloudResult<DesktopSyncOutcome> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val state = accountStore.current()
            if (!state.isSignedIn) return@withContext DesktopCloudResult.Error("请先登录")
            val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放，请退出登录后重试")
            val expected = policyStore.current()
            when (val res = executeAuthed(state, "POST", "$baseUrl/v1/sync/snapshots/$revision/rollback", "{}")) {
                is HttpOutcome.Success -> {
                    val parsed = runCatching { WispJson.json.decodeFromString(RollbackResp.serializer(), res.body) }.getOrNull()
                    val payload = parsed?.state?.payload
                    if (parsed == null || payload == null || !payload.isSupported()) {
                        return@withContext DesktopCloudResult.Error("服务器返回数据无效")
                    }
                    val rev = parsed.revision
                    if (rev !in 1 until Long.MAX_VALUE) return@withContext DesktopCloudResult.Error("无效快照版本")
                    val syncedAt = parsed.updatedAtMs.takeIf { it > 0L } ?: clock()
                    val applied = applyMergedPayload(payload, policyStore, expected, rollback = true, commit = {
                        accountStore.recordSyncComplete(rev, syncedAt, payload.copy(revision = rev), state)
                    })
                    if (!applied) return@withContext DesktopCloudResult.Error("本地应用快照失败")
                    if (policyStore.current().copy(favoriteNodes = expected.favoriteNodes) != expected) {
                        runCatching { onLocalPolicySynced() }
                    }
                    DesktopCloudResult.Success(DesktopSyncOutcome(rev, 1, 0))
                }
                is HttpOutcome.Failure -> DesktopCloudResult.Error(res.message)
            }
        }
    }

    suspend fun syncNow(
        vaultPassphrase: String? = null,
        expected: DesktopAccountState = accountStore.current(),
        automatic: Boolean = false,
    ): DesktopCloudResult<DesktopSyncOutcome> = syncMutex.withLock {
        val state = accountStore.current()
        if (state.sessionEpoch != expected.sessionEpoch) return@withLock DesktopCloudResult.Error("账号状态已变更")
        if (automatic && state.session?.syncEnabled != true) return@withLock DesktopCloudResult.Error("云同步已关闭")
        if (vaultPassphrase != null && (state.session?.vaultEnabled != true || vaultPassphrase.isBlank())) {
            return@withLock DesktopCloudResult.Error("请开启加密配置库并输入口令")
        }
        try {
            syncLocked(state, vaultPassphrase)
        } finally {
            if (state.isSignedIn && accountStore.current().syncStatus == DesktopSyncStatus.SYNCING) {
                withContext(NonCancellable) {
                    accountStore.setSyncStatus(state, state.syncStatus, state.lastError)
                }
            }
        }
    }

    private suspend fun syncLocked(
        state: DesktopAccountState,
        vaultPassphrase: String?,
    ): DesktopCloudResult<DesktopSyncOutcome> = withContext(Dispatchers.IO) {
        val session = state.session ?: return@withContext DesktopCloudResult.Error("请先登录 Wisp 账号")
        if (!state.isSignedIn) return@withContext DesktopCloudResult.Error("请先登录 Wisp 账号")
        val baseUrl = effectiveBaseUrl(state) ?: return@withContext DesktopCloudResult.Error("云服务暂未开放")
        if (accountStore.readAuthToken(state).isNullOrBlank()) {
            return@withContext DesktopCloudResult.Error("登录凭据已失效，请重新登录")
        }
        suspend fun fail(msg: String): DesktopCloudResult.Error {
            accountStore.setSyncStatus(state, DesktopSyncStatus.ERROR, msg)
            return DesktopCloudResult.Error(msg)
        }
        if (!accountStore.setSyncStatus(state, DesktopSyncStatus.SYNCING)) {
            return@withContext DesktopCloudResult.Error("账号状态已变更")
        }

        var remoteEnvelope = when (val pull = executeAuthed(state, "GET", "$baseUrl/v1/sync/state", null)) {
            is HttpOutcome.Success -> runCatching {
                WispJson.json.decodeFromString(SyncStateEnvelope.serializer(), pull.body)
            }.getOrNull() ?: return@withContext fail("服务器返回数据无效")
            is HttpOutcome.Failure -> return@withContext fail(pull.message)
        }
        if (state.lastSyncPayload?.isSupported() == false || !remoteEnvelope.payload.isSupported()) {
            return@withContext fail("服务器返回数据无效")
        }

        val now = clock()
        for (attempt in 0..1) {
            val expectedPolicy = policyStore.current()
            // Desktop does not own Android policies or scenes. A server rollback may have
            // removed records still present in our previous sync; never resurrect those.
            val localPayload = buildLocalPayload(expectedPolicy, state.lastSyncPayload, state.deviceId, now)
                .copy(androidAppPolicies = remoteEnvelope.payload.androidAppPolicies, scenes = remoteEnvelope.payload.scenes)
            val mergedResult = try {
                SyncMergeEngine.merge(localPayload, remoteEnvelope.payload)
            } catch (_: IllegalArgumentException) {
                return@withContext fail("服务器返回数据无效")
            }

            // Optional zero-knowledge E2EE subscription vault merge + encrypt
            var mergedVault: VaultPayload? = null
            var encryptedVault: EncryptedVaultBlob? = null
            if (!vaultPassphrase.isNullOrEmpty()) {
                val remoteVaultPayload = if (remoteEnvelope.vault != null) {
                    val decrypted = CloudVaultCrypto.decrypt(remoteEnvelope.vault!!, vaultPassphrase, session.accountId)
                        ?: return@withContext fail("加密配置库口令不正确")
                    val parsedVault = VaultPayload.decodeOrNull(decrypted)
                        ?: return@withContext fail("云端加密配置库格式不受支持")
                    parsedVault
                } else {
                    VaultPayload(updatedAtMs = 0L, profiles = emptyList())
                }
                val localVault = try {
                    vaultExportProvider() ?: VaultPayload()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@withContext fail("本地加密配置库读取失败")
                }
                if (!localVault.isSupported()) return@withContext fail("本地加密配置库格式不受支持")
                val combined = VaultMergeEngine.merge(localVault, remoteVaultPayload)
                val plainJson = WispJson.compact.encodeToString(VaultPayload.serializer(), combined)
                encryptedVault = runCatching {
                    CloudVaultCrypto.encrypt(plainJson, vaultPassphrase, session.accountId)
                }.getOrElse { return@withContext fail("加密配置库处理失败") }
                mergedVault = combined
            }

            currentCoroutineContext().ensureActive()
            val pushPayload = mergedResult.merged.copy(
                androidAppPolicies = remoteEnvelope.payload.androidAppPolicies,
                scenes = remoteEnvelope.payload.scenes,
            )
            val pushBody = WispJson.compact.encodeToString(
                SyncPushReq.serializer(),
                SyncPushReq(
                    payload = pushPayload,
                    vault = encryptedVault,
                    expectedRevision = remoteEnvelope.payload.revision,
                ),
            )
            when (val push = executeAuthed(state, "PUT", "$baseUrl/v1/sync/state", pushBody)) {
                is HttpOutcome.Success -> {
                    val resp = runCatching { WispJson.json.decodeFromString(SyncPushResp.serializer(), push.body) }.getOrNull()
                    if (resp == null || resp.revision !in 1 until Long.MAX_VALUE || resp.revision <= remoteEnvelope.payload.revision) {
                        return@withContext fail("服务器返回数据无效")
                    }
                    val nextRev = resp.revision
                    val syncedAt = resp.updatedAtMs.takeIf { it > 0L } ?: now
                    val finalPayload = pushPayload.copy(revision = nextRev, updatedAtMs = syncedAt)
                    val ok = applyMergedPayload(
                        merged = finalPayload,
                        policyStore = policyStore,
                        expected = expectedPolicy,
                        favoritesOnly = mergedResult.remoteChangesApplied == mergedResult.remoteFavoritesApplied,
                        commit = { accountStore.recordSyncComplete(nextRev, syncedAt, finalPayload, state, importPending = mergedVault != null) },
                    )
                    if (!ok) return@withContext fail("本地保存同步结果失败")
                    var importedProfiles = 0
                    val profiles = mergedVault?.profiles
                    try {
                        if (profiles != null) {
                            importedProfiles = importVaultProfiles(profiles, accountStore.state, {
                                it.sessionEpoch == state.sessionEpoch && it.session?.vaultEnabled == true
                            }, vaultImportHandler)
                            if (!accountStore.setSyncStatus(state, DesktopSyncStatus.SYNCED)) {
                                return@withContext DesktopCloudResult.Error("账号状态已变更")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@withContext fail("已同步规则，但加密配置库导入失败")
                    } finally {
                        // Favorites are UI state. A star from another PC must not restart the proxy.
                        val routingChanged = policyStore.current().copy(favoriteNodes = expectedPolicy.favoriteNodes) != expectedPolicy
                        if ((mergedResult.remoteChangesApplied > 0 && routingChanged) || importedProfiles > 0) {
                            withContext(NonCancellable) { runCatching { onLocalPolicySynced() } }
                        }
                    }
                    return@withContext DesktopCloudResult.Success(
                        DesktopSyncOutcome(
                            revision = nextRev,
                            remoteChangesApplied = mergedResult.remoteChangesApplied,
                            localChangesPushed = mergedResult.localOnlyChanges,
                            vaultSynced = encryptedVault != null,
                            vaultProfilesImported = importedProfiles,
                        ),
                    )
                }
                is HttpOutcome.Failure -> {
                    if (attempt == 0 && push.statusCode == 409 && !push.rawBody.isNullOrBlank()) {
                        val conflictState = runCatching {
                            WispJson.json.decodeFromString(SyncConflictResp.serializer(), push.rawBody).state
                        }.getOrNull()
                        if (conflictState != null && conflictState.payload.isSupported()) {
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

    private suspend fun executeAuthed(
        state: DesktopAccountState,
        method: String,
        url: String,
        bodyJson: String?,
    ): HttpOutcome {
        val token = accountStore.readAuthToken(state)
            ?: return HttpOutcome.Failure("登录凭据已失效，请重新登录", statusCode = 401)
        val first = executeRequest(method, url, bodyJson, token)
        if (first !is HttpOutcome.Failure || first.statusCode != 401) return first
        val refreshed = tryRefresh(state, failedToken = token) ?: return first
        if (accountStore.current().sessionEpoch != state.sessionEpoch) {
            return HttpOutcome.Failure("账号状态已变更", statusCode = 401)
        }
        return executeRequest(method, url, bodyJson, refreshed)
    }

    private suspend fun tryRefresh(state: DesktopAccountState, failedToken: String): String? = refreshMutex.withLock {
        val accountId = state.session?.accountId ?: return@withLock null
        val latest = accountStore.readAuthToken(state)
        if (!latest.isNullOrBlank() && latest != failedToken) return@withLock latest
        val baseUrl = effectiveBaseUrl(state) ?: return@withLock null
        val refreshToken = accountStore.readRefreshToken(state) ?: return@withLock null
        val body = WispJson.compact.encodeToString(RefreshReq.serializer(), RefreshReq(refreshToken))
        when (val res = executeRequest("POST", "$baseUrl/v1/auth/refresh", body, token = null)) {
            is HttpOutcome.Success -> {
                val parsed = runCatching { WispJson.json.decodeFromString(AuthResp.serializer(), res.body) }.getOrNull()
                if (parsed == null || parsed.accountId != accountId || parsed.token.isBlank() || parsed.refreshToken.isNullOrBlank()) {
                    return@withLock null
                }
                val saved = withContext(NonCancellable) {
                    accountStore.updateTokens(parsed.token, parsed.refreshToken, accountId, state)
                }
                if (!saved) return@withLock null
                parsed.token
            }
            is HttpOutcome.Failure -> null
        }
    }

    private sealed interface HttpOutcome {
        data class Success(val body: String) : HttpOutcome
        data class Failure(val message: String, val statusCode: Int = 0, val rawBody: String? = null) : HttpOutcome
    }

    private suspend fun executeRequest(
        method: String,
        url: String,
        bodyJson: String?,
        token: String?,
    ): HttpOutcome {
        currentCoroutineContext().ensureActive()
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "Wisp-Desktop/${DesktopUpdateChecker.CURRENT_VERSION}")
                .apply {
                    if (!token.isNullOrBlank()) header("Authorization", "Bearer $token")
                    when (method) {
                        "GET" -> get()
                        "DELETE" -> delete()
                        "PUT" -> put((bodyJson ?: "{}").toRequestBody(jsonMedia))
                        else -> post((bodyJson ?: "{}").toRequestBody(jsonMedia))
                    }
                }
                .build()
            val http = DesktopUpdateHttp(client, localMixedPortProvider(), systemProxyProvider)
            http.execute(req, allowRedirects = false) { resp ->
                val text = resp.body?.let { body ->
                    readUpdateNetwork { DesktopHttp.readLimitedText(body, 16L * 1024L * 1024L) }
                } ?: if (resp.body != null) return@execute HttpOutcome.Failure("服务器返回数据过大", statusCode = resp.code) else ""
                if (resp.isSuccessful) {
                    HttpOutcome.Success(text)
                } else {
                    val serverMsg = runCatching { WispJson.json.decodeFromString(ErrResp.serializer(), text) }
                        .getOrNull()?.let { it.message ?: it.error }?.takeIf { it.isNotBlank() }
                    HttpOutcome.Failure(serverMsg ?: "请求失败（HTTP ${resp.code}）", statusCode = resp.code, rawBody = text)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            HttpOutcome.Failure("无法连接云端服务器，请检查网络或地址")
        }
    }

    companion object {
        internal fun validNewPassword(value: String): Boolean = value.toByteArray(Charsets.UTF_8).size in 8..128

        private fun defaultHostName(): String =
            runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() }?.take(36)
                ?: "Windows PC"

        fun buildLocalPayload(
            policyState: DesktopPolicyState,
            previous: SyncPayload?,
            deviceId: String,
            nowMs: Long,
        ): SyncPayload {
            val prevRules = previous?.globalRules.orEmpty().associateBy { it.id }
            val curRuleIds = policyState.global.personalRules.mapTo(HashSet()) { it.id }
            val ruleRecords = buildList<SyncRecord<PersonalRule>> {
                for (r in policyState.global.personalRules) {
                    val prev = prevRules[r.id]
                    if (prev != null && !prev.deleted && prev.value == r) add(prev)
                    else add(SyncRecord(r.id, nowMs, deviceId, false, r))
                }
                for ((id, prev) in prevRules) {
                    if (id !in curRuleIds) add(if (prev.deleted) prev else SyncRecord(id, nowMs, deviceId, true, null))
                }
            }

            val prevWinApps = previous?.windowsAppPolicies.orEmpty().associateBy { it.id }
            val curWinApps = policyState.global.appPolicies.filterValues { PolicyTargets.isGlobalAllowed(it) }
            val winAppRecords = buildList<SyncRecord<String>> {
                for ((proc, target) in curWinApps) {
                    val prev = prevWinApps[proc]
                    if (prev != null && !prev.deleted && prev.value == target) add(prev)
                    else add(SyncRecord(proc, nowMs, deviceId, false, target))
                }
                for ((proc, prev) in prevWinApps) {
                    if (proc !in curWinApps) add(if (prev.deleted) prev else SyncRecord(proc, nowMs, deviceId, true, null))
                }
            }

            val prevAd = previous?.adSettings
            val adRecord = when {
                prevAd?.deleted == true && policyState.adSettings == AdSettings() -> prevAd
                prevAd != null && !prevAd.deleted && prevAd.value == policyState.adSettings -> prevAd
                prevAd == null && policyState.adSettings == AdSettings() -> null
                else -> SyncRecord("ad_settings", nowMs, deviceId, false, policyState.adSettings)
            }

            val prevGroups = previous?.customGroups.orEmpty().associateBy { it.id }
            val curGroupIds = policyState.customGroups.mapTo(HashSet()) { it.id }
            val groupRecords = buildList<SyncRecord<CustomGroupDef>> {
                for (g in policyState.customGroups) {
                    val prev = prevGroups[g.id]
                    if (prev != null && !prev.deleted && prev.value == g) add(prev)
                    else add(SyncRecord(g.id, nowMs, deviceId, false, g))
                }
                for ((id, prev) in prevGroups) {
                    if (id !in curGroupIds) add(if (prev.deleted) prev else SyncRecord(id, nowMs, deviceId, true, null))
                }
            }

            val prevServices = previous?.servicePolicies.orEmpty().associateBy { it.id }
            val curServices = policyState.servicePolicies.filterValues { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) }
            val serviceRecords = buildList<SyncRecord<ServicePolicy>> {
                for ((sid, sp) in curServices) {
                    val prev = prevServices[sid]
                    if (prev != null && !prev.deleted && prev.value == sp) add(prev)
                    else add(SyncRecord(sid, nowMs, deviceId, false, sp))
                }
                for ((sid, prev) in prevServices) {
                    if (sid !in curServices) add(if (prev.deleted) prev else SyncRecord(sid, nowMs, deviceId, true, null))
                }
            }

            val prevChains = previous?.proxyChains.orEmpty().associateBy { it.id }
            val curChainIds = policyState.proxyChains.mapTo(HashSet()) { it.id }
            val chainRecords = buildList<SyncRecord<ProxyChainDef>> {
                for (ch in policyState.proxyChains) {
                    val prev = prevChains[ch.id]
                    if (prev != null && !prev.deleted && prev.value == ch) add(prev)
                    else add(SyncRecord(ch.id, nowMs, deviceId, false, ch))
                }
                for ((id, prev) in prevChains) {
                    if (id !in curChainIds) add(if (prev.deleted) prev else SyncRecord(id, nowMs, deviceId, true, null))
                }
            }

            val prevRuleSets = previous?.customRuleSets.orEmpty().associateBy { it.id }
            val curRuleSets = policyState.customRuleSets.filter { it.profileId == null }
            val curRuleSetIds = curRuleSets.mapTo(HashSet()) { it.id }
            val ruleSetRecords = buildList<SyncRecord<SyncRuleSetDef>> {
                for (rs in curRuleSets) {
                    val def = SyncRuleSetDef.from(rs)
                    if (!def.isValid()) continue
                    val prev = prevRuleSets[rs.id]
                    if (prev != null && !prev.deleted && prev.value == def) add(prev)
                    else add(SyncRecord(rs.id, nowMs, deviceId, false, def))
                }
                for ((id, prev) in prevRuleSets) {
                    if (id !in curRuleSetIds) add(if (prev.deleted) prev else SyncRecord(id, nowMs, deviceId, true, null))
                }
            }

            val prevDns = previous?.dnsMappings.orEmpty().associateBy { it.id }
            val curDns = policyState.dnsMappings
            val dnsRecords = buildList<SyncRecord<String>> {
                for ((domain, upstream) in curDns) {
                    val prev = prevDns[domain]
                    if (prev != null && !prev.deleted && prev.value == upstream) add(prev)
                    else add(SyncRecord(domain, nowMs, deviceId, false, upstream))
                }
                for ((domain, prev) in prevDns) {
                    if (domain !in curDns) add(if (prev.deleted) prev else SyncRecord(domain, nowMs, deviceId, true, null))
                }
            }

            val prevFavs = SyncMergeEngine.mergeRecords(previous?.favoriteNodes.orEmpty(), emptyList()).first
                .associateBy { it.id }
            val curFavs = policyState.favoriteNodes
            val favRecords = (curFavs + prevFavs.keys).map { key ->
                val prev = prevFavs[key]
                val active = key in curFavs
                if (prev != null && active == (!prev.deleted && prev.value == true)) {
                    prev
                } else {
                    // A deliberate change must beat the observed record, even after clock skew
                    // or a re-star in the same millisecond as a tombstone.
                    val stamp = if (prev == null || prev.updatedAtMs < nowMs) nowMs
                    else prev.updatedAtMs.coerceAtMost(Long.MAX_VALUE - 1) + 1
                    SyncRecord(key, stamp, deviceId, !active, true.takeIf { active })
                }
            }

            return SyncPayload(
                schemaVersion = SyncPayload.SCHEMA_VERSION,
                revision = previous?.revision ?: 0L,
                updatedAtMs = nowMs,
                globalRules = ruleRecords,
                adSettings = adRecord,
                androidAppPolicies = previous?.androidAppPolicies.orEmpty(),
                windowsAppPolicies = winAppRecords,
                scenes = previous?.scenes.orEmpty(),
                customGroups = groupRecords,
                servicePolicies = serviceRecords,
                proxyChains = chainRecords,
                customRuleSets = ruleSetRecords,
                dnsMappings = dnsRecords,
                favoriteNodes = favRecords,
            )
        }

        suspend fun applyMergedPayload(
            merged: SyncPayload,
            policyStore: DesktopPolicyStore,
            expected: DesktopPolicyState = policyStore.current(),
            rollback: Boolean = false,
            favoritesOnly: Boolean = false,
            commit: suspend () -> Boolean = { true },
        ): Boolean {
            if (favoritesOnly) {
                val next = expected.copy(favoriteNodes = merged.activeFavoriteKeys())
                currentCoroutineContext().ensureActive()
                return withContext(NonCancellable) { policyStore.replaceState(expected, next, commit) }
            }
            val ruleOrder = expected.global.personalRules.withIndex().associate { it.value.id to it.index }
            val mergedRules = merged.globalRules.filterNot { it.deleted }.mapNotNull { it.value }
                .sortedBy { ruleOrder[it.id] ?: Int.MAX_VALUE }
            val mergedWinApps = merged.windowsAppPolicies
                .filter { !it.deleted && !it.value.isNullOrBlank() && PolicyTargets.isGlobalAllowed(it.value!!) }
                .associate { it.id to it.value!! }
            val mergedAds = when {
                merged.adSettings?.deleted == true -> AdSettings()
                merged.adSettings != null -> merged.adSettings?.value ?: AdSettings()
                rollback -> AdSettings()
                else -> expected.adSettings
            }
            val mergedGroups = if (merged.schemaVersion >= 2 || merged.customGroups.isNotEmpty()) {
                merged.customGroups.filter { !it.deleted && it.value != null }.mapNotNull { it.value }
            } else expected.customGroups
            val mergedServices = if (merged.schemaVersion >= 2 || merged.servicePolicies.isNotEmpty()) {
                merged.servicePolicies
                    .filter { !it.deleted && it.value != null }
                    .mapNotNull { rec -> rec.value?.takeIf { !it.isActive || PolicyTargets.isGlobalAllowed(it.target) }?.let { rec.id to it } }
                    .toMap()
            } else expected.servicePolicies
            val mergedChains = if (merged.schemaVersion >= 2 || merged.proxyChains.isNotEmpty()) {
                merged.proxyChains.filter { !it.deleted && it.value != null }.mapNotNull { it.value }
            } else expected.proxyChains
            val existingRuleSetsById = expected.customRuleSets.associateBy { it.id }
            val mergedRuleSets = if (merged.customRuleSets.isNotEmpty() || rollback) {
                val syncedGlobals = merged.customRuleSets
                    .filter { !it.deleted && it.value != null && it.value!!.isValid() }
                    .mapNotNull { rec -> rec.value?.toCustomRuleSet(existingRuleSetsById[rec.id]) }
                val localOnly = expected.customRuleSets.filter { it.profileId != null || !SyncRuleSetDef.from(it).isValid() }
                if (syncedGlobals.any { global -> localOnly.any { it.id == global.id } }) return false
                syncedGlobals + localOnly
            } else expected.customRuleSets
            val mergedDns = if (merged.dnsMappings.isNotEmpty() || rollback) {
                merged.dnsMappings
                    .filter { !it.deleted && !it.value.isNullOrBlank() }
                    .associate { it.id to it.value!! }
            } else expected.dnsMappings
            val mergedFavs = if (merged.favoriteNodes.isNotEmpty() || rollback) {
                merged.activeFavoriteKeys()
            } else expected.favoriteNodes

            val next = expected.copy(
                global = expected.global.copy(personalRules = mergedRules, appPolicies = mergedWinApps),
                adSettings = mergedAds,
                customGroups = mergedGroups,
                servicePolicies = mergedServices,
                proxyChains = mergedChains,
                customRuleSets = mergedRuleSets,
                dnsMappings = mergedDns,
                favoriteNodes = mergedFavs,
            )
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                policyStore.replaceState(expected, next, commit)
            }
        }
    }
}
