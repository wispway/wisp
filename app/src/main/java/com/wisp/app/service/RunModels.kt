package com.wisp.app.service

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.corebridge.CoreGroup
import com.wisp.app.corebridge.CoreGroupItem
import com.wisp.app.corebridge.CoreStatus
import com.wisp.app.data.CompiledRuntime
import com.wisp.app.service.network.RecoveryUiState
import com.wisp.core.compile.EffectiveSettings
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.EffectivePolicy
import com.wisp.core.compile.ProxyMode
import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.Codes
import com.wisp.core.model.Diagnostic

enum class ConnPhase { DISCONNECTED, CONNECTING, CONNECTED }

fun ProxyMode.label(): String = when (this) {
    ProxyMode.RULE -> "规则"
    ProxyMode.GLOBAL -> "全局"
    ProxyMode.DIRECT -> "直连"
}

data class UiError(
    val code: String,
    val title: String,
    val hint: String,
    val detail: String? = null,
)

object ErrorCatalog {
    fun describe(code: String, raw: String? = null): UiError {
        val mapped = when (code) {
            Codes.E_APP_001 -> UiError(code, "请选择要代理的应用", "仅代理所选应用模式至少需选 1 个可用应用")
            Codes.E_APP_002 -> UiError(code, "需要 VPN 授权", "请在系统弹窗中允许创建 VPN 连接")
            Codes.E_APP_003 -> UiError(code, "配置保存失败", "请重试，或检查配置与日志")
            Codes.E_APP_004 -> UiError(code, "旧配置未能恢复", "已断开连接，请检查配置与权限后重试")
            Codes.E_CORE_001 -> UiError(code, "内核启动失败", "请重试，若持续失败请查看日志")
            Codes.E_CORE_002 -> UiError(code, "内核拒绝该配置", "请检查或更新配置后重试")
            Codes.E_CORE_003 -> UiError(code, "创建 VPN 通道失败", "可能被系统或其他 VPN 阻止，请重试")
            Codes.E_CORE_004 -> UiError(code, "测速不可用", "请先连接代理后再测速")
            Codes.E_CORE_005 -> UiError(code, "连接超时", "15 秒内未就绪，请检查网络与权限")
            Codes.E_CORE_006 -> UiError(code, "切换失败", "已保留原配置与运行状态，请稍后重试")
            Codes.E_CORE_007 -> UiError(code, "关闭连接失败", "该连接可能已结束")
            Codes.E_SUB_001 -> UiError(code, "订阅更新超时", "请检查网络后重试，原配置不变")
            Codes.E_SUB_002 -> UiError(code, "订阅服务器异常", "请检查订阅地址或稍后重试，原配置不变")
            Codes.E_SUB_003 -> UiError(code, "订阅内容过大", "超过 10 MB 上限，原配置不变")
            Codes.E_SUB_004 -> UiError(code, "订阅内容为空", "服务器返回空内容，原配置不变")
            Codes.E_SUB_005 -> UiError(code, "订阅下载失败", "无法访问订阅地址，原配置不变")
            Codes.E_SUB_EXPIRED -> UiError(code, "订阅已到期", "请续费后重新更新，原配置不变")
            Codes.E_SUB_EXHAUSTED -> UiError(code, "订阅流量已用尽", "请重置流量或续费后更新，原配置不变")
            Codes.E_SUB_EMPTY_NODES -> UiError(code, "订阅暂无可用节点", "服务器未返回可用代理节点，原配置不变")
            Codes.E_SUB_FILTERED -> UiError(code, "全部节点已被过滤", "请调整节点过滤关键词")
            Codes.E_SUB_HTML -> UiError(code, "订阅返回了网页内容", "地址可能已失效或需要验证，原配置不变")
            Codes.E_SUB_AUTH -> UiError(code, "订阅地址已失效", "服务器拒绝访问或链接已失效，原配置不变")
            Codes.E_SUB_SERVER_MSG -> UiError(code, "订阅服务返回提示", "原配置保持不变")
            Codes.E_IMPORT_001, Codes.E_IMPORT_002 -> UiError(code, "无法解析配置", "请检查内容格式")
            else -> if (code.startsWith("E-VALIDATE-")) {
                UiError(code, "配置校验未通过", "请检查配置内容")
            } else {
                UiError(code, "操作失败", "请稍后重试或查看日志")
            }
        }
        return mapped.copy(detail = raw?.takeIf { it.isNotBlank() }?.let(com.wisp.app.data.Redactor::sanitize))
    }
}

/** In-place state of a manual subscription update (PRD §3.3). Failure keeps the last success time. */
data class UpdateUi(
    val profileId: String,
    val busy: Boolean = false,
    /** null while busy; true on success; false on failure. */
    val ok: Boolean? = null,
    val resourceRetry: Boolean = false,
    val error: UiError? = null,
    val partial: Boolean = false,
    /** Background (auto) update result: shown in profile details, never spins the manual button. */
    val background: Boolean = false,
    /** Add/remove/change summary of this update, compared with the previously applied revision. */
    val changes: ChangeSummary? = null,
) {
    val failureText: String get() = when {
        error?.code == Codes.E_APP_004 -> "恢复失败，已断开连接"
        error?.code == Codes.E_VALIDATE_004 && !error.detail.isNullOrBlank() -> "${error.detail}，已保留原配置"
        error?.code == Codes.E_SUB_SERVER_MSG && !error.detail.isNullOrBlank() -> "${error.detail}，已保留原配置"
        error?.code == Codes.E_SUB_EMPTY_NODES && !error.detail.isNullOrBlank() -> "${error.detail}，已保留原配置"
        error?.code == Codes.E_SUB_FILTERED -> "全部节点已被过滤，请调整过滤条件"
        error != null -> "${error.title}，已保留原配置"
        else -> "部分资源仍不可用"
    }
}

data class RunState(
    val phase: ConnPhase = ConnPhase.DISCONNECTED,
    /** Device-selected mode (persisted in preferences). */
    val mode: ProxyMode = ProxyMode.RULE,
    /** Mode of the active/connecting session when one exists. */
    val activeMode: ProxyMode? = null,
    val runningProfileId: String? = null,
    val runningProfileName: String? = null,
    val groups: List<CoreGroup> = emptyList(),
    val outbounds: List<CoreGroupItem> = emptyList(),
    val runtimeWarnings: List<Diagnostic> = emptyList(),
    val startedAtMs: Long? = null,
    val error: UiError? = null,
    val banner: String? = null,
    /** Settings that would be used if connecting right now with the selected profile. */
    val desiredEffective: EffectiveSettings? = null,
    /** Settings currently applied to the running session. */
    val appliedEffective: EffectiveSettings? = null,
    val appliedPolicy: EffectivePolicy? = null,
    /** Latest manual subscription update attempt, kept for in-place feedback and retry. */
    val updates: Map<String, UpdateUi> = emptyMap(),
    /** True when policy edits were saved while connected and have not been reloaded yet. */
    val policyDirty: Boolean = false,
    /** True when local node parameter edits were saved while connected and need a reload. */
    val nodeDirty: Boolean = false,
    /** Live network recovery & per-network scheme state (CONTRACT §11 A). */
    val recovery: RecoveryUiState = RecoveryUiState(),
    /** In-session generation watermark (`packageName -> generation`) when an app policy applied live. */
    val appPolicyAppliedGen: Map<String, Int> = emptyMap(),
    /** Personal, temporary and ad rules can affect any package, including unattributed requests. */
    val rulesAppliedGen: Int? = null,
    /** Epoch millis when a temporary proxy pause auto-resumes; null when not paused. */
    val pausedUntilMs: Long? = null,
    val pauseProfileName: String? = null,
    /** Shown on Home when a subscription update removes the user's previously active node. */
    val missingNodeNotice: com.wisp.app.data.MissingNodeNotice? = null,
    /** Currently matched network automation scene (v1.3.0), null when none matched or automation off. */
    val activeSceneId: String? = null,
    val activeSceneName: String? = null,
    val activeSceneLanOverride: Boolean? = null,
    /** The scheme to use when returning from a global-mode scene to rules. */
    val activeScheme: String? = null,
    /** True while user temporarily overrode the active scene on the current network; clears on leave. */
    val activeSceneOverridden: Boolean = false,
    /** Non-intrusive fallback notice when a scene's bound node disappeared. */
    val activeSceneNotice: String? = null,
    /** v1.6.0: attached cross-profile nodes resolved for the active session, plus any missing-node warnings. */
    val activeAttachedNodes: AttachedNodeResolution = AttachedNodeResolution(),
    val missingAttachedNotice: String? = null,
    /** v1.10.0: resolved autonomous cross-subscription custom strategy groups in the active session. */
    val activeCustomGroups: com.wisp.core.policy.CustomGroupResolution = com.wisp.core.policy.CustomGroupResolution(),
    /** v1.11.0: resolved two-hop visual proxy chains in the active session. */
    val activeProxyChains: com.wisp.core.policy.ProxyChainResolution = com.wisp.core.policy.ProxyChainResolution(),
) {
    val isPaused: Boolean get() = phase == ConnPhase.DISCONNECTED && pausedUntilMs != null
    fun policyGeneration(pkg: String?): Int? = pkg?.let { appPolicyAppliedGen[it] } ?: rulesAppliedGen
}

/** Publish the exact snapshot accepted by the kernel, never a candidate or the previous profile. */
internal fun RunState.withAppliedRuntime(runtime: CompiledRuntime): RunState = copy(
    appliedPolicy = runtime.appliedPolicy,
    runtimeWarnings = runtime.warnings,
    activeAttachedNodes = runtime.attachedNodes,
    activeCustomGroups = runtime.customGroups,
    activeProxyChains = runtime.proxyChains,
    missingAttachedNotice = when {
        activeMode != ProxyMode.RULE -> null
        // Keep “知道了” dismissed across unrelated edits, not across profiles or newly missing nodes.
        appliedPolicy != null && runningProfileId == runtime.appliedConfig.id &&
            activeAttachedNodes.missing == runtime.attachedNodes.missing -> missingAttachedNotice
        else -> formatMissingAttachedNotice(runtime.attachedNodes)
    },
    policyDirty = false,
    nodeDirty = false,
)

private fun formatMissingAttachedNotice(res: AttachedNodeResolution): String? {
    if (res.missing.isEmpty()) return null
    val rejectCount = res.missing.count { it.ref.onMissing == com.wisp.core.policy.AttachedMissingPolicy.REJECT }
    if (res.missing.size == 1) {
        val first = res.missing.first()
        val tail = if (rejectCount == 1) "相关流量已按防泄漏策略拒绝" else "相关规则已安全回退默认代理"
        return "附加节点「${first.label}」已失效（${first.reason}），$tail"
    }
    return when {
        rejectCount == res.missing.size -> "${res.missing.size} 个附加节点已失效，相关流量已按防泄漏策略拒绝"
        rejectCount > 0 -> "${res.missing.size} 个附加节点已失效（含 $rejectCount 个防泄漏节点已拒绝连接）"
        else -> "${res.missing.size} 个附加节点已失效，相关规则已安全回退默认代理"
    }
}

data class ConnectionUi(
    val id: String,
    val destination: String,
    val network: String,
    val protocol: String,
    val rule: String,
    val outbound: String,
    val chain: List<String>,
    val upload: Long,
    val download: Long,
    val createdAtMs: Long,
    /** Confirmed package names from the kernel processInfo event; empty = unknown. */
    val packageNames: List<String> = emptyList(),
    /** Kernel event's sniffed/real domain (blank when connecting by raw IP). */
    val domain: String = "",
    /** Raw event destination (ip:port or domain:port), kept distinct from Fake-IP mapping. */
    val destinationAddress: String = "",
    /** Raw event source (ip:port). */
    val source: String = "",
    /** Non-zero when closed within the current session's in-memory recent window; 0 = active. */
    val closedAtMs: Long = 0L,
    /** Monotonic soft-reload generation within the current VPN session (avoids wall-clock skew). */
    val sessionGeneration: Int = 0,
) {
    val isActive: Boolean get() = closedAtMs <= 0L
}

fun CoreConnection.toUi(): ConnectionUi = ConnectionUi(
    id = id,
    destination = domain.ifBlank { destination }.ifBlank { "未知" },
    network = network,
    protocol = protocol,
    rule = rule.ifBlank { "未知" },
    outbound = outbound,
    chain = chain,
    upload = upload,
    download = download,
    createdAtMs = createdAtMs,
    packageNames = packageNames,
    domain = domain,
    destinationAddress = destination,
    source = source,
    closedAtMs = closedAtMs,
)

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "0 B"
    val kb = 1024.0
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= kb && idx < units.lastIndex) {
        value /= kb
        idx++
    }
    return if (idx == 0) "${bytes} B" else String.format(java.util.Locale.US, "%.1f %s", value, units[idx])
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0)) / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%02d:%02d", m, s)
}
