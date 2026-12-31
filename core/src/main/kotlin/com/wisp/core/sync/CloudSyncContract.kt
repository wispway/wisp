package com.wisp.core.sync

import com.wisp.core.compile.LocalNetworkOptions
import com.wisp.core.model.WispJson
import com.wisp.core.policy.AdSettings
import com.wisp.core.policy.CustomGroupDef
import com.wisp.core.policy.CustomRuleSet
import com.wisp.core.policy.PersonalRule
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.ProxyChainDef
import com.wisp.core.policy.ServicePolicy
import com.wisp.core.util.NetUtil
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Three-tier cloud data classification for Wisp Account & cross-device sync (v1.8.0):
 * - [STANDARD_SYNC]: rules, platform-scoped app policies, ad lists, scenes, UI preferences.
 * - [E2EE_VAULT]: subscription URLs, node credentials, attached-node topology — encrypted
 *   client-side with a user-held passphrase before upload (zero-knowledge server design).
 * - [LOCAL_ONLY]: connection history, usage totals, speed-test cache, node quality ledger.
 */
enum class SyncDataTier {
    STANDARD_SYNC,
    E2EE_VAULT,
    LOCAL_ONLY,
}

@Serializable
data class SyncRecord<T>(
    val id: String,
    val updatedAtMs: Long,
    val originDeviceId: String = "",
    val deleted: Boolean = false,
    val value: T? = null,
)

@Serializable
data class SyncSceneRecord(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val trigger: String,
    val ssid: String? = null,
    val scheme: String? = null,
    val mode: String? = null,
    val allowLan: Boolean? = null,
    val appOverrides: Map<String, String> = emptyMap(),
)

@Serializable
data class SyncRuleSetDef(
    val id: String,
    val name: String,
    val url: String,
    val format: String = "srs",
    val behavior: String = "",
    val target: String = PolicyTargets.PROXY,
    val enabled: Boolean = true,
    val autoUpdate: Boolean = true,
) {
    fun isValid(): Boolean =
        CustomRuleSet.SAFE_ID.matches(id) &&
            name.isNotBlank() &&
            NetUtil.isValidHttpsUrl(url.trim()) &&
            (format == "srs" || (format in setOf("yaml", "text") && behavior in setOf("domain", "ipcidr", "classical"))) &&
            PolicyTargets.isGlobalAllowed(target)

    fun toCustomRuleSet(existing: CustomRuleSet? = null): CustomRuleSet {
        val cache = existing?.takeIf {
            it.id == id && it.url == url.trim() && it.format == format && it.behavior == behavior
        }
        return CustomRuleSet(
            id = id,
            name = name,
            url = url.trim(),
            format = format,
            behavior = behavior,
            target = target,
            profileId = null,
            enabled = enabled,
            autoUpdate = autoUpdate,
            updatedAtMs = cache?.updatedAtMs ?: 0L,
            entryCount = cache?.entryCount ?: 0,
            sizeBytes = cache?.sizeBytes ?: 0L,
            cachePath = cache?.cachePath,
            sha256 = cache?.sha256,
            lastError = cache?.lastError,
        )
    }

    companion object {
        fun from(rs: CustomRuleSet): SyncRuleSetDef = SyncRuleSetDef(
            id = rs.id,
            name = rs.name,
            url = rs.url,
            format = rs.format,
            behavior = rs.behavior,
            target = rs.target,
            enabled = rs.enabled,
            autoUpdate = rs.autoUpdate,
        )
    }
}

/** Stable, credential-free node identity key shared across Android & Desktop favorites. */
object NodeFavoriteKey {
    // Validate the wire shape without resolving hosts or restricting future protocols.
    private val pattern = Regex("""[a-z0-9_-]+\|[\p{L}\p{Nd}._:%-]+\|[1-9][0-9]{0,4}""")

    fun isValid(key: String): Boolean = pattern.matches(key) && key.substringAfterLast('|').toInt() <= 65535

    fun forNode(type: String, server: String, port: Int): String =
        "${type.trim().lowercase()}|${server.trim().lowercase()}|$port"
}

/**
 * Cross-platform versioned sync envelope (Android + future Windows/macOS).
 * Platform-specific app policies are strictly isolated by platform key so Android never clobbers
 * Windows app rules and vice versa.
 */
@Serializable
data class SyncPayload(
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val schemaVersion: Int = SCHEMA_VERSION,
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
    val globalRules: List<SyncRecord<PersonalRule>> = emptyList(),
    val adSettings: SyncRecord<AdSettings>? = null,
    val androidAppPolicies: List<SyncRecord<String>> = emptyList(),
    val windowsAppPolicies: List<SyncRecord<String>> = emptyList(),
    val scenes: List<SyncRecord<SyncSceneRecord>> = emptyList(),
    /** v2.0.0 backend interface alignment: cross-device orchestration policies (zero credentials). */
    val customGroups: List<SyncRecord<CustomGroupDef>> = emptyList(),
    val servicePolicies: List<SyncRecord<ServicePolicy>> = emptyList(),
    val proxyChains: List<SyncRecord<ProxyChainDef>> = emptyList(),
    /** v2.9.0: global remote rule-sets & per-domain DNS upstream mappings (optional for backward compatibility). */
    val customRuleSets: List<SyncRecord<SyncRuleSetDef>> = emptyList(),
    val dnsMappings: List<SyncRecord<String>> = emptyList(),
    /** v3.1.0: cross-device favorite/pinned node keys (type|server|port, zero credentials). */
    val favoriteNodes: List<SyncRecord<Boolean>> = emptyList(),
) {
    fun activeFavoriteKeys(): Set<String> = SyncMergeEngine.mergeRecords(favoriteNodes, emptyList()).first
        .filter { !it.deleted && it.value == true }.mapTo(mutableSetOf()) { it.id }

    fun isSupported(): Boolean {
        fun <T> SyncRecord<T>.valid(key: ((T) -> String)? = null): Boolean =
            id.isNotBlank() && (deleted || (value != null && (key == null || key(value) == id)))
        return schemaVersion in 1..SCHEMA_VERSION && revision in 0 until Long.MAX_VALUE &&
            globalRules.all { it.valid(PersonalRule::id) } && adSettings?.valid() != false &&
            androidAppPolicies.all { it.valid() } && windowsAppPolicies.all { it.valid() } &&
            scenes.all { it.valid(SyncSceneRecord::id) } && customGroups.all { it.valid(CustomGroupDef::id) } &&
            servicePolicies.all { it.valid(ServicePolicy::serviceId) } && proxyChains.all { it.valid(ProxyChainDef::id) } &&
            customRuleSets.all { it.valid(SyncRuleSetDef::id) && (it.deleted || it.value?.isValid() == true) } &&
            dnsMappings.all {
                it.valid() &&
                    LocalNetworkOptions.host(it.id) != null &&
                    (it.deleted || NetUtil.isValidDirectDns(it.value.orEmpty()))
            } &&
            favoriteNodes.all { it.valid() && NodeFavoriteKey.isValid(it.id) }
    }

    companion object {
        const val SCHEMA_VERSION = 2
    }
}

data class SyncMergeResult(
    val merged: SyncPayload,
    val localOnlyChanges: Int,
    val remoteChangesApplied: Int,
    val conflictsResolved: Int,
    val remoteFavoritesApplied: Int = 0,
)

/**
 * Deterministic LWW + Soft-Delete Tombstone merge engine (pure JVM).
 * Guarantees convergence across offline Android + desktop clients without losing rules or
 * resurrecting deleted entries.
 */
object SyncMergeEngine {
    private fun tieKey(value: Any?): String = with(WispJson.compact) {
        when (value) {
            null -> ""
            is String -> encodeToString(value)
            is SyncSceneRecord -> encodeToString(value.copy(appOverrides = value.appOverrides.toSortedMap()))
            is PersonalRule -> encodeToString(value)
            is AdSettings -> encodeToString(value)
            is CustomGroupDef -> encodeToString(value)
            is ServicePolicy -> encodeToString(value)
            is ProxyChainDef -> encodeToString(value)
            is SyncRuleSetDef -> encodeToString(value)
            else -> value.toString()
        }
    }

    private fun <T> newer(a: SyncRecord<T>, b: SyncRecord<T>): SyncRecord<T> {
        val order = compareValuesBy(a, b, { it.updatedAtMs }, { it.deleted }, { it.originDeviceId }, { it.id })
        return when {
            order > 0 || a == b -> a
            order < 0 -> b
            tieKey(a.value) >= tieKey(b.value) -> a
            else -> b
        }
    }

    private fun <T> byId(records: List<SyncRecord<T>>): Map<String, SyncRecord<T>> =
        records.groupingBy { it.id }.reduce { _, a, b -> newer(a, b) }

    fun <T> mergeRecords(
        local: List<SyncRecord<T>>,
        remote: List<SyncRecord<T>>,
    ): Triple<List<SyncRecord<T>>, Int, Int> {
        val localById = byId(local)
        val remoteById = byId(remote)
        val allIds = (localById.keys + remoteById.keys).sorted()
        var remoteApplied = 0
        var conflicts = 0
        val out = allIds.map { id ->
            val (winner, applied, conflict) = mergeSingle(localById[id], remoteById[id])
            remoteApplied += applied
            conflicts += conflict
            checkNotNull(winner)
        }
        return Triple(out, remoteApplied, conflicts)
    }

    fun <T> mergeSingle(
        local: SyncRecord<T>?,
        remote: SyncRecord<T>?,
    ): Triple<SyncRecord<T>?, Int, Int> = when {
        local == remote || remote == null -> Triple(local, 0, 0)
        local == null -> Triple(remote, 1, 0)
        newer(local, remote) === remote -> Triple(remote, 1, 1)
        else -> Triple(local, 0, 1)
    }

    fun merge(local: SyncPayload, remote: SyncPayload): SyncMergeResult {
        require(local.isSupported() && remote.isSupported())
        val (rules, r1, c1) = mergeRecords(local.globalRules, remote.globalRules)
        val (ads, r2, c2) = mergeSingle(local.adSettings, remote.adSettings)
        val (androidApps, r3, c3) = mergeRecords(local.androidAppPolicies, remote.androidAppPolicies)
        val (winApps, r4, c4) = mergeRecords(local.windowsAppPolicies, remote.windowsAppPolicies)
        val (scenes, r5, c5) = mergeRecords(local.scenes, remote.scenes)
        val (customGroups, r6, c6) = mergeRecords(local.customGroups, remote.customGroups)
        val (servicePolicies, r7, c7) = mergeRecords(local.servicePolicies, remote.servicePolicies)
        val (proxyChains, r8, c8) = mergeRecords(local.proxyChains, remote.proxyChains)
        val (customRuleSets, r9, c9) = mergeRecords(local.customRuleSets, remote.customRuleSets)
        val (dnsMappings, r10, c10) = mergeRecords(local.dnsMappings, remote.dnsMappings)
        val (favoriteNodes, r11, c11) = mergeRecords(local.favoriteNodes, remote.favoriteNodes)

        val remoteApplied = r1 + r2 + r3 + r4 + r5 + r6 + r7 + r8 + r9 + r10 + r11
        val conflicts = c1 + c2 + c3 + c4 + c5 + c6 + c7 + c8 + c9 + c10 + c11
        val merged = SyncPayload(
            schemaVersion = SyncPayload.SCHEMA_VERSION,
            revision = maxOf(local.revision, remote.revision),
            updatedAtMs = maxOf(local.updatedAtMs, remote.updatedAtMs),
            globalRules = rules,
            adSettings = ads,
            androidAppPolicies = androidApps,
            windowsAppPolicies = winApps,
            scenes = scenes,
            customGroups = customGroups,
            servicePolicies = servicePolicies,
            proxyChains = proxyChains,
            customRuleSets = customRuleSets,
            dnsMappings = dnsMappings,
            favoriteNodes = favoriteNodes,
        )
        val localChanges = countDifferences(merged, remote)
        return SyncMergeResult(
            merged = if (remoteApplied > 0 || localChanges > 0) merged.copy(revision = merged.revision + 1) else merged,
            localOnlyChanges = localChanges,
            remoteChangesApplied = remoteApplied,
            conflictsResolved = conflicts,
            remoteFavoritesApplied = r11,
        )
    }

    private fun countDifferences(a: SyncPayload, b: SyncPayload): Int {
        var count = 0
        val bRules = byId(b.globalRules)
        count += a.globalRules.count { bRules[it.id] != it }
        if (a.adSettings != b.adSettings) count++
        val bAnd = byId(b.androidAppPolicies)
        count += a.androidAppPolicies.count { bAnd[it.id] != it }
        val bWin = byId(b.windowsAppPolicies)
        count += a.windowsAppPolicies.count { bWin[it.id] != it }
        val bScenes = byId(b.scenes)
        count += a.scenes.count { bScenes[it.id] != it }
        val bGroups = byId(b.customGroups)
        count += a.customGroups.count { bGroups[it.id] != it }
        val bServices = byId(b.servicePolicies)
        count += a.servicePolicies.count { bServices[it.id] != it }
        val bChains = byId(b.proxyChains)
        count += a.proxyChains.count { bChains[it.id] != it }
        val bRuleSets = byId(b.customRuleSets)
        count += a.customRuleSets.count { bRuleSets[it.id] != it }
        val bDns = byId(b.dnsMappings)
        count += a.dnsMappings.count { bDns[it.id] != it }
        val bFavs = byId(b.favoriteNodes)
        count += a.favoriteNodes.count { bFavs[it.id] != it }
        return count
    }
}

/** Zero-knowledge client-encrypted vault envelope for sensitive subscription/node data. */
@Serializable
data class EncryptedVaultBlob(
    val version: Int = 1,
    val algorithm: String = "AES-256-GCM",
    val kdf: String = "PBKDF2WithHmacSHA256",
    val iterations: Int = DEFAULT_ITERATIONS,
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String,
) {
    companion object {
        const val DEFAULT_ITERATIONS = 120_000
    }
}

/**
 * Plaintext schema stored inside [EncryptedVaultBlob] for zero-knowledge cross-device
 * subscription & manual-profile sync (encrypted client-side before upload).
 */
@Serializable
data class VaultProfileEntry(
    val id: String,
    val name: String,
    val sourceUrl: String? = null,
    val rawContent: String? = null,
    val updatedAtMs: Long = 0L,
    val deleted: Boolean = false,
) {
    // Only locally generated IDs can be reused as filesystem keys. Keep other wire IDs as metadata.
    fun localIdOrNull(): String? = id.takeIf { LOCAL_ID.matches(it) }

    fun matches(profileId: String, url: String?): Boolean =
        if (sourceUrl.isNullOrBlank()) url.isNullOrBlank() && id == profileId
        else !url.isNullOrBlank() && subscriptionKey(sourceUrl) == subscriptionKey(url)

    companion object {
        private val LOCAL_ID = Regex("p_[0-9a-f]{12}")

        // Scheme and host are case-insensitive; paths, user info and query tokens are not.
        internal fun subscriptionKey(raw: String): String {
            val value = raw.trim()
            val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return value
            if (uri.host == null || uri.scheme == null) return value
            val authority = uri.rawAuthority
            val hostPort = authority.substringAfterLast('@')
            return uri.scheme.lowercase() + "://" + authority.dropLast(hostPort.length) +
                hostPort.lowercase() + value.substring(uri.scheme.length + 3 + authority.length)
        }
    }
}

@Serializable
data class VaultPayload(
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val schemaVersion: Int = SCHEMA_VERSION,
    val updatedAtMs: Long = 0L,
    val profiles: List<VaultProfileEntry> = emptyList(),
) {
    fun isSupported(): Boolean = schemaVersion in 1..SCHEMA_VERSION && profiles.all {
        it.id.isNotBlank() && (it.rawContent == null || it.rawContent.toByteArray(Charsets.UTF_8).size <= MAX_MANUAL_RAW_BYTES)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_MANUAL_RAW_BYTES = 256 * 1024

        /**
         * Parses [raw] strictly as a [VaultPayload] only when it carries an explicit `profiles` array,
         * preventing arbitrary legacy JSON blobs from silently decoding into an empty vault.
         */
        fun decodeOrNull(raw: String): VaultPayload? = runCatching {
            val obj = WispJson.json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject ?: return null
            if (obj["profiles"] !is kotlinx.serialization.json.JsonArray) return null
            WispJson.json.decodeFromString(serializer(), raw).takeIf { it.isSupported() }
        }.getOrNull()
    }
}

object VaultMergeEngine {
    private fun keyOf(entry: VaultProfileEntry): String {
        val url = entry.sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
        return if (url != null) "url:${VaultProfileEntry.subscriptionKey(url)}" else "id:${entry.id}"
    }

    // A metadata-only manual export (e.g. an oversized file) must not erase a usable backup.
    private val precedence = compareBy<VaultProfileEntry>(
        { it.deleted || !it.sourceUrl.isNullOrBlank() || !it.rawContent.isNullOrBlank() },
        { it.updatedAtMs }, { it.deleted }, { it.id }, { it.name }, { it.sourceUrl }, { it.rawContent },
    )

    fun merge(local: VaultPayload, remote: VaultPayload): VaultPayload {
        require(local.isSupported() && remote.isSupported()) { "Unsupported vault schema" }
        val byKey = linkedMapOf<String, VaultProfileEntry>()
        for (entry in remote.profiles.asSequence() + local.profiles) {
            val key = keyOf(entry)
            val previous = byKey[key]
            if (previous == null || precedence.compare(entry, previous) > 0) byKey[key] = entry
        }
        val mergedList = byKey.entries.sortedWith(
            compareByDescending<Map.Entry<String, VaultProfileEntry>> { it.value.updatedAtMs }.thenBy { it.key },
        ).map { it.value }
        val maxTs = maxOf(
            local.updatedAtMs,
            remote.updatedAtMs,
            mergedList.maxOfOrNull { it.updatedAtMs } ?: 0L,
        )
        return VaultPayload(
            schemaVersion = VaultPayload.SCHEMA_VERSION,
            updatedAtMs = maxTs,
            profiles = mergedList,
        )
    }
}

/**
 * Pure JVM zero-knowledge AES-256-GCM + PBKDF2 vault encryption for [SyncDataTier.E2EE_VAULT].
 * Bound to [accountId] via GCM AAD so ciphertexts cannot be replayed across different accounts.
 */
object CloudVaultCrypto {
    private val secureRandom = SecureRandom()
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun encrypt(
        plaintext: String,
        passphrase: String,
        accountId: String,
        iterations: Int = EncryptedVaultBlob.DEFAULT_ITERATIONS,
    ): EncryptedVaultBlob {
        require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
        require(accountId.isNotBlank()) { "Account ID must not be blank" }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveKey(passphrase, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD("wisp-vault-v1:${accountId.trim()}".toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        return EncryptedVaultBlob(
            version = 1,
            iterations = iterations,
            saltB64 = enc.encodeToString(salt),
            ivB64 = enc.encodeToString(iv),
            ciphertextB64 = enc.encodeToString(ciphertext),
        )
    }

    fun decrypt(
        blob: EncryptedVaultBlob,
        passphrase: String,
        accountId: String,
    ): String? {
        if (blob.algorithm != "AES-256-GCM" || blob.kdf != "PBKDF2WithHmacSHA256") return null
        if (blob.version != 1 || passphrase.isEmpty() || accountId.isBlank()) return null
        if (blob.iterations !in 10_000..1_000_000) return null
        return runCatching {
            val dec = Base64.getDecoder()
            val salt = dec.decode(blob.saltB64)
            val iv = dec.decode(blob.ivB64)
            val ciphertext = dec.decode(blob.ciphertextB64)
            val key = deriveKey(passphrase, salt, blob.iterations)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD("wisp-vault-v1:${accountId.trim()}".toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val secret = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
            SecretKeySpec(secret.encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
