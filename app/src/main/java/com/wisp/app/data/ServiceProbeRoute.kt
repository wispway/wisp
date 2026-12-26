package com.wisp.app.data

import com.wisp.app.service.RunController.ActiveRoutingContext
import com.wisp.core.model.Targets
import com.wisp.core.policy.AttachedNodeResolver
import com.wisp.core.policy.CustomGroupResolver
import com.wisp.core.policy.PolicyQuery
import com.wisp.core.policy.PolicyQueryInput
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProxyChainResolver
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.ServiceDefinition

/** Outbound tags belong to the running kernel; cache keys belong to the source profile. */
internal sealed interface ServiceProbeRoute {
    data class Node(val profileId: String, val nodeId: String, val tag: String, val label: String) : ServiceProbeRoute
    data object Direct : ServiceProbeRoute
    data class Skip(val reason: String) : ServiceProbeRoute
}

internal fun resolveServiceProbe(
    ctx: ActiveRoutingContext,
    policies: PolicyState,
    def: ServiceDefinition,
    draft: String,
): ServiceProbeRoute {
    val saved = policies.servicePoliciesFor(ctx.profileId)[def.id]?.target ?: SERVICE_FOLLOW
    val target = when {
        draft == saved -> PolicyQuery.evaluate(
            config = ctx.config, mode = ctx.mode, scheme = ctx.scheme,
            policy = policies.policyFor(ctx.profileId), adSettings = policies.adSettings,
            settings = ctx.effectiveSettings, input = PolicyQueryInput(host = def.probeUrl, port = 443, network = "tcp", protocol = "tls"),
            appliedPolicy = ctx.appliedPolicy, globalPolicy = policies.global,
            sceneAppOverrides = ctx.sceneAppOverrides, sceneName = ctx.sceneName,
            attachedNodes = ctx.attachedNodes, customGroups = ctx.customGroups,
            servicePolicies = policies.activeServicePolicies(ctx.profileId),
            proxyChains = ctx.proxyChains,
        ).target
        draft == SERVICE_FOLLOW -> return ServiceProbeRoute.Skip("保存后可按实际规则检测")
        draft == Targets.REJECT -> PolicyTarget.REJECT
        draft == Targets.DIRECT -> PolicyTarget.DIRECT
        draft == PolicyTargets.PROXY -> PolicyTarget.PROXY
        draft.startsWith("NODE:") -> PolicyTarget.node(draft.substringAfter(':'))
        draft.startsWith("GROUP:") -> PolicyTarget.group(draft.substringAfter(':'))
        draft.startsWith("CHAIN:") -> PolicyTarget.chain(draft.substringAfter(':'))
        else -> null
    }
    if (target == PolicyTarget.REJECT) return ServiceProbeRoute.Skip("规则拒绝访问，未发送请求")
    val config = ProxyChainResolver.injectOutbounds(
        CustomGroupResolver.injectOutbounds(
            AttachedNodeResolver.injectOutbounds(ctx.config, ctx.attachedNodes), ctx.customGroups,
        ),
        ctx.proxyChains,
    )
    val chain = SiteDiagnostics.resolveTargetChain(config, target, ctx.kernelGroups, ctx.selections, requireLive = true)
    if (chain.isDirect) return ServiceProbeRoute.Direct
    val tag = chain.leafNodeId ?: return ServiceProbeRoute.Skip("暂时无法确认出口，请稍后重试")
    val chainExit = ctx.proxyChains.chains.asSequence().flatMap { ch ->
        ch.exitNodes.asSequence().map { ch to it }
    }.firstOrNull { (_, ex) -> ex.outboundTag == tag }
    if (chainExit != null) {
        val (rc, ex) = chainExit
        return ServiceProbeRoute.Node(
            profileId = ex.sourceProfileId,
            nodeId = ex.sourceNodeId,
            tag = tag,
            label = "${rc.def.name} · ${ex.node.name}",
        )
    }
    val member = ctx.customGroups.groups.asSequence().flatMap { it.members }.firstOrNull { it.outboundTag == tag }
    val attached = ctx.attachedNodes.resolved.firstOrNull { it.outboundTag == tag }?.ref
    return ServiceProbeRoute.Node(
        member?.sourceProfileId ?: attached?.sourceProfileId ?: ctx.profileId,
        member?.sourceNodeId ?: attached?.sourceNodeId ?: tag,
        tag, chain.leafNodeName ?: tag,
    )
}
