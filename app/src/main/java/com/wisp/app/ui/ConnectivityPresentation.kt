package com.wisp.app.ui

import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.ConnectivityUiState
import com.wisp.app.data.SpeedState

/** Pure display model for the home "连通性测试" row so gauge → progress → result never changes layout. */
data class ConnectivityRowDisplay(
    val kind: Kind,
    /** null renders the gauge icon; otherwise rendered in a fixed-min-width right-aligned slot. */
    val text: String?,
    val running: Boolean,
    val contentDescription: String,
) {
    enum class Kind { UNTESTED, RUNNING, COMPLETED, PARTIAL }
}

fun connectivityRowDisplay(state: ConnectivityUiState, latencyVisible: Boolean = false): ConnectivityRowDisplay {
    val s = state.summary
    val text = when {
        state.testingOne -> "测试中"
        state.preparing -> "准备中"
        state.running && s.completed == s.total && state.addresses.values.any { it is AddressCheckState.Checking } -> "检查订阅中"
        state.running -> "${s.completed}/${s.total}"
        state.probeError != null -> "测试异常"
        state.lastRunCancelled && s.completed == 0 -> "已取消"
        s.completed == 0 -> null
        s.completed < s.total -> "${s.completed}/${s.total} 已测"
        s.total == 1 && latencyVisible -> "查看结果"
        s.total == 1 -> when (val result = state.results[state.catalog.entries.single().key]) {
            is SpeedState.Success -> "${result.delayMs} ms"
            else -> "未测得"
        }
        else -> "${s.ok}/${s.total} 可用"
    }
    val kind = when {
        state.running -> ConnectivityRowDisplay.Kind.RUNNING
        text == null -> ConnectivityRowDisplay.Kind.UNTESTED
        s.total > 0 && s.completed == s.total && state.probeError == null -> ConnectivityRowDisplay.Kind.COMPLETED
        else -> ConnectivityRowDisplay.Kind.PARTIAL
    }
    return ConnectivityRowDisplay(
        kind, text, state.running,
        if (text == null) "测试全部节点" else "连通性测试 $text，查看明细",
    )
}

fun addressCheckLabel(st: AddressCheckState?): String = when (st) {
    null, is AddressCheckState.Untested -> "未测"
    is AddressCheckState.Checking -> "检查中"
    is AddressCheckState.Reachable -> "可达"
    is AddressCheckState.Failed -> "不可达"
    is AddressCheckState.Cancelled -> "已取消"
}
