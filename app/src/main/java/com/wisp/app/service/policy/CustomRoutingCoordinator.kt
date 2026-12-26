package com.wisp.app.service.policy

import com.wisp.app.data.LogStore
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.Redactor
import com.wisp.core.model.GroupType
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomGroupStrategy
import com.wisp.core.policy.ServicePolicy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cohesive coordinator for v1.10.0 autonomous cross-subscription custom strategy groups
 * and Service Routing Center mutations, keeping [com.wisp.app.service.RunController] slim.
 */
class CustomRoutingCoordinator(
    private val policyStore: PolicyStore,
    private val selectOutbound: suspend (groupTag: String, memberTag: String) -> Unit,
    private val logStore: LogStore,
    private val gate: Mutex,
    private val isConnected: () -> Boolean,
    private val reloadActiveSession: suspend () -> Boolean,
    private val activeGroupType: (String) -> String? = { null },
) {
    private val mutationMutex = Mutex()

    suspend fun saveCustomGroup(def: CustomGroupDef): Boolean = mutationMutex.withLock {
        val prev = policyStore.current()
        if (!policyStore.upsertCustomGroup(def)) return@withLock false
        logStore.add(LogStore.LEVEL_INFO, "已保存自定义策略组：${def.name}")
        if (!isConnected()) return@withLock true
        val ok = reloadActiveSession()
        if (!ok) {
            policyStore.replaceState(policyStore.current(), prev)
            logStore.add(LogStore.LEVEL_WARN, "应用自定义策略组失败，已回滚原配置")
        }
        ok
    }

    suspend fun deleteCustomGroup(groupId: String): Boolean = mutationMutex.withLock {
        val prev = policyStore.current()
        val name = prev.customGroups.firstOrNull { it.id == groupId }?.name ?: groupId
        if (!policyStore.deleteCustomGroup(groupId)) return@withLock false
        logStore.add(LogStore.LEVEL_INFO, "已删除自定义策略组：$name")
        if (!isConnected()) return@withLock true
        val ok = reloadActiveSession()
        if (!ok) {
            policyStore.replaceState(policyStore.current(), prev)
            logStore.add(LogStore.LEVEL_WARN, "删除自定义策略组后重载失败，已恢复原配置")
        }
        ok
    }

    suspend fun reorderCustomGroups(orderedIds: List<String>): Boolean = mutationMutex.withLock {
        policyStore.reorderCustomGroups(orderedIds)
    }

    suspend fun selectCustomGroupMember(groupId: String, memberTag: String): Boolean {
        val def = policyStore.customGroups().firstOrNull { it.id == groupId } ?: return false
        val curType = activeGroupType(groupId)
        if (curType == GroupType.URL_TEST ||
            (CustomGroupStrategy.normalize(def.strategy) == CustomGroupStrategy.LATENCY && curType != GroupType.SELECT)
        ) {
            return false
        }
        if (!policyStore.setCustomGroupSelection(groupId, memberTag)) return false
        if (isConnected()) {
            gate.withLock {
                runCatching { selectOutbound(groupId, memberTag) }
                    .onFailure {
                        logStore.add(LogStore.LEVEL_WARN, "切换自定义策略组成员失败：${Redactor.sanitize(it.message ?: "未知错误")}")
                    }
            }
        }
        return true
    }

    suspend fun saveServicePolicy(policy: ServicePolicy): Boolean = mutationMutex.withLock {
        val prev = policyStore.current()
        if (!policyStore.upsertServicePolicy(policy)) return@withLock false
        logStore.add(LogStore.LEVEL_INFO, "已更新服务分流：${policy.serviceId}")
        if (!isConnected()) return@withLock true
        val ok = reloadActiveSession()
        if (!ok) {
            policyStore.replaceState(policyStore.current(), prev)
            logStore.add(LogStore.LEVEL_WARN, "服务分流应用失败，已恢复原设置")
        }
        ok
    }

    suspend fun resetServicePolicy(serviceId: String): Boolean = mutationMutex.withLock {
        val prev = policyStore.current()
        if (!policyStore.resetServicePolicy(serviceId)) return@withLock false
        if (!isConnected()) return@withLock true
        val ok = reloadActiveSession()
        if (!ok) {
            policyStore.replaceState(policyStore.current(), prev)
        }
        ok
    }

    /** Re-evaluates dynamic custom groups when any subscription updates or is deleted. */
    suspend fun onSourceProfileChanged(sourceProfileId: String) = mutationMutex.withLock {
        if (!isConnected()) return@withLock
        val groups = policyStore.customGroups().filter { it.enabled }
        val affected = groups.any { g ->
            (g.dynamicEnabled && (g.filter.sourceProfileIds.isEmpty() || sourceProfileId in g.filter.sourceProfileIds)) ||
                g.manualMembers.any { it.sourceProfileId == sourceProfileId }
        }
        if (affected) {
            reloadActiveSession()
        }
    }
}
