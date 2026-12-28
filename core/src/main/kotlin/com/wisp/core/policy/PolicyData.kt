package com.wisp.core.policy

import com.wisp.core.util.Hashing
import java.net.InetAddress

/** One domain rule set: suffix matches the domain itself and all subdomains (boundary-safe). */
data class DomainRuleSet(
    val suffixes: List<String> = emptyList(),
    val exact: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = suffixes.isEmpty() && exact.isEmpty() && keywords.isEmpty()
    val size: Int get() = suffixes.size + exact.size + keywords.size

    /** True for a valid DNS name (not an IP literal). */
    fun matches(host: String): Boolean {
        val h = normalizeDomain(host)
        if (h.isEmpty()) return false
        for (p in exact) if (h == p) return true
        for (p in suffixes) if (h == p || h.endsWith(".$p")) return true
        for (k in keywords) if (h.contains(k)) return true
        return false
    }

    fun addSuffix(domain: String) = copy(suffixes = (suffixes + domain).distinct())
    fun addExact(domain: String) = copy(exact = (exact + domain).distinct())
}

fun normalizeDomain(value: String): String =
    value.trim().trimEnd('.').lowercase()

/** Parsed CIDR prefix; IPv4 uses 4 bytes and IPv6 uses 16. */
class IpPrefix private constructor(
    val bytes: ByteArray,
    val bits: Int,
    val text: String,
) {
    fun contains(address: ByteArray): Boolean {
        if (address.size != bytes.size || bits > bytes.size * 8) return false
        var remaining = bits
        for (i in bytes.indices) {
            if (remaining <= 0) break
            val take = minOf(8, remaining)
            val mask = (0xFF shl (8 - take)) and 0xFF
            if ((bytes[i].toInt() and mask) != (address[i].toInt() and mask)) return false
            remaining -= take
        }
        return true
    }

    /** True when every IP matched by [other] is also matched by this prefix. */
    fun subsumes(other: IpPrefix): Boolean =
        bytes.size == other.bytes.size && bits <= other.bits && contains(other.bytes)

    companion object {
        fun parse(text: String): IpPrefix? {
            val raw = text.trim()
            val slash = raw.indexOf('/')
            if (slash <= 0) return null
            val host = raw.substring(0, slash)
            val bits = raw.substring(slash + 1).toIntOrNull() ?: return null
            val address = parseIpAddress(host) ?: return null
            val maxBits = address.size * 8
            if (bits !in 0..maxBits) return null
            val masked = address.copyOf()
            var remaining = bits
            for (i in masked.indices) {
                if (remaining >= 8) {
                    remaining -= 8
                    continue
                }
                val keep = (0xFF shl (8 - remaining)) and 0xFF
                masked[i] = (masked[i].toInt() and keep).toByte()
                remaining = 0
            }
            val canonical = try {
                InetAddress.getByAddress(masked).hostAddress ?: host
            } catch (_: Throwable) {
                host
            }
            return IpPrefix(masked, bits, "$canonical/$bits")
        }
    }
}

/** Numeric IP parsing only; never performs DNS resolution. */
fun parseIpAddress(value: String): ByteArray? {
    val raw = value.trim().removeSurrounding("[", "]")
    if (raw.isEmpty()) return null
    val looksV4 = raw.count { it == '.' } == 3 && raw.all { it.isDigit() || it == '.' }
    val looksV6 = raw.contains(':') && raw.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' }
    if (!looksV4 && !looksV6) return null
    val clean = raw.substringBefore('%')
    return try {
        val addr = InetAddress.getByName(clean)
        val bytes = addr.address
        if (bytes.size == 4 || bytes.size == 16) bytes else null
    } catch (_: Throwable) {
        null
    }
}

fun isIpAddress(value: String): Boolean = parseIpAddress(value) != null

/** Bundled policy datasets (CONTRACT §10 B): no first-run network dependency. */
data class PolicyDatasetInfo(
    val file: String,
    val sourceUrl: String,
    val sourceSha256: String,
    val license: String,
    val description: String,
    val entries: Int,
    val sha256: String,
)

data class PolicyData(
    val domesticDomains: DomainRuleSet = DomainRuleSet(),
    val domesticIps: List<IpPrefix> = emptyList(),
    val adDomains: DomainRuleSet = DomainRuleSet(),
    val version: String = "unavailable",
    val datasetInfo: List<PolicyDatasetInfo> = emptyList(),
) {
    val hasDomesticDomains: Boolean get() = !domesticDomains.isEmpty
    val hasDomesticIps: Boolean get() = domesticIps.isNotEmpty()
    val hasAdDomains: Boolean get() = !adDomains.isEmpty

    fun domesticIpMatches(address: ByteArray): Boolean = domesticIps.any { it.contains(address) }
}

object BundledPolicyData {
    const val VERSION = "2026-12-24"

    val metadata: List<PolicyDatasetInfo> = listOf(
        PolicyDatasetInfo(
            file = "domestic_domains.txt",
            sourceUrl = "https://cdn.jsdelivr.net/gh/Loyalsoldier/domain-list-custom@release/cn.txt",
            sourceSha256 = "4ab0d4e3ab298be0fd9adaa7ac5411efdfb15a6f7e12ece12acf095ce1b610a1",
            license = "MIT",
            description = "Loyalsoldier/domain-list-custom cn.txt (snapshot 2026-12-24)",
            entries = 6855,
            sha256 = "06e13cb121459789dc689c9c97afcaa9fc2d88dc5f31cb77968705b7ed7ba744",
        ),
        PolicyDatasetInfo(
            file = "domestic_ips.txt",
            sourceUrl = "https://cdn.jsdelivr.net/gh/Loyalsoldier/surge-rules@release/cncidr.txt",
            sourceSha256 = "2dbe48eb7c013bc588404f75cfe34c071af429742b3527325b407b5f01306772",
            license = "GPL-3.0",
            description = "Loyalsoldier/surge-rules cncidr.txt (snapshot 2026-12-24)",
            entries = 5427,
            sha256 = "ab01c19a9e27616dd9ce8695e19718b97f3d6b83f81d1f7c8a932b124db3a9e9",
        ),
        PolicyDatasetInfo(
            file = "ad_domains.txt",
            sourceUrl = "https://cdn.jsdelivr.net/gh/Loyalsoldier/domain-list-custom@release/category-ads-all.txt",
            sourceSha256 = "0b968796fcda6f3ce31f5281638cdcfd8e8908ff3d3935a9632403ba893ffd91",
            license = "MIT",
            description = "Loyalsoldier/domain-list-custom category-ads-all.txt (snapshot 2026-12-24)",
            entries = 916,
            sha256 = "1b789e0a49f916f657728e2a106d32fb9e4b4e7535fda5c2ccd86a10323f054a",
        ),
    )

    private val bundledData: PolicyData by lazy { load() }

    @Volatile
    private var overrideData: PolicyData? = null

    /** Active policy datasets: returns verified hot-updated override if installed, otherwise bundled APK snapshot. */
    val data: PolicyData get() = overrideData ?: bundledData

    /** True when a verified online hot-update dataset is currently overriding the APK snapshot. */
    val isOverridden: Boolean get() = overrideData != null

    /**
     * Installs a verified hot-update dataset atomically. Enforces minimum entry counts so truncated or
     * malformed payloads can never degrade smart routing or ad blocking. Returns null on validation failure.
     */
    fun installOverride(
        version: String,
        domesticDomainsText: String?,
        domesticIpsText: String?,
        adDomainsText: String?,
        minDomesticDomains: Int = 500,
        minDomesticIps: Int = 500,
        minAdDomains: Int = 100,
        beforePublish: () -> Boolean = { true },
    ): PolicyData? {
        val cleanVersion = version.trim()
        if (cleanVersion.isEmpty()) return null
        val base = bundledData
        val dom = if (domesticDomainsText != null) {
            parseDomainRules(domesticDomainsText).takeIf { it.size >= minDomesticDomains } ?: return null
        } else base.domesticDomains
        val ips = if (domesticIpsText != null) {
            parseDomesticIps(domesticIpsText).takeIf { it.size >= minDomesticIps } ?: return null
        } else base.domesticIps
        val ads = if (adDomainsText != null) {
            parseDomainRules(adDomainsText).takeIf { it.size >= minAdDomains } ?: return null
        } else base.adDomains

        val next = PolicyData(
            domesticDomains = dom,
            domesticIps = ips,
            adDomains = ads,
            version = cleanVersion,
            datasetInfo = metadata,
        )
        if (!beforePublish()) return null
        overrideData = next
        return next
    }

    /** Reverts immediately to the verified APK-bundled snapshot. */
    fun clearOverride() {
        overrideData = null
    }

    fun parseDomesticIps(text: String): List<IpPrefix> =
        text.lineSequence().mapNotNull { IpPrefix.parse(it) }.toList()

    fun parseDomainRules(text: String): DomainRuleSet {
        val suffixes = ArrayList<String>()
        val exact = ArrayList<String>()
        for (line in text.lineSequence()) {
            val l = line.trim()
            when {
                l.startsWith("suffix:") -> normalizeDomain(l.removePrefix("suffix:")).takeIf { it.isNotEmpty() }?.let { suffixes += it }
                l.startsWith("exact:") -> normalizeDomain(l.removePrefix("exact:")).takeIf { it.isNotEmpty() }?.let { exact += it }
            }
        }
        return DomainRuleSet(suffixes.distinct(), exact.distinct())
    }

    private fun load(): PolicyData {
        fun verified(file: String): String? {
            val info = metadata.firstOrNull { it.file == file } ?: return null
            val bytes = BundledPolicyData::class.java.getResourceAsStream("/com/wisp/core/policy/$file")
                ?.use { it.readBytes() } ?: return null
            if (Hashing.sha256Hex(bytes) != info.sha256) return null
            return bytes.toString(Charsets.UTF_8)
        }
        val domainsText = verified("domestic_domains.txt")
        val ipsText = verified("domestic_ips.txt")
        val adsText = verified("ad_domains.txt")
        val ips = ipsText?.let(::parseDomesticIps).orEmpty()
        val adsOk = adsText != null
        return PolicyData(
            domesticDomains = domainsText?.let(::parseDomainRules) ?: DomainRuleSet(),
            domesticIps = ips,
            adDomains = if (adsOk) parseDomainRules(adsText!!) else DomainRuleSet(),
            version = VERSION,
            datasetInfo = metadata,
        )
    }
}
