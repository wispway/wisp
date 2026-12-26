package com.wisp.app.feature.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.SiteDiagnosisContext
import com.wisp.app.data.SiteDiagnosisReport
import com.wisp.app.data.SiteDiagnosisStep
import com.wisp.app.data.SiteDiagnostics
import com.wisp.app.data.SiteStepStatus
import com.wisp.app.feature.proxy.DefaultProxyPicker
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.ChoiceChip
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.Panel
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.SmallSpinner
import com.wisp.app.ui.StatusDot
import com.wisp.app.ui.StatusPill
import com.wisp.app.ui.StatusTone
import com.wisp.app.ui.WispSearchField
import com.wisp.app.ui.WispType
import com.wisp.core.model.RuleTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyScope
import com.wisp.core.policy.PolicyTargetKind
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.parseIpAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/** Shared in-memory recent diagnosed domains (max 3) so users can re-verify in 1 tap. */
private val recentDiagnosedHosts = mutableStateListOf<String>()

private fun rememberRecentHost(host: String) {
    recentDiagnosedHosts.remove(host)
    recentDiagnosedHosts.add(0, host)
    while (recentDiagnosedHosts.size > 3) recentDiagnosedHosts.removeAt(recentDiagnosedHosts.lastIndex)
}

internal suspend fun AppGraph.runSiteDiagnosis(
    rawHost: String,
    profileIdOverride: String? = null,
    appPackage: String? = null,
): SiteDiagnosisReport? {
    val host = SiteDiagnostics.normalizeHost(rawHost) ?: return null
    val activeCtx = controller.activeRoutingContext()
    val targetProfileId = profileIdOverride ?: activeCtx?.profileId ?: repository.index.value.currentId ?: return null
    val useLive = activeCtx != null && activeCtx.profileId == targetProfileId
    val initialProfile = repository.index.value.profiles.firstOrNull { it.id == targetProfileId } ?: return null
    val policyState = policyStore.current()
    val tempRules = temporaryRuleStore.activeFor(targetProfileId)

    val ctx = if (useLive) {
        val live = activeCtx!!
        SiteDiagnosisContext(
            profileId = live.profileId,
            config = live.config,
            liveSession = true,
            contextLabel = if (!live.sceneName.isNullOrBlank()) "当前连接（${live.sceneName}）" else "当前连接",
            mode = live.mode,
            scheme = live.scheme,
            policy = policyState.policyFor(live.profileId),
            globalPolicy = policyState.global,
            adSettings = policyState.adSettings,
            customRuleSets = policyState.customRuleSetsFor(live.profileId),
            temporaryRules = tempRules,
            sceneAppOverrides = live.sceneAppOverrides,
            sceneName = live.sceneName,
            effectiveSettings = live.effectiveSettings,
            appliedPolicy = live.appliedPolicy,
            selections = live.selections,
            kernelGroups = live.kernelGroups,
            appPackage = appPackage,
            attachedNodes = live.attachedNodes,
            customGroups = controller.state.value.activeCustomGroups,
            servicePolicies = policyState.activeServicePolicies(targetProfileId),
            proxyChains = controller.state.value.activeProxyChains,
        )
    } else {
        val preview = controller.computePreviewFor(targetProfileId) ?: return null
        val bindings = policyState.remapNodeIds(targetProfileId, preview.remappedNodeIds)
        val (previewCustomGroups, previewChains) = repository.resolveOrchestration(
            preview.profileId, preview.config, bindings.customGroups, bindings.proxyChains,
        )
        SiteDiagnosisContext(
            profileId = preview.profileId,
            config = preview.config,
            liveSession = false,
            contextLabel = preview.contextLabel,
            mode = preview.mode,
            scheme = preview.scheme,
            policy = bindings.policyFor(preview.profileId),
            globalPolicy = policyState.global,
            adSettings = policyState.adSettings,
            customRuleSets = bindings.customRuleSetsFor(preview.profileId),
            temporaryRules = tempRules,
            sceneAppOverrides = preview.sceneAppOverrides,
            sceneName = preview.sceneName,
            effectiveSettings = preview.effectiveSettings,
            appliedPolicy = null,
            selections = preview.selections,
            kernelGroups = emptyList(),
            appPackage = appPackage,
            attachedNodes = preview.attachedNodes,
            customGroups = previewCustomGroups,
            servicePolicies = bindings.activeServicePolicies(targetProfileId),
            proxyChains = previewChains,
        )
    }

    // Never publish a result or credit a node from a superseded VPN session or revision.
    fun checkRouting() {
        val current = controller.activeRoutingContext()
        val profile = repository.index.value.profiles.firstOrNull { it.id == targetProfileId }
        check(profile?.revision == initialProfile.revision && controller.state.value.phase != ConnPhase.CONNECTING)
        if (useLive) {
            check(current != null && current.copy(kernelGroups = activeCtx.kernelGroups) == activeCtx)
        } else {
            check(current?.profileId != targetProfileId && profile?.pendingUpdate?.revision == initialProfile.pendingUpdate?.revision)
            check(profileIdOverride != null || repository.index.value.currentId == targetProfileId)
        }
    }
    checkRouting()
    val result = SiteDiagnostics.diagnose(
        rawHost = host,
        ctx = ctx,
        directProbe = { url, ip ->
            checkRouting()
            nodeProbe.fetchDirect(url, timeoutMs = 5_000L, maxBodyBytes = 0, connectIp = ip)
        },
        proxyProbe = { nodeId, url, ip ->
            checkRouting()
            nodeProbe.fetch(nodeId, url, timeoutMs = 6_000L, maxBodyBytes = 0, connectIp = ip)
        },
    ) ?: return null
    checkRouting()
    if (useLive) {
        val groups = controller.activeRoutingContext()?.kernelGroups.orEmpty()
        val chain = SiteDiagnostics.resolveTargetChain(ctx.config, result.target, groups, ctx.selections)
        check(chain.leafNodeId == result.resolvedNodeId && chain.isDirect == result.isDirect)
    }
    val nodeId = result.resolvedNodeId
    val latency = result.proxyLatencyMs
    if (nodeId != null && latency != null) {
        scope.launch { nodeQualityStore.record(targetProfileId, nodeId, ok = true, latencyMs = latency) }
    }
    return result
}

private suspend fun AppGraph.applyDomainRouteOverride(
    profileId: String,
    host: String,
    target: String,
): com.wisp.app.service.policy.PolicyTransactionCoordinator.Outcome {
    val isIp = parseIpAddress(host) != null
    val type = when {
        !isIp -> RuleTypes.DOMAIN
        host.contains(':') -> RuleTypes.IP_CIDR6
        else -> RuleTypes.IP_CIDR
    }
    val value = when {
        !isIp -> host
        host.contains(':') -> "$host/128"
        else -> "$host/32"
    }
    val existing = policyStore.current().policyFor(profileId).personalRules.firstOrNull {
        it.type == type && it.value.equals(value, ignoreCase = true)
    }
    val rule = if (existing != null) {
        existing.copy(target = target, enabled = true)
    } else {
        PersonalRule(
            id = UUID.randomUUID().toString(),
            type = type,
            value = value,
            target = target,
            enabled = true,
        )
    }
    return controller.policyCoordinator.upsertPersonalRule(
        profileId = profileId,
        rule = rule,
        scope = PolicyScope.PROFILE,
        fromScope = if (existing != null) PolicyScope.PROFILE else null,
        first = true,
    )
}

/** Inline site diagnosis section embedded cleanly at the top of Settings → 网络诊断. */
@Composable
internal fun SiteDiagnosisSection(
    graph: AppGraph,
    sheets: SheetController?,
    modifier: Modifier = Modifier,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val activeProfileId = state.runningProfileId.takeIf { state.phase == ConnPhase.CONNECTED } ?: index.currentId

    var input by rememberSaveable { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var report by remember(activeProfileId, state.startedAtMs) { mutableStateOf<SiteDiagnosisReport?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun trigger(hostInput: String = input) {
        if (applying) return
        job?.cancel()
        running = false
        report = null
        val normalized = SiteDiagnostics.normalizeHost(hostInput)
        if (normalized == null) {
            errorMsg = "请输入有效域名，例如 github.com"
            return
        }
        input = normalized
        errorMsg = null
        rememberRecentHost(normalized)
        running = true
        job = scope.launch {
            try {
                report = graph.runSiteDiagnosis(normalized)
                if (report == null) errorMsg = "当前没有可用配置"
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                errorMsg = "诊断未完成，请重试"
            } finally {
                if (isActive) running = false
            }
        }
    }

    fun applyOverride(host: String, target: String) {
        val pid = report?.profileId?.takeIf { it == activeProfileId } ?: return
        if (applying || running) return
        applying = true
        scope.launch {
            val outcome = try {
                graph.applyDomainRouteOverride(pid, host, target)
            } finally {
                applying = false
            }
            if (outcome.ok) {
                val retest = input == host && report?.profileId == pid
                Toast.makeText(context, if (retest) "规则已保存，正在复测" else "规则已保存", Toast.LENGTH_SHORT).show()
                if (retest) trigger(host)
            } else {
                Toast.makeText(context, outcome.message ?: "修改规则失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Panel(padding = PaddingValues(0.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("指定网站诊断", style = WispType.bodyStrong, color = c.ink)
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WispSearchField(
                    value = input,
                    onValueChange = {
                        if (input != it) {
                            job?.cancel()
                            running = false
                            report = null
                            errorMsg = null
                            input = it
                        }
                    },
                    placeholder = "输入域名，例如 github.com",
                    modifier = Modifier.weight(1f),
                )
                if (running) {
                    SmallSpinner(size = 18.dp)
                } else {
                    RowAction(
                        text = "诊断",
                        onClick = { trigger() },
                        enabled = input.isNotBlank() && !applying,
                    )
                }
            }
            if (recentDiagnosedHosts.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recentDiagnosedHosts.forEach { host ->
                        ChoiceChip(
                            text = host,
                            selected = report?.host == host,
                            onClick = { trigger(host) },
                        )
                    }
                }
            }
            if (errorMsg != null) {
                Spacer(Modifier.height(8.dp))
                Text(errorMsg!!, style = WispType.caption, color = c.warn)
            }
            report?.takeIf { it.profileId == activeProfileId && it.host == input }?.let { rep ->
                Spacer(Modifier.height(12.dp))
                InsetDivider(0.dp)
                Spacer(Modifier.height(12.dp))
                SiteDiagnosisReportBody(
                    report = rep,
                    busy = running || applying,
                    canSwitchNode = sheets != null && activeProfileId != null &&
                        (graph.repository.currentConfig.value?.nodes?.size ?: 0) > 1,
                    onSetDirect = { applyOverride(rep.host, Targets.DIRECT) },
                    onSetProxy = { applyOverride(rep.host, PolicyTargets.PROXY) },
                    onSwitchNode = {
                        sheets?.open(SheetSpec("site-diag-pick-node") { ctl ->
                            DefaultProxyPicker(graph, rep.profileId, ctl)
                        })
                    },
                    onRetest = { trigger(rep.host) },
                )
            }
        }
    }
}

/** Bottom sheet entry launched directly from Rules → 查询走向（「实测该网站」). */
@Composable
internal fun SiteDiagnosisSheet(
    graph: AppGraph,
    profileId: String,
    initialHost: String,
    appPackage: String?,
    controller: SheetController,
    onSwitchNode: (() -> Unit)? = null,
) {
    val c = LocalWispColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val normalizedInit = remember(initialHost) { SiteDiagnostics.normalizeHost(initialHost) ?: initialHost.trim() }
    var running by remember { mutableStateOf(true) }
    var applying by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<SiteDiagnosisReport?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun runNow() {
        report = null
        running = true
        errorMsg = null
        scope.launch {
            try {
                val res = graph.runSiteDiagnosis(normalizedInit, profileIdOverride = profileId, appPackage = appPackage)
                report = res
                if (res != null) rememberRecentHost(res.host)
                else errorMsg = "请输入有效域名或 IP"
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                errorMsg = "诊断未完成，请重试"
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(profileId, normalizedInit, appPackage) { runNow() }

    fun applyOverride(host: String, target: String) {
        if (applying || running) return
        applying = true
        scope.launch {
            val outcome = try {
                graph.applyDomainRouteOverride(profileId, host, target)
            } finally {
                applying = false
            }
            if (outcome.ok) {
                Toast.makeText(context, "规则已保存，正在复测", Toast.LENGTH_SHORT).show()
                runNow()
            } else {
                Toast.makeText(context, outcome.message ?: "修改规则失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    SheetHeader(
        title = "网站诊断",
        subtitle = normalizedInit,
        controller = controller,
    )

    if (running && report == null) {
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallSpinner(size = 18.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在检测分流、DNS 与实际连通性…", style = WispType.label, color = c.mid)
            }
        }
    } else if (errorMsg != null) {
        SheetPanel {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text(errorMsg!!, style = WispType.label, color = c.warn)
                Spacer(Modifier.height(8.dp))
                RowAction("重试", onClick = ::runNow)
            }
        }
    } else {
        report?.let { rep ->
            SheetPanel {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    SiteDiagnosisReportBody(
                        report = rep,
                        busy = running || applying,
                        canSwitchNode = onSwitchNode != null,
                        onSetDirect = { applyOverride(rep.host, Targets.DIRECT) },
                        onSetProxy = { applyOverride(rep.host, PolicyTargets.PROXY) },
                        onSwitchNode = {
                            controller.close()
                            onSwitchNode?.invoke()
                        },
                        onRetest = ::runNow,
                    )
                }
            }
        }
    }
}

@Composable
private fun SiteDiagnosisReportBody(
    report: SiteDiagnosisReport,
    busy: Boolean,
    canSwitchNode: Boolean,
    onSetDirect: () -> Unit,
    onSetProxy: () -> Unit,
    onSwitchNode: () -> Unit,
    onRetest: () -> Unit,
) {
    val c = LocalWispColors.current
    val tone = when (report.overallStatus) {
        SiteStepStatus.OK -> StatusTone.SUCCESS
        SiteStepStatus.WARN -> StatusTone.WARN
        SiteStepStatus.FAIL -> StatusTone.DANGER
        SiteStepStatus.INFO -> StatusTone.ACCENT
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(tone = tone, size = 8.dp)
        Spacer(Modifier.width(9.dp))
        Text(
            report.headline,
            style = WispType.bodyStrong.copy(fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold),
            color = c.ink,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        StatusPill(text = report.contextLabel, tone = if (report.liveSession) StatusTone.ACCENT else StatusTone.NEUTRAL)
    }
    if (!report.failureReason.isNullOrBlank()) {
        Spacer(Modifier.height(5.dp))
        Text(report.failureReason, style = WispType.caption, color = c.warn, lineHeight = 19.sp)
    }
    Spacer(Modifier.height(10.dp))

    StepLine(report.routeStep)
    report.topology?.takeIf { it.hops.size > 1 }?.let { topo ->
        Spacer(Modifier.height(8.dp))
        com.wisp.app.feature.proxy.TopologyTrail(topology = topo, showHeader = true)
    }
    Spacer(Modifier.height(8.dp))
    StepLine(report.dnsStep)
    Spacer(Modifier.height(8.dp))
    StepLine(report.probeStep)

    Spacer(Modifier.height(12.dp))
    val isDirect = report.isDirect
    val isReject = report.target?.kind == PolicyTargetKind.REJECT
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (report.canEditRule && !isDirect) {
            ChoiceChip(text = "改走直连", selected = false, onClick = { if (!busy) onSetDirect() })
        }
        if (report.canEditRule && !report.usesDefaultProxy && (isDirect || isReject)) {
            ChoiceChip(text = "改走代理", selected = false, onClick = { if (!busy) onSetProxy() })
        }
        if (report.usesDefaultProxy && canSwitchNode) {
            ChoiceChip(text = "切换节点", selected = false, onClick = { if (!busy) onSwitchNode() })
        }
        Spacer(Modifier.weight(1f))
        if (busy) {
            SmallSpinner(size = 15.dp)
        } else {
            RowAction("重新验证", onClick = onRetest)
        }
    }
}

@Composable
private fun StepLine(step: SiteDiagnosisStep) {
    val c = LocalWispColors.current
    val summaryColor = when (step.status) {
        SiteStepStatus.OK -> c.ink
        SiteStepStatus.WARN -> c.warn
        SiteStepStatus.FAIL -> c.red
        SiteStepStatus.INFO -> c.mid
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(step.title, style = WispType.caption, color = c.mid)
            Spacer(Modifier.width(10.dp))
            Text(
                step.summary,
                style = WispType.label.copy(fontWeight = FontWeight.Medium),
                color = summaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (!step.detail.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                step.detail,
                style = WispType.caption,
                color = c.mid,
                lineHeight = 18.sp,
            )
        }
    }
}
