package com.wisp.app.service.policy

import com.wisp.app.data.LogStore
import com.wisp.app.data.PolicyState
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.Redactor
import com.wisp.core.model.GroupType
import com.wisp.core.policy.ChainHopKind
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ResolvedCustomGroup
import com.wisp.core.policy.ResolvedProxyChain
import com.wisp.core.policy.ServicePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One controller gate for source changes, policy edits, kernel selection and CAS commits. */
class CustomRoutingCoordinator(
    private val policyStore: PolicyStore,
    private val selectConfirmed: suspend (String, String) -> Boolean,
    private val logStore: LogStore,
    private val gate: Mutex,
    private val isConnected: () -> Boolean,
    private val reloadLocked: suspend (PolicyState, suspend () -> Unit) -> Boolean,
    private val activeGroup: (String) -> ResolvedCustomGroup?,
    private val currentSelection: (String) -> String?,
    private val activeChain: (String) -> ResolvedProxyChain? = { null },
) {
    private suspend fun change(transform: (PolicyState) -> PolicyState): Boolean = gate.withLock {
        val old = policyStore.current()
        val next = transform(old)
        if (old == next) return@withLock true
        if (!isConnected()) return@withLock policyStore.replaceState(old, next)
        // Never publish a tentative edit. The same reload transaction restores the kernel on CAS failure.
        withContext(NonCancellable) {
            var committed = false
            var applied = false
            try {
                applied = reloadLocked(next) {
                    check(policyStore.replaceState(old, next))
                    committed = true
                }
                applied && committed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logStore.add(LogStore.LEVEL_WARN, "分流应用失败：${Redactor.sanitize(e.message.orEmpty())}")
                false
            } finally {
                if (!applied && committed) policyStore.replaceState(next, old)
            }
        }
    }

    suspend fun saveCustomGroup(def: CustomGroupDef) = change { it.withGroup(def) }
    suspend fun deleteCustomGroup(groupId: String) = change { it.withoutGroup(groupId) }
    suspend fun saveProxyChain(def: ProxyChainDef) = change { it.withChain(def) }
    suspend fun deleteProxyChain(chainId: String) = change { it.withoutChain(chainId) }
    suspend fun reorderCustomGroups(orderedIds: List<String>) = gate.withLock { policyStore.reorderCustomGroups(orderedIds) }
    suspend fun saveServicePolicy(profileId: String, policy: ServicePolicy) = change { it.withService(profileId, policy) }
    suspend fun resetServicePolicy(profileId: String, serviceId: String) = change { it.resetService(profileId, serviceId) }

    suspend fun selectChainExitMember(chain: ResolvedProxyChain, memberTag: String): Boolean = gate.withLock {
        if (!isConnected()) return@withLock false
        val live = activeChain(chain.def.id) ?: return@withLock false
        val eg = live.exitGroup ?: return@withLock false
        if (!live.available || eg.type != GroupType.SELECT || memberTag !in eg.members || live != chain) {
            return@withLock false
        }
        withContext(NonCancellable) {
            runCatching { selectConfirmed(eg.id, memberTag) }
                .onFailure { logStore.add(LogStore.LEVEL_WARN, "链式落地切换失败：${Redactor.sanitize(it.message.orEmpty())}") }
                .getOrDefault(false)
        }
    }

    suspend fun selectCustomGroupMember(group: ResolvedCustomGroup, memberTag: String): Boolean = gate.withLock {
        val old = policyStore.current()
        val id = group.def.id
        val def = old.customGroups.firstOrNull { it.id == id && it.enabled } ?: return@withLock false
        val live = isConnected()
        val resolved = if (live) activeGroup(id) ?: return@withLock false else group
        if (resolved.compiledGroup.type != GroupType.SELECT || resolved.emptyFallback ||
            def.strategy != group.def.strategy || resolved.def.strategy != def.strategy ||
            memberTag !in resolved.compiledGroup.members || (live && group != resolved)
        ) return@withLock false
        val manual = CustomGroupStrategy.normalize(def.strategy) == CustomGroupStrategy.MANUAL
        if (!manual && !live) return@withLock false
        val ref = resolved.members.firstOrNull { it.outboundTag == memberTag }?.reference()
        val next = old.withGroup(def.copy(selectedNode = ref, selectedMemberTag = memberTag.takeIf { ref == null }))
        val previous = currentSelection(id)
        withContext(NonCancellable) {
            try {
                if (live && !selectConfirmed(id, memberTag)) return@withContext false
                if (!manual || policyStore.replaceState(old, next)) return@withContext true
                if (live && previous != null) selectConfirmed(id, previous)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logStore.add(LogStore.LEVEL_WARN, "策略组切换失败：${Redactor.sanitize(e.message.orEmpty())}")
                false
            }
        }
    }

    /** Called inside the maintenance transaction. Never acquire gate a second time. */
    suspend fun onSourceProfileChangedLocked(sourceProfileId: String, deleted: Boolean = false) {
        check(gate.isLocked)
        if (!isConnected()) return
        val state = policyStore.current()
        val affectedGroups = state.customGroups.any { g ->
            g.enabled && ((g.dynamicEnabled && (g.filter.sourceProfileIds.isEmpty() || sourceProfileId in g.filter.sourceProfileIds)) ||
                g.manualMembers.any { it.sourceProfileId == sourceProfileId } ||
                (deleted && activeGroup(g.id)?.members?.any { it.sourceProfileId == sourceProfileId } == true))
        }
        val affectedChains = state.proxyChains.any { ch ->
            ch.enabled && (
                (ch.front.kind == ChainHopKind.NODE && ch.front.node?.sourceProfileId == sourceProfileId) ||
                    (ch.exit.kind == ChainHopKind.NODE && ch.exit.node?.sourceProfileId == sourceProfileId) ||
                    (ch.front.kind == ChainHopKind.PROFILE_GROUP && ch.front.profileId == sourceProfileId) ||
                    (deleted && activeChain(ch.id)?.exitNodes?.any { it.sourceProfileId == sourceProfileId } == true)
                )
        }
        if ((affectedGroups || affectedChains) && !reloadLocked(state) {}) {
            logStore.add(LogStore.LEVEL_WARN, "订阅已变更，策略组与链式代理未能同步，请重新连接")
        }
    }
}
