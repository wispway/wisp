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

/**
 * Calm 3-row display model for the Home Dashboard `ConnectivityBentoCard` (v2.2.1).
 * Keeps visual symmetry with `DefaultProxyBentoCard` and `ProfileStatusBentoCard`.
 */
data class ConnectivityBentoDisplay(
    val headline: String,
    val subline: String,
    val running: Boolean,
    val hasResult: Boolean,
    val warnHeadline: Boolean = false,
    val warnSubline: Boolean = false,
)

fun connectivityBentoDisplay(state: ConnectivityUiState): ConnectivityBentoDisplay {
    val s = state.summary
    val keys = state.catalog.entryKeys
    val bestMs = state.results.entries
        .asSequence()
        .filter { it.key in keys }
        .mapNotNull { (it.value as? SpeedState.Success)?.delayMs }
        .minOrNull()
    val failedCount = (s.completed - s.ok).coerceAtLeast(0)
    val addressFailed = state.addresses.values.any { it is AddressCheckState.Failed }

    return when {
        state.testingOne || state.preparing -> ConnectivityBentoDisplay(
            headline = "测速中…",
            subline = "正在准备节点",
            running = true,
            hasResult = s.completed > 0,
        )
        state.running -> {
            val checkingSubs = s.completed == s.total &&
                state.addresses.values.any { it is AddressCheckState.Checking }
            ConnectivityBentoDisplay(
                headline = if (s.total > 0) "${s.completed} / ${s.total}" else "测速中…",
                subline = when {
                    checkingSubs -> "检查订阅地址"
                    bestMs != null -> "最快 $bestMs ms"
                    else -> "测试进度"
                },
                running = true,
                hasResult = true,
            )
        }
        state.probeError != null -> ConnectivityBentoDisplay(
            headline = "测试异常",
            subline = "轻触查看原因",
            running = false,
            hasResult = true,
            warnHeadline = true,
            warnSubline = true,
        )
        s.completed == 0 -> ConnectivityBentoDisplay(
            headline = "一键测速",
            subline = if (state.lastRunCancelled) "上次已取消" else "轻触测试节点",
            running = false,
            hasResult = false,
        )
        s.ok == 0 -> ConnectivityBentoDisplay(
            headline = "未测得",
            subline = if (addressFailed) "订阅地址异常" else "全部超时",
            running = false,
            hasResult = true,
            warnHeadline = true,
            warnSubline = true,
        )
        else -> {
            val headline = if (s.total == 1 && bestMs != null) "$bestMs ms" else "${s.ok} / ${s.total}"
            val (subline, warnSub) = when {
                addressFailed -> "订阅地址异常" to true
                bestMs != null -> "最快 $bestMs ms" to false
                failedCount > 0 -> "$failedCount 个超时" to true
                else -> "全部可用" to false
            }
            ConnectivityBentoDisplay(
                headline = headline,
                subline = subline,
                running = false,
                hasResult = true,
                warnHeadline = false,
                warnSubline = warnSub,
            )
        }
    }
}
