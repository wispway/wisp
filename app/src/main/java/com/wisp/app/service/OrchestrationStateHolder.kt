package com.wisp.app.service

import com.wisp.app.data.NodeTestStore
import com.wisp.app.data.PolicyStore
import com.wisp.app.data.ProfileRepository
import com.wisp.core.policy.CustomGroupResolution
import com.wisp.core.policy.ProxyChainResolution
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

data class OrchestrationSnapshot(
    val profileId: String? = null,
    val customGroups: CustomGroupResolution = CustomGroupResolution(),
    val proxyChains: ProxyChainResolution = ProxyChainResolution(),
    val isLive: Boolean = false,
)

/**
 * Single shared orchestration state holder across Dashboard, Proxies, Routing and Activity (v2.0.0).
 * Eliminates duplicate per-Composable `resolveOrchestration()` I/O calls on recomposition and
 * guarantees live kernel snapshots take precedence whenever connected.
 */
@OptIn(FlowPreview::class)
class OrchestrationStateHolder(
    private val scope: CoroutineScope,
    private val repository: ProfileRepository,
    private val policyStore: PolicyStore,
    private val nodeTestStore: NodeTestStore,
    private val runState: StateFlow<RunState>,
) {
    private val _state = MutableStateFlow(OrchestrationSnapshot())
    val state: StateFlow<OrchestrationSnapshot> = _state.asStateFlow()

    fun start() {
        scope.launch(Dispatchers.IO) {
            combine(
                repository.currentConfig,
                repository.index,
                policyStore.state,
                nodeTestStore.state,
                runState,
            ) { config, index, policy, _, run ->
                Triple(config, policy, run) to index.profiles.map { it.id to it.revision }
            }
                .debounce(40L)
                .collectLatest { (triple, _) ->
                    val (config, policy, run) = triple
                    if (config == null) {
                        _state.value = OrchestrationSnapshot()
                        return@collectLatest
                    }
                    val connected = run.phase == ConnPhase.CONNECTED && run.runningProfileId == config.id
                    if (connected) {
                        _state.value = OrchestrationSnapshot(
                            profileId = config.id,
                            customGroups = run.activeCustomGroups,
                            proxyChains = run.activeProxyChains,
                            isLive = true,
                        )
                    } else {
                        val (groups, chains) = runCatching {
                            repository.resolveOrchestration(
                                config.id,
                                config,
                                policy.customGroups,
                                policy.proxyChains,
                            )
                        }.getOrElse { CustomGroupResolution() to ProxyChainResolution() }
                        _state.value = OrchestrationSnapshot(
                            profileId = config.id,
                            customGroups = groups,
                            proxyChains = chains,
                            isLive = false,
                        )
                    }
                }
        }
    }
}
