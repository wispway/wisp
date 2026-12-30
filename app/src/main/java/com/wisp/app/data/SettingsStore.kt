package com.wisp.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.compile.PerAppMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.wispDataStore: DataStore<Preferences> by preferencesDataStore(name = "wisp_settings")

data class AppSettings(
    val mode: String = "rule",
    val lastProxyMode: String = "rule",
    val savedSelections: Map<String, Map<String, String>> = emptyMap(),
    val perAppMode: PerAppMode = PerAppMode.ALL,
    val allowPackages: Set<String> = emptySet(),
    val disallowPackages: Set<String> = emptySet(),
    /** null = inherit current profile DNS settings. */
    val dnsDirect: String? = null,
    val dnsRemote: String? = null,
    /** null = inherit current profile Fake-IP setting. */
    val fakeIpOverride: Boolean? = null,
    val bootConnect: Boolean = false,
    val autoReconnect: Boolean = true,
    /** v1.9.0: automatically switch active manual SELECT node when health probing fails on a healthy link. */
    val autoFailover: Boolean = true,
    /** Legacy `speedtest_url` preference is intentionally not read anymore (v0.3.0). */
    val probeSecret: String = "",
    val logLevel: String = "info",
    val startNotice: String? = null,
    /** null = follow the system appearance; true/false = explicit override. */
    val darkTheme: Boolean? = null,
    /** v0.4.0 A: switch routing scheme by Wi-Fi SSID / cellular; default off, never overwrites persisted scheme. */
    val networkAutoScheme: Boolean = false,
    val wifiSchemeMap: Map<String, String> = emptyMap(),
    val cellularScheme: String? = null,
    /** v1.4.0: LAN HTTP+SOCKS5 mixed proxy sharing and static local DNS hosts. */
    val allowLan: Boolean = false,
    val mixedPort: Int = 7890,
    val customHosts: Map<String, String> = emptyMap(),
    /** v1.7.0: active update check cooldown & once-per-version dismissal (no user toggle needed). */
    val lastUpdateCheckAtMs: Long = 0L,
    val dismissedUpdateVersion: String? = null,
    /** v1.9.0: weekly Wi-Fi-only silent rule dataset check watermark. */
    val lastPolicyDataAutoCheckAtMs: Long = 0L,
    /** v2.0.0: TUN engine tuning & IPv6 controls. */
    val tunStack: String = com.wisp.core.compile.EffectiveSettings.TUN_STACK_GVISOR,
    val tunMtu: Int = 1500,
    val ipv6Enabled: Boolean = true,
    val fakeIpV6: Boolean = false,
    /** v2.0.0: Design System 2.0 & customizable workspace preferences. */
    val accentTheme: String = ACCENT_BLUE,
    val compactNodeList: Boolean = false,
    val hiddenDashboardCards: Set<String> = emptySet(),
    /** v2.2.0: customizable dashboard module ordering and routing service visibility. */
    val dashboardCardOrder: List<String> = DEFAULT_DASHBOARD_ORDER,
    val hiddenServiceCategories: Set<String> = emptySet(),
    val hiddenServiceIds: Set<String> = emptySet(),
    /** v2.2.1: customizable routing service category display order. */
    val serviceCategoryOrder: List<String> = emptyList(),
    /** v2.5.0: interface language preference (system / zh / en) & once-per-version welcome watermark. */
    val language: String = LANG_SYSTEM,
    val lastSeenWelcomeVersion: String? = null,
    val dismissedAnnouncementKeys: Set<String> = emptySet(),
    val expertMode: Boolean = false,
) {
    companion object {
        const val MODE_RULE = "rule"
        const val MODE_GLOBAL = "global"
        const val MODE_DIRECT = "direct"
        const val DEFAULT_MIXED_PORT = 7890
        const val LANG_SYSTEM = "system"
        const val LANG_ZH = "zh"
        const val LANG_EN = "en"
        const val ACCENT_BLUE = "blue"
        const val ACCENT_CYAN = "cyan"
        const val ACCENT_SLATE = "slate"
        const val ACCENT_AMBER = "amber"
        val ACCENT_THEMES = listOf(
            ACCENT_BLUE to "冰川蓝",
            ACCENT_CYAN to "极光青",
            ACCENT_SLATE to "石墨灰",
            ACCENT_AMBER to "琥珀金",
        )
        const val CARD_USAGE = "usage"
        const val CARD_CONNECTIVITY = "connectivity"
        const val CARD_PROFILE = "profile"
        const val CARD_PINNED_SERVICES = "pinned_services"
        const val CARD_LAST_SESSION = "last_session"
        const val CARD_HERO_EGRESS = "hero_egress"
        /** v2.2.0 reorderable Dashboard modules */
        const val MODULE_SPEED = "speed"
        const val MODULE_OUTBOUND = "outbound"
        const val MODULE_BENTO_PRIMARY = "bento_primary"
        const val MODULE_BENTO_SECONDARY = "bento_secondary"
        const val MODULE_SERVICE_PROBES = "service_probes"
        const val MODULE_LAN_SHARE = "lan_share"
        const val MODULE_PINNED_SERVICES = CARD_PINNED_SERVICES
        val DEFAULT_DASHBOARD_ORDER = listOf(
            MODULE_SPEED,
            MODULE_OUTBOUND,
            MODULE_BENTO_PRIMARY,
            MODULE_BENTO_SECONDARY,
            MODULE_SERVICE_PROBES,
            MODULE_LAN_SHARE,
            MODULE_PINNED_SERVICES,
        )

        fun normalizeOrder(raw: List<String>?, defaults: List<String>): List<String> {
            val valid = defaults.toSet()
            val out = LinkedHashSet<String>()
            raw.orEmpty().forEach { key -> if (key in valid) out.add(key) }
            defaults.forEach { out.add(it) }
            return out.toList()
        }

        fun normalizeDashboardOrder(raw: List<String>?): List<String> =
            normalizeOrder(raw, DEFAULT_DASHBOARD_ORDER)
        val LOG_LEVELS = listOf("trace", "debug", "info", "warn", "error")
        val DIRECT_DNS_PRESETS = listOf(
            "阿里 DNS" to "223.5.5.5",
            "阿里 DoH" to "https://223.5.5.5/dns-query",
            "腾讯 DNS" to "119.29.29.29",
            "腾讯 DoH" to "https://doh.pub/dns-query",
            "114 DNS" to "114.114.114.114",
        )
        val REMOTE_DOH_PRESETS = listOf(
            "Cloudflare" to "https://1.1.1.1/dns-query",
            "Google" to "https://dns.google/dns-query",
            "Quad9" to "https://dns.quad9.net/dns-query",
            "阿里 DoH" to "https://dns.alidns.com/dns-query",
        )
    }
}

/** Narrow settings surface used by profile storage/update code (fakeable in JVM tests). */
interface SettingsPort {
    val flow: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun replaceSelections(profileId: String, selections: Map<String, String>)
    suspend fun clearSelections(profileId: String)
}

/** Device-level preferences (CONTRACT §7.2). Profile-specific data stays in ProfileStore. */
class SettingsStore(context: Context) : SettingsPort {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val mode = stringPreferencesKey("mode")
        val lastProxyMode = stringPreferencesKey("last_proxy_mode")
        val savedSelections = stringPreferencesKey("saved_selections")
        val perAppMode = stringPreferencesKey("per_app_mode")
        val allowPackages = stringSetPreferencesKey("allow_packages")
        val disallowPackages = stringSetPreferencesKey("disallow_packages")
        val dnsDirect = stringPreferencesKey("dns_direct")
        val dnsRemote = stringPreferencesKey("dns_remote")
        val fakeIpOverride = intPreferencesKey("fake_ip_override")
        val bootConnect = booleanPreferencesKey("boot_connect")
        val autoReconnect = booleanPreferencesKey("auto_reconnect")
        val autoFailover = booleanPreferencesKey("auto_failover")
        val probeSecret = stringPreferencesKey("probe_secret")
        val logLevel = stringPreferencesKey("log_level")
        val startNotice = stringPreferencesKey("start_notice")
        val darkTheme = intPreferencesKey("dark_theme")
        val networkAutoScheme = booleanPreferencesKey("network_auto_scheme")
        val wifiSchemeMap = stringPreferencesKey("network_wifi_schemes")
        val cellularScheme = stringPreferencesKey("network_cellular_scheme")
        val allowLan = booleanPreferencesKey("allow_lan")
        val mixedPort = intPreferencesKey("mixed_port")
        val customHosts = stringPreferencesKey("custom_hosts")
        val lastUpdateCheckAtMs = longPreferencesKey("last_update_check_at_ms")
        val dismissedUpdateVersion = stringPreferencesKey("dismissed_update_version")
        val lastPolicyDataAutoCheckAtMs = longPreferencesKey("last_policy_data_auto_check_at_ms")
        val tunStack = stringPreferencesKey("tun_stack")
        val tunMtu = intPreferencesKey("tun_mtu")
        val ipv6Enabled = booleanPreferencesKey("ipv6_enabled")
        val fakeIpV6 = booleanPreferencesKey("fake_ip_v6")
        val accentTheme = stringPreferencesKey("accent_theme")
        val compactNodeList = booleanPreferencesKey("compact_node_list")
        val hiddenDashboardCards = stringSetPreferencesKey("hidden_dashboard_cards")
        val dashboardCardOrder = stringPreferencesKey("dashboard_card_order")
        val hiddenServiceCategories = stringSetPreferencesKey("hidden_service_categories")
        val hiddenServiceIds = stringSetPreferencesKey("hidden_service_ids")
        val serviceCategoryOrder = stringPreferencesKey("service_category_order")
        val language = stringPreferencesKey("app_language")
        val lastSeenWelcomeVersion = stringPreferencesKey("last_seen_welcome_version")
        val dismissedAnnouncementKeys = stringSetPreferencesKey("dismissed_announcement_keys")
        val expertMode = booleanPreferencesKey("expert_mode")
    }

    private fun validSchemeOrNull(value: String?): String? =
        if (value == "smart" || value == "original" || value == "proxy_only") value else null

    override val flow: Flow<AppSettings> = appContext.wispDataStore.data.map { p ->
        val selections = runCatching {
            json.decodeFromString<Map<String, Map<String, String>>>(p[Keys.savedSelections] ?: "{}")
        }.getOrDefault(emptyMap())
        val fake = p[Keys.fakeIpOverride] ?: -1
        val dark = p[Keys.darkTheme] ?: -1
        AppSettings(
            mode = normalizeMode(p[Keys.mode]) ?: AppSettings.MODE_RULE,
            lastProxyMode = normalizeProxyMode(p[Keys.lastProxyMode]) ?: AppSettings.MODE_RULE,
            savedSelections = selections,
            perAppMode = PerAppMode.fromKey(p[Keys.perAppMode]),
            allowPackages = p[Keys.allowPackages] ?: emptySet(),
            disallowPackages = p[Keys.disallowPackages] ?: emptySet(),
            dnsDirect = p[Keys.dnsDirect]?.takeIf { it.isNotBlank() },
            dnsRemote = p[Keys.dnsRemote]?.takeIf { it.isNotBlank() },
            fakeIpOverride = when (fake) {
                0 -> false
                1 -> true
                else -> null
            },
            bootConnect = p[Keys.bootConnect] ?: false,
            autoReconnect = p[Keys.autoReconnect] ?: true,
            autoFailover = p[Keys.autoFailover] ?: true,
            probeSecret = p[Keys.probeSecret]?.takeIf { it.isNotBlank() }.orEmpty(),
            logLevel = p[Keys.logLevel] ?: "info",
            startNotice = p[Keys.startNotice]?.takeIf { it.isNotBlank() },
            darkTheme = when (dark) {
                0 -> false
                1 -> true
                else -> null
            },
            networkAutoScheme = p[Keys.networkAutoScheme] ?: false,
            wifiSchemeMap = runCatching {
                json.decodeFromString<Map<String, String>>(p[Keys.wifiSchemeMap] ?: "{}")
            }.getOrDefault(emptyMap()).mapNotNull { (k, v) ->
                validSchemeOrNull(v)?.let { k.trim() to it }
            }.filter { it.first.isNotEmpty() }.toMap(),
            cellularScheme = validSchemeOrNull(p[Keys.cellularScheme]),
            allowLan = p[Keys.allowLan] ?: false,
            mixedPort = (p[Keys.mixedPort] ?: AppSettings.DEFAULT_MIXED_PORT).takeIf(LocalNetworkOptions::validPort) ?: AppSettings.DEFAULT_MIXED_PORT,
            customHosts = runCatching {
                json.decodeFromString<Map<String, String>>(p[Keys.customHosts] ?: "{}")
            }.getOrDefault(emptyMap()).filter { it.key.isNotBlank() && it.value.isNotBlank() },
            lastUpdateCheckAtMs = p[Keys.lastUpdateCheckAtMs] ?: 0L,
            dismissedUpdateVersion = p[Keys.dismissedUpdateVersion]?.takeIf { it.isNotBlank() },
            lastPolicyDataAutoCheckAtMs = p[Keys.lastPolicyDataAutoCheckAtMs] ?: 0L,
            tunStack = com.wisp.core.compile.EffectiveSettings.normalizeTunStack(p[Keys.tunStack]),
            tunMtu = (p[Keys.tunMtu] ?: 1500).coerceIn(1280, 9000),
            ipv6Enabled = p[Keys.ipv6Enabled] ?: true,
            fakeIpV6 = p[Keys.fakeIpV6] ?: false,
            accentTheme = p[Keys.accentTheme]?.takeIf { k -> AppSettings.ACCENT_THEMES.any { it.first == k } } ?: AppSettings.ACCENT_BLUE,
            compactNodeList = p[Keys.compactNodeList] ?: false,
            hiddenDashboardCards = p[Keys.hiddenDashboardCards] ?: emptySet(),
            dashboardCardOrder = AppSettings.normalizeDashboardOrder(
                p[Keys.dashboardCardOrder]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() },
            ),
            hiddenServiceCategories = p[Keys.hiddenServiceCategories] ?: emptySet(),
            hiddenServiceIds = p[Keys.hiddenServiceIds] ?: emptySet(),
            serviceCategoryOrder = runCatching {
                json.decodeFromString<List<String>>(p[Keys.serviceCategoryOrder] ?: "[]")
            }.getOrDefault(emptyList()).filter { it.isNotBlank() }.distinct(),
            language = when (p[Keys.language]?.lowercase()) {
                AppSettings.LANG_ZH -> AppSettings.LANG_ZH
                AppSettings.LANG_EN -> AppSettings.LANG_EN
                else -> AppSettings.LANG_SYSTEM
            },
            lastSeenWelcomeVersion = p[Keys.lastSeenWelcomeVersion]?.takeIf { it.isNotBlank() },
            dismissedAnnouncementKeys = p[Keys.dismissedAnnouncementKeys] ?: emptySet(),
            expertMode = p[Keys.expertMode] ?: false,
        )
    }

    override suspend fun current(): AppSettings = flow.first()

    private fun normalizeMode(value: String?): String? = when (value) {
        AppSettings.MODE_RULE, AppSettings.MODE_GLOBAL, AppSettings.MODE_DIRECT -> value
        else -> null
    }

    private fun normalizeProxyMode(value: String?): String? = when (value) {
        AppSettings.MODE_RULE, AppSettings.MODE_GLOBAL -> value
        else -> null
    }

    /** Commit only after the new VPN scope is active; refuse a stale confirmation. */
    internal suspend fun commitPerApp(expected: AppSettings, candidate: AppSettings) {
        appContext.wispDataStore.edit { prefs ->
            check(PerAppMode.fromKey(prefs[Keys.perAppMode]) == expected.perAppMode &&
                prefs[Keys.allowPackages].orEmpty() == expected.allowPackages &&
                prefs[Keys.disallowPackages].orEmpty() == expected.disallowPackages) { "代理范围已更改" }
            prefs[Keys.perAppMode] = candidate.perAppMode.key
            prefs[Keys.allowPackages] = candidate.allowPackages
            prefs[Keys.disallowPackages] = candidate.disallowPackages
        }
    }

    suspend fun setPerApp(mode: PerAppMode, allow: Set<String>, disallow: Set<String>) =
        appContext.wispDataStore.edit {
            it[Keys.perAppMode] = mode.key
            it[Keys.allowPackages] = allow
            it[Keys.disallowPackages] = disallow
        }

    suspend fun setMode(mode: String) = appContext.wispDataStore.edit {
        it[Keys.mode] = mode
        if (mode != AppSettings.MODE_DIRECT) it[Keys.lastProxyMode] = mode
    }

    override suspend fun replaceSelections(profileId: String, selections: Map<String, String>) {
        appContext.wispDataStore.edit { p ->
            val current = runCatching {
                json.decodeFromString<Map<String, Map<String, String>>>(p[Keys.savedSelections] ?: "{}")
            }.getOrDefault(emptyMap()).toMutableMap()
            if (selections.isEmpty()) current.remove(profileId) else current[profileId] = selections
            p[Keys.savedSelections] = json.encodeToString<Map<String, Map<String, String>>>(current)
        }
    }

    override suspend fun clearSelections(profileId: String) {
        appContext.wispDataStore.edit { p ->
            val current = runCatching {
                json.decodeFromString<Map<String, Map<String, String>>>(p[Keys.savedSelections] ?: "{}")
            }.getOrDefault(emptyMap()).toMutableMap()
            current.remove(profileId)
            p[Keys.savedSelections] = json.encodeToString<Map<String, Map<String, String>>>(current)
        }
    }




    internal suspend fun commitNetwork(next: AppSettings) = appContext.wispDataStore.edit { prefs ->
        if (next.dnsDirect == null) prefs.remove(Keys.dnsDirect) else prefs[Keys.dnsDirect] = next.dnsDirect
        if (next.dnsRemote == null) prefs.remove(Keys.dnsRemote) else prefs[Keys.dnsRemote] = next.dnsRemote
        if (next.fakeIpOverride == null) prefs.remove(Keys.fakeIpOverride)
        else prefs[Keys.fakeIpOverride] = if (next.fakeIpOverride) 1 else 0
        require(LocalNetworkOptions.validPort(next.mixedPort))
        prefs[Keys.allowLan] = next.allowLan
        prefs[Keys.mixedPort] = next.mixedPort
        prefs[Keys.customHosts] = json.encodeToString(next.customHosts)
        prefs[Keys.tunStack] = com.wisp.core.compile.EffectiveSettings.normalizeTunStack(next.tunStack)
        prefs[Keys.tunMtu] = next.tunMtu.coerceIn(1280, 9000)
        prefs[Keys.ipv6Enabled] = next.ipv6Enabled
        prefs[Keys.fakeIpV6] = next.fakeIpV6
    }

    suspend fun setAccentTheme(theme: String) = appContext.wispDataStore.edit {
        it[Keys.accentTheme] = theme
    }

    suspend fun toggleCompactNodeList() = appContext.wispDataStore.edit {
        it[Keys.compactNodeList] = !(it[Keys.compactNodeList] ?: false)
    }

    suspend fun setCompactNodeList(compact: Boolean) = appContext.wispDataStore.edit {
        it[Keys.compactNodeList] = compact
    }

    suspend fun setExpertMode(enabled: Boolean) = appContext.wispDataStore.edit {
        it[Keys.expertMode] = enabled
    }

    suspend fun setHiddenDashboardCards(hidden: Set<String>) = appContext.wispDataStore.edit {
        it[Keys.hiddenDashboardCards] = hidden
    }

    suspend fun setDashboardCardOrder(order: List<String>) = appContext.wispDataStore.edit {
        it[Keys.dashboardCardOrder] = AppSettings.normalizeDashboardOrder(order).joinToString(",")
    }

    suspend fun setHiddenServiceCategories(hidden: Set<String>) = appContext.wispDataStore.edit {
        it[Keys.hiddenServiceCategories] = hidden
    }

    suspend fun setHiddenServiceIds(hidden: Set<String>) = appContext.wispDataStore.edit {
        it[Keys.hiddenServiceIds] = hidden
    }

    suspend fun setServiceCategoryOrder(order: List<String>) = appContext.wispDataStore.edit {
        val clean = order.filter { s -> s.isNotBlank() }.distinct()
        if (clean.isEmpty()) it.remove(Keys.serviceCategoryOrder)
        else it[Keys.serviceCategoryOrder] = json.encodeToString(clean)
    }

    suspend fun setBootConnect(enabled: Boolean) = appContext.wispDataStore.edit { it[Keys.bootConnect] = enabled }

    suspend fun setAutoReconnect(enabled: Boolean) = appContext.wispDataStore.edit { it[Keys.autoReconnect] = enabled }

    suspend fun setAutoFailover(enabled: Boolean) = appContext.wispDataStore.edit { it[Keys.autoFailover] = enabled }

    suspend fun setNetworkAutoScheme(enabled: Boolean) =
        appContext.wispDataStore.edit { it[Keys.networkAutoScheme] = enabled }

    suspend fun setWifiScheme(ssid: String, scheme: String?) {
        val cleanSsid = ssid.trim().removeSurrounding("\"").trim()
        if (cleanSsid.isEmpty()) return
        val valid = validSchemeOrNull(scheme)
        appContext.wispDataStore.edit { p ->
            val current = runCatching {
                json.decodeFromString<Map<String, String>>(p[Keys.wifiSchemeMap] ?: "{}")
            }.getOrDefault(emptyMap()).toMutableMap()
            if (valid == null) current.remove(cleanSsid) else current[cleanSsid] = valid
            p[Keys.wifiSchemeMap] = json.encodeToString(current)
        }
    }

    suspend fun setCellularScheme(scheme: String?) = appContext.wispDataStore.edit {
        val valid = validSchemeOrNull(scheme)
        if (valid == null) it.remove(Keys.cellularScheme) else it[Keys.cellularScheme] = valid
    }

    /** Creates the loopback probe credential once per install; it never leaves app-private storage. */
    suspend fun ensureProbeSecret(): String {
        if (current().probeSecret.isNotEmpty()) return current().probeSecret
        return appContext.wispDataStore.edit { p ->
            if (p[Keys.probeSecret].isNullOrBlank()) {
                val bytes = ByteArray(18)
                java.security.SecureRandom().nextBytes(bytes)
                p[Keys.probeSecret] = bytes.joinToString("") { "%02x".format(it) }
            }
        }.let { readSecret() }
    }

    private suspend fun readSecret(): String = appContext.wispDataStore.data.let { ds -> ds.first()[Keys.probeSecret].orEmpty() }

    suspend fun setLogLevel(level: String) = appContext.wispDataStore.edit { it[Keys.logLevel] = level }

    suspend fun setDarkTheme(dark: Boolean?) = appContext.wispDataStore.edit {
        if (dark == null) it.remove(Keys.darkTheme) else it[Keys.darkTheme] = if (dark) 1 else 0
    }

    suspend fun setLanguage(language: String) = appContext.wispDataStore.edit {
        val clean = when (language.lowercase()) {
            AppSettings.LANG_ZH -> AppSettings.LANG_ZH
            AppSettings.LANG_EN -> AppSettings.LANG_EN
            else -> AppSettings.LANG_SYSTEM
        }
        it[Keys.language] = clean
    }

    suspend fun setLastSeenWelcomeVersion(version: String) = appContext.wispDataStore.edit {
        val clean = version.trim()
        if (clean.isEmpty()) it.remove(Keys.lastSeenWelcomeVersion)
        else it[Keys.lastSeenWelcomeVersion] = clean
    }

    suspend fun setStartNotice(text: String?) = appContext.wispDataStore.edit {
        if (text.isNullOrBlank()) it.remove(Keys.startNotice) else it[Keys.startNotice] = text
    }

    suspend fun recordUpdateChecked(atMs: Long) = appContext.wispDataStore.edit {
        it[Keys.lastUpdateCheckAtMs] = atMs
    }

    suspend fun dismissUpdateVersion(versionName: String?) = appContext.wispDataStore.edit {
        if (versionName.isNullOrBlank()) it.remove(Keys.dismissedUpdateVersion)
        else it[Keys.dismissedUpdateVersion] = versionName.trim()
    }

    suspend fun recordPolicyDataChecked(atMs: Long) = appContext.wispDataStore.edit {
        it[Keys.lastPolicyDataAutoCheckAtMs] = atMs
    }

    suspend fun dismissAnnouncement(key: String) = appContext.wispDataStore.edit { p ->
        val clean = key.trim()
        if (clean.isEmpty()) return@edit
        val next = (p[Keys.dismissedAnnouncementKeys] ?: emptySet()) + clean
        p[Keys.dismissedAnnouncementKeys] = if (next.size > 64) next.toList().takeLast(64).toSet() else next
    }
}
