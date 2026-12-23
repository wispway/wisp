package com.wisp.app.data

import com.wisp.app.corebridge.CoreConnection
import com.wisp.app.service.ConnectionUi
import com.wisp.app.service.toUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Active connections snapshot from the kernel, capped to 200 displayed rows; kernel total is kept. */
class ConnectionStore {
    private val _connections = MutableStateFlow<List<ConnectionUi>>(emptyList())
    val connections: StateFlow<List<ConnectionUi>> = _connections.asStateFlow()
    private val _total = MutableStateFlow(0)
    val total: StateFlow<Int> = _total.asStateFlow()

    fun update(list: List<CoreConnection>) {
        _total.value = list.size
        _connections.value = list.sortedByDescending { it.createdAtMs }.take(200).map { it.toUi() }
    }

    fun clear() {
        _total.value = 0
        _connections.value = emptyList()
    }
}
