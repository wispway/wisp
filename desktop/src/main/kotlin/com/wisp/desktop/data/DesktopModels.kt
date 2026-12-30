package com.wisp.desktop.data

import com.wisp.core.compile.Compiler
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.compile.PerAppMode
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.NodeRenameRule
import com.wisp.core.parse.SubscriptionQuota
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.Scheme
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.sync.SyncPayload
import kotlinx.serialization.Serializable

@Serializable
enum class TrayStyle { PANEL, MENU }

@Serializable
data class DesktopSettings(
    val darkTheme: Boolean? = null,
    val accentTheme: String = ACCENT_BLUE,
    val language: String = LANG_SYSTEM,
    val mode: ProxyMode = ProxyMode.RULE,
    val routingScheme: String = Scheme.SMART,
    val systemProxy: Boolean = true,
    val tunEnabled: Boolean = false,
    val mixedPort: Int = 7890,
    val allowLan: Boolean = false,
    val fakeIp: Boolean = true,
    val directDns: String = "223.5.5.5",
    val remoteDoh: String = "https://1.1.1.1/dns-query",
    val tunStack: String = EffectiveSettings.TUN_STACK_GVISOR,
    val tunStackMigratedV291: Boolean = false,
    val tunMtu: Int = 1500,
    val ipv6Enabled: Boolean = false,
    val logLevel: String = "info",
    val minimizeToTray: Boolean = true,
    val trayStyle: TrayStyle = TrayStyle.PANEL,
    val startOnBoot: Boolean = false,
    val autoRefreshHours: Int = 0,
    val singBoxPath: String? = null,
    val lastSeenWelcomeVersion: String? = null,
    val hotkeysEnabled: Boolean = false,
    val hotkeyToggleProxy: String = "Ctrl+Alt+P",
    val hotkeyCycleMode: String = "Ctrl+Alt+M",
    val hotkeyToggleWindow: String = "Ctrl+Alt+W",
    val networkScenesEnabled: Boolean = false,
    val wifiModeRules: Map<String, ProxyMode> = emptyMap(),
    val ethernetMode: ProxyMode? = null,
    val processProxyMode: PerAppMode = PerAppMode.ALL,
    val allowProcesses: List<String> = emptyList(),
    val disallowProcesses: List<String> = emptyList(),
    val dismissedAnnouncementKeys: Set<String> = emptySet(),
    val autoFailover: Boolean = false,
    val autoConnectOnLaunch: Boolean = false,
    val autoRecoverOnWake: Boolean = true,
    val systemProxyBypass: String = "",
    val probeUrl: String = Compiler.DEFAULT_URLTEST_URL,
    val expertMode: Boolean = false,
    val sniffTimeoutMs: Int = EffectiveSettings.DEFAULT_SNIFF_TIMEOUT_MS,
    val fakeIpInet4Range: String = EffectiveSettings.DEFAULT_FAKEIP_RANGE,
) {
    internal fun processScope(mode: PerAppMode): List<String> {
        val names = if (mode == PerAppMode.ALLOW) allowProcesses else disallowProcesses
        return names.mapNotNull(::windowsProcessName).distinct()
    }

    companion object {
        const val ACCENT_BLUE = "blue"
        const val ACCENT_CYAN = "cyan"
        const val ACCENT_SLATE = "slate"
        const val ACCENT_AMBER = "amber"

        const val LANG_SYSTEM = "system"
        const val LANG_ZH = "zh"
        const val LANG_EN = "en"

        val ACCENT_THEMES = listOf(
            ACCENT_BLUE to "钴蓝",
            ACCENT_CYAN to "清青",
            ACCENT_SLATE to "石墨",
            ACCENT_AMBER to "暖琥珀",
        )
    }
}

@Serializable
data class DesktopProfileOverride(
    val filterInfoNodes: Boolean = false,
    val excludeKeywords: List<String> = emptyList(),
    val excludeRegex: String = "",
    val renameRules: List<NodeRenameRule> = emptyList(),
    val extraRulesText: String = "",
) {
    val isActive: Boolean
        get() = filterInfoNodes || excludeKeywords.isNotEmpty() || excludeRegex.isNotBlank() || renameRules.isNotEmpty() || extraRulesText.isNotBlank()
}

@Serializable
data class DesktopProfileMeta(
    val id: String,
    val name: String,
    val sourceUrl: String? = null,
    val updatedAtMs: Long = 0L,
    val nodeCount: Int = 0,
    val selections: Map<String, String> = emptyMap(),
    val configVersion: String? = null,
    val vaultId: String? = null,
    val quota: SubscriptionQuota? = null,
    val override: DesktopProfileOverride = DesktopProfileOverride(),
    val importWarnings: List<String> = emptyList(),
)

data class LoadedDesktopProfile(
    val meta: DesktopProfileMeta,
    val config: WispConfig,
)

data class DesktopProfileState(
    val profiles: List<DesktopProfileMeta> = emptyList(),
    val activeProfileId: String? = null,
    val activeProfile: LoadedDesktopProfile? = null,
)

// Both the activity inspector and manual editor create Windows basename rules.
internal fun windowsProcessName(value: String): String? = value.trim().takeIf { name ->
    name.length in 1..255 && name != "未知进程" && !name.endsWith('.') &&
        name.none { it < ' ' || it in "<>:\"/\\|?*" }
}

@Serializable
data class DesktopPolicyState(
    val global: ProfilePolicy = ProfilePolicy(),
    val adSettings: AdSettings = AdSettings(),
    val customGroups: List<CustomGroupDef> = emptyList(),
    val servicePolicies: Map<String, ServicePolicy> = emptyMap(),
    val proxyChains: List<ProxyChainDef> = emptyList(),
    val customRuleSets: List<CustomRuleSet> = emptyList(),
    val dnsMappings: Map<String, String> = emptyMap(),
    val favoriteNodes: Set<String> = emptySet(),
) {
    internal fun withFavoriteToggled(key: String): DesktopPolicyState = copy(
        favoriteNodes = if (key in favoriteNodes) favoriteNodes - key else favoriteNodes + key,
    )
    internal fun withServiceTarget(id: String, target: String): DesktopPolicyState {
        val policy = (servicePolicies[id] ?: ServicePolicy(id)).copy(target = target)
        val services = if (policy == ServicePolicy(id)) servicePolicies - id else servicePolicies + (id to policy)
        return copy(servicePolicies = services)
    }

    // Mirror Android's deletion semantics for references that can arrive via cloud sync.
    internal fun withoutGroup(id: String): DesktopPolicyState {
        if (customGroups.none { it.id == id }) return this
        return copy(
            customGroups = customGroups.filterNot { it.id == id }.mapIndexed { index, group ->
                group.copy(order = index, nestedGroupIds = group.nestedGroupIds.filterNot { it == id },
                    selectedMemberTag = group.selectedMemberTag?.takeUnless { it == id })
            },
            proxyChains = proxyChains.map { chain ->
                val depends = listOf(chain.front, chain.exit).any { it.kind == ChainHopKind.CUSTOM_GROUP && it.groupId == id }
                if (depends) chain.copy(enabled = false) else chain
            },
            servicePolicies = clearTarget(id, PolicyTargets.group(id)),
        )
    }

    internal fun withoutChain(id: String): DesktopPolicyState {
        if (proxyChains.none { it.id == id }) return this
        return copy(
            proxyChains = proxyChains.filterNot { it.id == id }.mapIndexed { index, chain -> chain.copy(order = index) },
            customGroups = customGroups.map { group ->
                group.copy(chainIds = group.chainIds.filterNot { it == id },
                    selectedMemberTag = group.selectedMemberTag?.takeUnless { it == id })
            },
            servicePolicies = clearTarget(id, PolicyTargets.chain(id)),
        )
    }

    private fun clearTarget(id: String, target: String) = servicePolicies.mapValues { (_, policy) ->
        if (policy.target == target || policy.target == id) policy.copy(target = SERVICE_FOLLOW) else policy
    }
}

@Serializable
data class DesktopDeviceSession(
    val deviceId: String = "",
    val name: String = "",
    val platform: String = "windows",
    val lastSeenAtMs: Long = 0L,
    val current: Boolean = false,
)

@Serializable
data class DesktopAccountSession(
    val accountId: String = "",
    val username: String = "",
    val email: String? = null,
    val avatarUrl: String? = null,
    val role: String = "user",
    val createdAtMs: Long = 0L,
    val syncEnabled: Boolean = true,
    val vaultEnabled: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastSyncRevision: Long = 0L,
    val devices: List<DesktopDeviceSession> = emptyList(),
    val serverUrl: String? = null,
    val hasPassword: Boolean = true,
    val oauthProviders: List<String> = emptyList(),
)

enum class DesktopSyncStatus { IDLE, SYNCING, SYNCED, ERROR }

data class DesktopAccountState(
    val deviceId: String = "",
    val customServerUrl: String? = null,
    val session: DesktopAccountSession? = null,
    val lastSyncPayload: SyncPayload? = null,
    val syncStatus: DesktopSyncStatus = DesktopSyncStatus.IDLE,
    val lastError: String? = null,
    internal val sessionEpoch: Long = 0L,
) {
    val isSignedIn: Boolean get() = session != null && session.accountId.isNotBlank()
}

enum class EnginePhase { STOPPED, STARTING, RUNNING, STOPPING, ERROR }

data class TrafficSample(
    val downBps: Long,
    val upBps: Long,
)

data class LiveConnection(
    val id: String,
    val process: String,
    val processPath: String = "",
    val host: String,
    val port: String,
    val network: String,
    val rule: String,
    val rulePayload: String,
    val chains: List<String>,
    val downloadBytes: Long,
    val uploadBytes: Long,
    val startEpochMs: Long,
    val destinationIp: String = "",
    val displayChains: List<String> = chains,
) {
    val outbound: String get() = chains.firstOrNull().orEmpty().ifBlank { "direct" }
    val displayOutbound: String get() = displayChains.firstOrNull().orEmpty().ifBlank { outbound }
    val isDirect: Boolean get() = outbound.equals("direct", ignoreCase = true)
    val isReject: Boolean get() = outbound.equals("reject", ignoreCase = true) || outbound.equals("block", ignoreCase = true)
}

data class ConnectivityProbe(
    val name: String,
    val url: String,
    val latencyMs: Int? = null,
    val testing: Boolean = false,
    val failed: Boolean = false,
)

data class EgressInfo(
    val ip: String = "",
    val countryCode: String = "",
    val org: String = "",
)

data class DnsLogEntry(
    val id: Long,
    val timeMs: Long,
    val domain: String,
    val recordType: String = "A",
    val answer: String = "",
    val upstream: String = "",
)

data class TrafficRankEntry(
    val name: String,
    val bytes: Long,
    val connections: Int,
    val processPath: String = "",
)

data class DesktopRuntimeState(
    val phase: EnginePhase = EnginePhase.STOPPED,
    val startedAtMs: Long = 0L,
    val lastError: String? = null,
    val errorSequence: Long = 0L,
    val failoverNotice: String? = null,
    val failoverSequence: Long = 0L,
    val downBps: Long = 0L,
    val upBps: Long = 0L,
    val trafficHistory: List<TrafficSample> = emptyList(),
    val totalDownloadBytes: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val proxyBytes: Long = 0L,
    val directBytes: Long = 0L,
    val blockedCount: Int = 0,
    val coreMemoryBytes: Long = 0L,
    val connections: List<LiveConnection> = emptyList(),
    val recentHistory: List<LiveConnection> = emptyList(),
    val dnsLogs: List<DnsLogEntry> = emptyList(),
    val processRanking: List<TrafficRankEntry> = emptyList(),
    val hostRanking: List<TrafficRankEntry> = emptyList(),
    val nodeDelays: Map<String, Int> = emptyMap(), // -1 = timeout/error
    val testingNodes: Boolean = false,
    val testingNodeIds: Set<String> = emptySet(),
    val testProgress: Float = 0f,
    val probes: List<ConnectivityProbe> = defaultProbes(),
    val egress: EgressInfo = EgressInfo(),
    val singBoxVersion: String = "1.14.10",
    val singBoxFound: Boolean = false,
    val tunServiceInstalled: Boolean = false,
    val compileWarnings: List<String> = emptyList(),
    val temporaryRules: List<com.wisp.core.policy.TemporaryException> = emptyList(),
    val logs: List<String> = emptyList(),
) {
    val isRunning: Boolean get() = phase == EnginePhase.RUNNING
    val isBusy: Boolean get() = phase == EnginePhase.STARTING || phase == EnginePhase.STOPPING

    companion object {
        fun defaultProbes(): List<ConnectivityProbe> = listOf(
            ConnectivityProbe("Google", "https://www.gstatic.com/generate_204"),
            ConnectivityProbe("GitHub", "https://github.com/favicon.ico"),
            ConnectivityProbe("OpenAI", "https://api.openai.com"),
            ConnectivityProbe("YouTube", "https://www.youtube.com/generate_204"),
        )
    }
}
