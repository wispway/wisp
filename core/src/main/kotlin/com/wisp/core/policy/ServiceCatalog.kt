package com.wisp.core.policy

import com.wisp.core.model.WispJson
import kotlinx.serialization.Serializable

/**
 * Built-in or hot-updated service definition for Wisp's Service Routing Center (v1.10.0).
 * Separates user-facing service names (ChatGPT, YouTube, GitHub) from underlying domain/IP/app lists.
 */
@Serializable
data class ServiceDefinition(
    val id: String,
    val name: String,
    val category: String,
    val probeUrl: String = "",
    val domains: List<String> = emptyList(),
    val domainSuffixes: List<String> = emptyList(),
    val ipCidrs: List<String> = emptyList(),
    val androidPackages: List<String> = emptyList(),
) {
    /** Recommended smart-group preference preset when creating a dedicated group for this service. */
    fun recommendedSmartPreference(): String = when (category) {
        "AI 服务", "开发与办公" -> SmartPreference.RELIABILITY
        "影音娱乐" -> SmartPreference.THROUGHPUT
        "社交通讯" -> SmartPreference.LOW_LATENCY
        else -> SmartPreference.BALANCED
    }
}

@Serializable
data class ServiceCatalogData(
    val version: String = "2026-12-26",
    val services: List<ServiceDefinition> = emptyList(),
) {
    fun byId(id: String): ServiceDefinition? = services.firstOrNull { it.id == id }

    fun categories(): List<String> = services.map { it.category }.distinct()

    fun inCategory(category: String): List<ServiceDefinition> = services.filter { it.category == category }
}

/**
 * User's routing choice and optional underlying-rule customization for one curated service (v1.10.0).
 * Abstract targets and custom groups are shared; profile-owned nodes and groups are local overrides.
 */
@Serializable
data class ServicePolicy(
    val serviceId: String,
    /** PolicyTargets value (`DIRECT`, `PROXY`, `REJECT`, `GROUP:cg_*`, `GROUP:<id>`, `NODE:<id>`), or `FOLLOW`. */
    val target: String = SERVICE_FOLLOW,
    /** Extra domains/suffixes added by the user for this service. */
    val customAddDomains: List<String> = emptyList(),
    /** Built-in domains/suffixes explicitly disabled by the user for this service. */
    val disabledDefaultDomains: List<String> = emptyList(),
    /** Whether to also route this service's mapped Android app packages when supported. */
    val includeApps: Boolean = true,
    /** Opt-in pinning to Home screen (default false to keep Home minimal). */
    val pinnedOnHome: Boolean = false,
) {
    val isActive: Boolean
        get() = target.isNotBlank() && target != SERVICE_FOLLOW
}

const val SERVICE_FOLLOW = "FOLLOW"

/** Effective compiled/evaluated rule payload for one active [ServicePolicy] merged with its [ServiceDefinition]. */
data class EffectiveServiceRules(
    val serviceId: String,
    val serviceName: String,
    val domains: List<String>,
    val domainSuffixes: List<String>,
    val ipCidrs: List<String>,
    val androidPackages: List<String>,
) {
    val hasNetworkRules: Boolean get() = domains.isNotEmpty() || domainSuffixes.isNotEmpty() || ipCidrs.isNotEmpty()

    fun matchesDomain(host: String): Boolean {
        val h = normalizeDomain(host)
        if (h.isEmpty()) return false
        for (d in domains) if (h == d) return true
        for (s in domainSuffixes) if (h == s || h.endsWith(".$s")) return true
        return false
    }

    fun matchesIp(address: ByteArray): Boolean =
        ipCidrs.any { IpPrefix.parse(it)?.contains(address) == true }
}

object ServiceRuleResolver {
    fun resolve(def: ServiceDefinition, policy: ServicePolicy): EffectiveServiceRules {
        val disabled = policy.disabledDefaultDomains.mapTo(HashSet()) { normalizeDomain(it) }
        val exact = def.domains.map(::normalizeDomain).filter { it.isNotEmpty() && it !in disabled }.toMutableList()
        val suffixes = def.domainSuffixes.map(::normalizeDomain).filter { it.isNotEmpty() && it !in disabled }.toMutableList()
        for (raw in policy.customAddDomains) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            if (clean.startsWith("=")) {
                normalizeDomain(clean.removePrefix("=")).takeIf { it.isNotEmpty() }?.let { exact += it }
            } else {
                normalizeDomain(clean.removePrefix(".")).takeIf { it.isNotEmpty() }?.let { suffixes += it }
            }
        }
        val cidrs = def.ipCidrs.filter { IpPrefix.parse(it) != null }.distinct()
        val pkgs = if (policy.includeApps) def.androidPackages.filter { it.isNotBlank() }.distinct() else emptyList()
        return EffectiveServiceRules(
            serviceId = def.id,
            serviceName = def.name,
            domains = exact.distinct(),
            domainSuffixes = suffixes.distinct(),
            ipCidrs = cidrs,
            androidPackages = pkgs,
        )
    }
}

/** Bundled & hot-updatable service catalog singleton (pure JVM, zero Android deps). */
object BundledServiceCatalog {
    private val bundled: ServiceCatalogData by lazy { loadBundled() }

    @Volatile
    private var overrideCatalog: ServiceCatalogData? = null

    val data: ServiceCatalogData get() = overrideCatalog ?: bundled

    val isOverridden: Boolean get() = overrideCatalog != null

    fun parseJson(rawJson: String): ServiceCatalogData? = runCatching {
        val parsed = WispJson.json.decodeFromString(ServiceCatalogData.serializer(), rawJson)
        val valid = parsed.services.filter { it.id.isNotBlank() && it.name.isNotBlank() && it.category.isNotBlank() }
        if (valid.isEmpty() || valid.distinctBy { it.id }.size != valid.size) null else parsed.copy(services = valid)
    }.getOrNull()

    fun installOverride(rawJson: String, minServices: Int = 5): ServiceCatalogData? {
        val parsed = parseJson(rawJson) ?: return null
        if (parsed.services.size < minServices) return null
        overrideCatalog = parsed
        return parsed
    }

    fun clearOverride() {
        overrideCatalog = null
    }

    private fun loadBundled(): ServiceCatalogData {
        val text = BundledServiceCatalog::class.java
            .getResourceAsStream("/com/wisp/core/policy/services.json")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return ServiceCatalogData()
        return parseJson(text) ?: ServiceCatalogData()
    }
}
