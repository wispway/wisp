package com.wisp.app.service

import com.wisp.app.data.GroupStrategy
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.SettingsPort
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex

/** The source shown at confirmation is part of the request, not inferred later from mutable UI state. */
internal data class MemberPick(
    val profileId: String,
    val groupId: String,
    val memberId: String,
    val expectedParamHash: String?,
    val requireDefault: Boolean = true,
    val fromProfileId: String? = profileId,
) {
    fun invalidReason(config: WispConfig, currentId: String?): String? = when {
        currentId != fromProfileId || config.id != profileId -> "当前配置已变更，请重选"
        else -> NodeQuickPick.validateTarget(config, groupId, memberId, expectedParamHash, requireDefault)
    }
}

/** Dismissing a sheet cancels its waiter, not an already submitted service operation. */
internal class PickExecutor(private val scope: CoroutineScope) {
    private val pending = Mutex()

    suspend fun submit(operation: suspend () -> NodePickResult): NodePickResult = scope.async {
        if (!pending.tryLock()) return@async NodePickResult.Failed("正在切换，请稍候")
        try {
            operation()
        } finally {
            pending.unlock()
        }
    }.await()
}

/** Profile index is published last. On failure undo only writes made by this operation. */
internal suspend fun MemberPick.persist(
    settings: SettingsPort,
    previousStrategy: GroupStrategy?,
    setStrategy: suspend (GroupStrategy) -> Unit,
    publish: suspend () -> Unit,
) {
    val old = settings.current().savedSelections[profileId].orEmpty()
    val changed = old[groupId] != memberId
    val managed = previousStrategy?.takeIf { it.isAutoManaged }
    if (changed) settings.replaceSelections(profileId, old + (groupId to memberId))
    var strategyChanged = false
    try {
        if (managed != null) {
            setStrategy(GroupStrategy.manual())
            strategyChanged = true
        }
        publish()
    } catch (failure: Exception) {
        if (strategyChanged && managed != null) runCatching { setStrategy(managed) }.onFailure(failure::addSuppressed)
        if (changed) runCatching { settings.replaceSelections(profileId, old) }.onFailure(failure::addSuppressed)
        throw failure
    }
}
