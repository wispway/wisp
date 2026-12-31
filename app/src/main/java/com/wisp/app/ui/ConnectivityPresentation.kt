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
    val noReply: Boolean = false,
) {
    enum class Kind { UNTESTED, RUNNING, COMPLETED, PARTIAL }
}

fun connectivityRowDisplay(state: ConnectivityUiState, latencyVisible: Boolean = false, en: Boolean = AppLang.isEnglish): ConnectivityRowDisplay {
    val s = state.summary
    fun t(zh: String, e: String) = if (en) e else zh
    val text = when {
        state.testingOne -> t("测试中", "Testing")
        state.preparing -> t("准备中", "Preparing")
        state.running && s.completed == s.total && state.addresses.values.any { it is AddressCheckState.Checking } -> t("检查订阅中", "Checking subs")
        state.running -> "${s.completed}/${s.total}"
        state.probeError != null -> t("测试异常", "Test error")
        state.lastRunCancelled && s.completed == 0 -> t("已取消", "Cancelled")
        s.completed == 0 -> null
        s.completed < s.total -> if (en) "${s.completed}/${s.total} tested" else "${s.completed}/${s.total} 已测"
        s.total == 1 && latencyVisible -> t("查看结果", "View result")
        s.total == 1 -> when (val result = state.results[state.catalog.entries.single().key]) {
            is SpeedState.Success -> "${result.delayMs} ms"
            else -> t("未测得", "No reply")
        }
        else -> if (en) "${s.ok}/${s.total} ok" else "${s.ok}/${s.total} 可用"
    }
    val kind = when {
        state.running -> ConnectivityRowDisplay.Kind.RUNNING
        text == null -> ConnectivityRowDisplay.Kind.UNTESTED
        s.total > 0 && s.completed == s.total && state.probeError == null -> ConnectivityRowDisplay.Kind.COMPLETED
        else -> ConnectivityRowDisplay.Kind.PARTIAL
    }
    return ConnectivityRowDisplay(
        kind, text, state.running,
        if (text == null) t("测试全部节点", "Test all nodes") else if (en) "Connectivity $text, view details" else "连通性测试 $text，查看明细",
        noReply = kind == ConnectivityRowDisplay.Kind.COMPLETED && s.total == 1 && s.ok == 0 && !latencyVisible,
    )
}

fun addressCheckLabel(st: AddressCheckState?, en: Boolean = AppLang.isEnglish): String = when (st) {
    null, is AddressCheckState.Untested -> if (en) "Untested" else "未测"
    is AddressCheckState.Checking -> if (en) "Checking" else "检查中"
    is AddressCheckState.Reachable -> if (en) "Reachable" else "可达"
    is AddressCheckState.Failed -> if (en) "Unreachable" else "不可达"
    is AddressCheckState.Cancelled -> if (en) "Cancelled" else "已取消"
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

fun connectivityBentoDisplay(state: ConnectivityUiState, en: Boolean = AppLang.isEnglish): ConnectivityBentoDisplay {
    val s = state.summary
    fun t(zh: String, e: String) = if (en) e else zh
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
            headline = t("测速中…", "Testing…"),
            subline = t("正在准备节点", "Preparing nodes"),
            running = true,
            hasResult = s.completed > 0,
        )
        state.running -> {
            val checkingSubs = s.completed == s.total &&
                state.addresses.values.any { it is AddressCheckState.Checking }
            ConnectivityBentoDisplay(
                headline = if (s.total > 0) "${s.completed} / ${s.total}" else t("测速中…", "Testing…"),
                subline = when {
                    checkingSubs -> t("检查订阅地址", "Checking sub URL")
                    bestMs != null -> if (en) "Best $bestMs ms" else "最快 $bestMs ms"
                    else -> t("测试进度", "Testing")
                },
                running = true,
                hasResult = true,
            )
        }
        state.probeError != null -> ConnectivityBentoDisplay(
            headline = t("测试异常", "Test Error"),
            subline = t("轻触查看原因", "Tap for details"),
            running = false,
            hasResult = true,
            warnHeadline = true,
            warnSubline = true,
        )
        s.completed == 0 -> ConnectivityBentoDisplay(
            headline = t("一键测速", "Speed Test"),
            subline = if (state.lastRunCancelled) t("上次已取消", "Cancelled") else "",
            running = false,
            hasResult = false,
        )
        s.ok == 0 -> ConnectivityBentoDisplay(
            headline = t("未测得", "No Reply"),
            subline = if (addressFailed) t("订阅地址异常", "Sub URL error") else t("全部超时", "All timed out"),
            running = false,
            hasResult = true,
            warnHeadline = true,
            warnSubline = true,
        )
        else -> {
            val headline = if (s.total == 1 && bestMs != null) "$bestMs ms" else "${s.ok} / ${s.total}"
            val (subline, warnSub) = when {
                addressFailed -> t("订阅地址异常", "Sub URL error") to true
                bestMs != null -> (if (en) "Best $bestMs ms" else "最快 $bestMs ms") to false
                failedCount > 0 -> (if (en) "$failedCount timed out" else "$failedCount 个超时") to true
                else -> t("全部可用", "All reachable") to false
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
