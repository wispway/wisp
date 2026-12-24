package com.wisp.app.ui

import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.ConnectivityUiState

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

fun connectivityRowDisplay(state: ConnectivityUiState): ConnectivityRowDisplay {
    val s = state.summary
    return when {
        state.running -> ConnectivityRowDisplay(
            kind = ConnectivityRowDisplay.Kind.RUNNING,
            text = "${s.completed}/${s.total}",
            running = true,
            contentDescription = "正在连通性测试，已完成 ${s.completed}/${s.total}，点击查看明细",
        )
        s.total == 0 -> ConnectivityRowDisplay(
            kind = ConnectivityRowDisplay.Kind.UNTESTED,
            text = null,
            running = false,
            contentDescription = "连通性测试，点击查看全部来源明细",
        )
        s.completed == s.total -> ConnectivityRowDisplay(
            kind = ConnectivityRowDisplay.Kind.COMPLETED,
            text = "${s.ok}/${s.total} 可用",
            running = false,
            contentDescription = "连通性测试 ${s.ok}/${s.total} 可用，点击查看明细",
        )
        s.completed > 0 -> ConnectivityRowDisplay(
            kind = ConnectivityRowDisplay.Kind.PARTIAL,
            text = "${s.completed}/${s.total} 已测",
            running = false,
            contentDescription = "已测 ${s.completed}/${s.total} 个节点，点击查看明细",
        )
        else -> ConnectivityRowDisplay(
            kind = ConnectivityRowDisplay.Kind.UNTESTED,
            text = null,
            running = false,
            contentDescription = "连通性测试未开始，点击查看明细",
        )
    }
}

fun addressCheckLabel(st: AddressCheckState?): String = when (st) {
    null, is AddressCheckState.Untested -> "未测"
    is AddressCheckState.Checking -> "检查中"
    is AddressCheckState.Reachable -> "可达"
    is AddressCheckState.Failed -> "不可达"
    is AddressCheckState.Cancelled -> "已取消"
}
