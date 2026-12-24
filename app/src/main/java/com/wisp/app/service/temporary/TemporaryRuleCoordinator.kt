package com.wisp.app.service.temporary

import com.wisp.app.data.PolicyStore
import com.wisp.app.data.TemporaryRuleStore
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.ProfilePolicy
import com.wisp.core.policy.TemporaryException
import com.wisp.core.policy.TemporaryRules
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lifecycle for temporary exceptions (CONTRACT §11 C, ARCH §1): creation, revocation,
 * expiry and conversion to permanent all go through the host's applyReload transaction.
 * Store mutations run inside the transaction commit; failed reloads restore snapshots so
 * the UI never shows rules that the kernel rejected.
 */
class TemporaryRuleCoordinator(
    private val store: TemporaryRuleStore,
    private val policyStore: PolicyStore,
    private val host: Host,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class ActiveContext(
        val epoch: Long,
        val sessionId: String,
        val profileId: String,
        val isRuleMode: Boolean,
    )

    data class Outcome(val ok: Boolean, val message: String? = null)

    interface Host {
        fun activeContext(): ActiveContext?
        /** Candidate list is the complete active temp list for [profileId]. Commit runs after kernel activation. */
        suspend fun applyCandidate(
            epoch: Long,
            profileId: String,
            candidateTemp: List<TemporaryException>,
            candidatePolicy: ProfilePolicy,
            commit: suspend () -> Unit,
        ): Boolean
        fun log(message: String, isWarning: Boolean)
    }

    private val mutex = Mutex()
    fun start(scope: CoroutineScope) {
        scope.launch {
            while (isActive) {
                val hasTimed = store.items.value.any { it.expiresAtMs != null }
                runCatching { pruneExpiredNow() }
                delay(if (hasTimed) 1_500L else 10_000L)
            }
        }
    }

    suspend fun create(
        profileId: String,
        hostValue: String,
        target: String,
        durationMs: Long?,
    ): Outcome = mutex.withLock {
        val ctx = host.activeContext()
            ?: return@withLock Outcome(false, "请先连接后再设置临时例外")
        if (!ctx.isRuleMode) return@withLock Outcome(false, "临时例外仅在规则模式生效，当前模式不适用")
        if (ctx.profileId != profileId) return@withLock Outcome(false, "只能为当前运行的配置创建临时例外")
        if (ctx.sessionId != store.currentSessionToken() || store.currentSessionToken().isEmpty()) {
            return@withLock Outcome(false, "当前会话已变更，请重试")
        }
        val now = clock()
        val expiresAt = durationMs?.let { now + it }
        val id = "te_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val item = TemporaryRules.create(
            id = id, profileId = profileId, host = hostValue, target = target,
            nowMs = now, expiresAtMs = expiresAt, sessionId = ctx.sessionId,
        ) ?: return@withLock Outcome(false, "目标不是可确认的域名或真实 IP（不能对 Fake-IP 虚拟地址建规则）")

        val candidate = store.activeFor(profileId, now).filterNot {
            it.type == item.type && it.value == item.value && it.port == item.port
        } + item
        val basePolicy = policyStore.policyFor(profileId)
        val prevTempSnapshot = store.items.value
        val prevPersonal = basePolicy.personalRules
        val ok = runCatching {
            host.applyCandidate(ctx.epoch, profileId, candidate, basePolicy) {
                check(store.upsert(item)) { "临时例外写入存储失败" }
            }
        }.getOrDefault(false)
        if (!ok) {
            rollbackStores(profileId, prevTempSnapshot, prevPersonal)
            return@withLock Outcome(false, "内核未能应用临时例外，已保留原规则")
        }
        host.log("已添加临时例外：${item.value} → ${TemporaryRules.targetLabel(item.target)}（${if (expiresAt == null) "本次会话" else "限时"}）", false)
        Outcome(true)
    }

    suspend fun revoke(id: String): Outcome = mutex.withLock {
        val existing = store.items.value.firstOrNull { it.id == id } ?: return@withLock Outcome(true)
        val ctx = host.activeContext()
        val liveForCurrent = ctx != null && ctx.isRuleMode && ctx.profileId == existing.profileId &&
            store.activeFor(existing.profileId).any { it.id == id }
        if (!liveForCurrent) {
            return@withLock if (store.remove(id)) Outcome(true) else Outcome(false, "撤销失败：本地保存未完成")
        }
        val now = clock()
        val candidate = store.activeFor(existing.profileId, now).filterNot { it.id == id }
        val basePolicy = policyStore.policyFor(existing.profileId)
        val prevTempSnapshot = store.items.value
        val prevPersonal = basePolicy.personalRules
        val ok = runCatching {
            host.applyCandidate(ctx!!.epoch, existing.profileId, candidate, basePolicy) {
                check(store.remove(id)) { "临时例外删除失败" }
            }
        }.getOrDefault(false)
        if (!ok) {
            rollbackStores(existing.profileId, prevTempSnapshot, prevPersonal)
            return@withLock Outcome(false, "撤销未能应用到内核，已保留原规则")
        }
        host.log("已撤销临时例外：${existing.value}", false)
        Outcome(true)
    }

    suspend fun convertToPermanent(id: String): Outcome = mutex.withLock {
        val existing = store.items.value.firstOrNull { it.id == id } ?: return@withLock Outcome(true)
        val personal = TemporaryRules.toPersonalRule(
            existing, "pr_${UUID.randomUUID().toString().replace("-", "").take(14)}",
        ) ?: return@withLock Outcome(false, "带端口限制的临时例外不能直接转永久（会扩大匹配范围）")
        val ctx = host.activeContext()
        val liveForCurrent = ctx != null && ctx.isRuleMode && ctx.profileId == existing.profileId &&
            store.activeFor(existing.profileId).any { it.id == id }
        val basePolicy = policyStore.policyFor(existing.profileId)
        val prevTempSnapshot = store.items.value
        val prevPersonal = basePolicy.personalRules
        if (!liveForCurrent) {
            val ok = policyStore.upsertPersonalRule(existing.profileId, personal) && store.remove(id)
            if (!ok) {
                rollbackStores(existing.profileId, prevTempSnapshot, prevPersonal)
                return@withLock Outcome(false, "转永久保存失败，已恢复原状态")
            }
            return@withLock Outcome(true)
        }
        val candidate = store.activeFor(existing.profileId).filterNot { it.id == id }
        val candidatePolicy = basePolicy.copy(personalRules = basePolicy.personalRules + personal)
        val ok = runCatching {
            host.applyCandidate(ctx!!.epoch, existing.profileId, candidate, candidatePolicy) {
                check(policyStore.upsertPersonalRule(existing.profileId, personal)) { "个人规则保存失败" }
                check(store.remove(id)) { "临时例外清理失败" }
            }
        }.getOrDefault(false)
        if (!ok) {
            rollbackStores(existing.profileId, prevTempSnapshot, prevPersonal)
            return@withLock Outcome(false, "转永久未能应用到内核，已保留原状态")
        }
        host.log("临时例外已转为个人规则：${existing.value}", false)
        Outcome(true)
    }

    suspend fun pruneExpiredNow(): Int {
        if (!store.initialized) return 0
        val now = clock()
        val expired = store.items.value.filter { it.isExpired(now) }
        if (expired.isEmpty()) return 0
        val expiredIds = expired.map { it.id }.toSet()
        val ctx = host.activeContext()
        val currentExpired = expired.filter { ctx != null && ctx.isRuleMode && ctx.profileId == it.profileId }
        if (currentExpired.isNotEmpty() && ctx != null) {
            val candidate = store.activeFor(ctx.profileId, now).filterNot { it.id in expiredIds }
            val basePolicy = policyStore.policyFor(ctx.profileId)
            val prevTempSnapshot = store.items.value
            val prevPersonal = basePolicy.personalRules
            val ok = runCatching {
                host.applyCandidate(ctx.epoch, ctx.profileId, candidate, basePolicy) {
                    check(store.pruneExpired(now)) { "过期临时例外清理失败" }
                }
            }.getOrDefault(false)
            if (!ok) {
                rollbackStores(ctx.profileId, prevTempSnapshot, prevPersonal)
                // Still clean non-current profiles' expired items (no effect on live kernel).
                store.removeMany(expired.filterNot { it.profileId == ctx.profileId }.map { it.id })
                return 0
            }
            currentExpired.forEach { host.log("临时例外已到期恢复：${it.value} → 按原规则路由", false) }
            return expired.size
        }
        return if (store.removeMany(expiredIds)) expired.size else 0
    }

    private suspend fun rollbackStores(
        profileId: String,
        tempSnapshot: List<TemporaryException>,
        personalSnapshot: List<PersonalRule>,
    ) {
        runCatching { store.replaceAll(tempSnapshot) }
        runCatching { policyStore.setPersonalRules(profileId, personalSnapshot) }
    }
}
