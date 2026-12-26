package com.wisp.app.service.policy

import com.wisp.app.data.CompiledRuntime
import com.wisp.app.data.NetworkSceneStore
import com.wisp.app.data.ProfileRepository
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wisp.core.policy.AttachedImpactSummary
import com.wisp.core.policy.AttachedNodeLifecycle
import com.wisp.core.policy.AttachedNodeResolution
import com.wisp.core.policy.AttachedNodeUsage
import com.wisp.core.policy.sameRoutesAs
import kotlinx.coroutines.CancellationException

/**
 * Coordinates cross-profile attached node synchronization, reverse-usage inspection,
 * and source deletion / pending-update impact previews (extracted from RunController in v1.7.0).
 */
class AttachedNodeCoordinator(
    private val repository: ProfileRepository,
    private val networkSceneStore: NetworkSceneStore?,
    private val host: Host,
) {
    interface Host {
        fun activeHostMatch(hostProfileId: String): ActiveAttachedHost?
        suspend fun applyAttachedMetadataOnly(epoch: Long, resolution: AttachedNodeResolution)
        suspend fun reloadForAttachedChange(epoch: Long): ReloadResult
        fun onSyncFailed(epoch: Long, reason: String)
        suspend fun onSyncUnrecoverable(newReason: String, restoreReason: String)
        fun log(message: String, isWarning: Boolean)
    }

    data class ActiveAttachedHost(
        val epoch: Long,
        val previousResolution: AttachedNodeResolution,
    )

    sealed interface ReloadResult {
        data class Applied(val missingNotice: String?) : ReloadResult
        data class FailedRestored(val reason: String) : ReloadResult
        data class FailedUnrecoverable(val newReason: String, val restoreReason: String) : ReloadResult
        data object Stale : ReloadResult
    }

    /**
     * Keeps all host profiles referencing [sourceProfileId] synced after a source update, rename,
     * local edit, or deletion. Pure display renames skip kernel reload; routing changes hot-reload atomically.
     */
    suspend fun onSourceProfileChanged(sourceProfileId: String) {
        val policyStore = repository.exposePolicyStore()
        for ((hostId, policy) in policyStore.current().profiles) {
            if (hostId == sourceProfileId || policy.attachedNodes.none { it.sourceProfileId == sourceProfileId }) continue
            val resolution = repository.resolveAttachedNodes(hostId, policy.attachedNodes)
            if (resolution.updatedRefs.isNotEmpty()) {
                runCatching { policyStore.syncUpdatedAttachedRefs(hostId, resolution.updatedRefs) }
            }
            val activeHost = host.activeHostMatch(hostId) ?: continue
            if (activeHost.previousResolution.sameRoutesAs(resolution)) {
                if (activeHost.previousResolution != resolution) {
                    host.applyAttachedMetadataOnly(activeHost.epoch, resolution)
                }
                continue
            }
            val result = try {
                host.reloadForAttachedChange(activeHost.epoch)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                host.onSyncFailed(activeHost.epoch, e.message.orEmpty())
                continue
            }
            when (result) {
                is ReloadResult.Applied -> {
                    val notice = result.missingNotice
                    host.log(notice ?: "已同步更新附加节点配置", isWarning = notice != null)
                }
                is ReloadResult.FailedRestored -> host.onSyncFailed(activeHost.epoch, result.reason)
                is ReloadResult.FailedUnrecoverable -> host.onSyncUnrecoverable(result.newReason, result.restoreReason)
                ReloadResult.Stale -> Unit
            }
        }
    }

    /** Reverse-lookup of all rules, app policies, and scene overrides using [refId] in [hostProfileId]. */
    fun usageOf(hostProfileId: String, refId: String): AttachedNodeUsage {
        val policy = repository.exposePolicyStore().current().policyFor(hostProfileId)
        val scenes = sceneOverridesForProfile(hostProfileId)
        return AttachedNodeLifecycle.usageOf(refId, policy, scenes)
    }

    /** Computes impact across other profiles if [sourceProfileId] is deleted. */
    fun deletionImpact(sourceProfileId: String): AttachedImpactSummary {
        val allPolicies = repository.exposePolicyStore().current().profiles
        val names = repository.index.value.profiles.associate { it.id to it.name }
        val scenesByProfile = allSceneOverridesByProfile()
        return AttachedNodeLifecycle.profileDeletionImpact(sourceProfileId, allPolicies, names, scenesByProfile)
    }

    suspend fun pendingUpdateImpact(sourceProfileId: String): AttachedImpactSummary {
        val pending = repository.loadPending(sourceProfileId) ?: return AttachedImpactSummary()
        return updateImpact(sourceProfileId, pending.config)
    }

    suspend fun updateImpact(sourceProfileId: String, candidate: WispConfig): AttachedImpactSummary =
        withContext(Dispatchers.Default) {
            val policies = repository.exposePolicyStore().current().profiles
            if (policies.values.none { p -> p.attachedNodes.any { it.sourceProfileId == sourceProfileId } }) {
                return@withContext AttachedImpactSummary()
            }
            AttachedNodeLifecycle.sourceUpdateImpact(
                sourceProfileId, candidate, policies,
                profileNames = repository.index.value.profiles.associate { it.id to it.name },
                sceneOverridesByProfile = allSceneOverridesByProfile(),
                previousConfig = repository.loadProfile(sourceProfileId, applyPrefs = false)?.config,
            )
        }

    /** Returns host profile names currently referencing [node] from [sourceProfileId]. */
    fun referencingHosts(sourceProfileId: String, node: Node): List<String> {
        val allPolicies = repository.exposePolicyStore().current().profiles
        val names = repository.index.value.profiles.associate { it.id to it.name }
        return AttachedNodeLifecycle.referencingHostsOfNode(sourceProfileId, node, allPolicies, names)
    }

    private fun sceneOverridesForProfile(profileId: String): Map<String, Map<String, String>> {
        val scenes = networkSceneStore?.state?.value?.scenes.orEmpty()
        return scenes.filter { it.targetProfileId == null || it.targetProfileId == profileId }
            .filter { it.appOverrides.isNotEmpty() }
            .associate { (it.name.ifBlank { it.triggerSummary() }) to it.appOverrides }
    }

    private fun allSceneOverridesByProfile(): Map<String, Map<String, Map<String, String>>> {
        val ids = repository.index.value.profiles.map { it.id }
        return ids.associateWith(::sceneOverridesForProfile)
    }
}
