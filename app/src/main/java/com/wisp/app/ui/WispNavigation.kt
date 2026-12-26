package com.wisp.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import com.wisp.app.feature.profiles.ImportKind
import com.wisp.core.policy.PolicyScope

/**
 * Top-level full-screen pushed routes in Wisp 2.0 (hiding the 4-tab bottom navigation bar).
 * Heavy multi-step forms & management flows live here instead of cramped bottom sheets.
 */
@Immutable
sealed interface AppRoute {
    val routeKey: String

    data object Settings : AppRoute {
        override val routeKey: String = "settings"
    }

    data class Profiles(
        val pendingImport: ImportKind? = null,
        val nonce: Long = System.nanoTime(),
    ) : AppRoute {
        override val routeKey: String = "profiles"
    }

    data class CustomGroupEditor(val groupId: String? = null) : AppRoute {
        override val routeKey: String = "custom-group-${groupId ?: "new"}"
    }

    data class ProxyChainEditor(val chainId: String? = null) : AppRoute {
        override val routeKey: String = "proxy-chain-${chainId ?: "new"}"
    }

    data class NodeDiagnostics(val profileId: String, val nodeId: String) : AppRoute {
        override val routeKey: String = "node-diag-$profileId-$nodeId"
    }

    data class SiteDiagnosis(
        val profileId: String,
        val initialHost: String = "",
        val appPackage: String? = null,
    ) : AppRoute {
        override val routeKey: String = "site-diag-$profileId-$initialHost"
    }

    data class AppInspector(val initialPackage: String? = null) : AppRoute {
        override val routeKey: String = "app-inspector-${initialPackage ?: "pick"}"
    }

    data class RuleEditor(
        val profileId: String,
        val ruleId: String? = null,
        val initialScope: PolicyScope? = null,
    ) : AppRoute {
        override val routeKey: String = "rule-editor-$profileId-${ruleId ?: "new"}"
    }
}

class RouteNavigator {
    val backStack = mutableStateListOf<AppRoute>()

    val current: AppRoute? get() = backStack.lastOrNull()
    val isInSubRoute: Boolean get() = backStack.isNotEmpty()

    fun push(route: AppRoute) {
        if (backStack.lastOrNull()?.routeKey == route.routeKey) return
        backStack.add(route)
    }

    fun replace(route: AppRoute) {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
        backStack.add(route)
    }

    fun pop(): Boolean {
        if (backStack.isEmpty()) return false
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    fun popToRoot() {
        backStack.clear()
    }
}

val LocalRouteNavigator = staticCompositionLocalOf<RouteNavigator?> { null }
