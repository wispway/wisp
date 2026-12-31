package com.wisp.app.data

import com.wisp.core.model.ChangeSummary
import com.wisp.core.model.Diagnostic
import com.wisp.core.model.WispConfig
import com.wisp.core.model.WispJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

@Serializable
data class ProfileSummary(
    val id: String,
    val name: String,
    val updatedAt: String,
    val sourceKind: String,
    /** Full subscription URL stays only in private storage; UI shows only [sourceHost]. */
    val sourceUrl: String? = null,
    val sourceHost: String? = null,
    val nodes: Int = 0,
    val groups: Int = 0,
    val rules: Int = 0,
    val ruleSets: Int = 0,
    val revision: String,
    val warningCount: Int = 0,
    /** Compatibility conversion notes captured during import/refresh (credential-free). */
    val importWarnings: List<String> = emptyList(),
    /** Last successful subscription fetch/import time (ISO-8601). Failed updates never change it. */
    val lastSuccessAt: String? = null,
    /** Latest valid `Subscription-Userinfo` fields; null when absent or invalid. Never synthesized. */
    val userinfo: SubscriptionUserinfo? = null,
    /** Only category and location are needed to show and retry unresolved resources. */
    val resourceWarnings: List<Diagnostic> = emptyList(),
    /** Rule-mode scheme (smart/original/proxy_only). null = profile created before v0.3.0 → original. */
    val scheme: String? = null,
    /** Latest validated background update waiting to be applied; never more than one. */
    val pendingUpdate: PendingUpdate? = null,
    /** Add/remove/change summary of the last applied content update (never credentials/URLs). */
    val lastChanges: ChangeSummary? = null,
    /** v1.9.0: verbatim notices from Announce header, inline STATUS=, or structural placeholder nodes. */
    val notices: List<com.wisp.core.parse.SubscriptionNotice> = emptyList(),
    /** v1.9.0: subscription provider web portal URL (`Profile-Web-Page-Url` / `Support-Url`). */
    val webPageUrl: String? = null,
    /** v1.9.0: optional user-defined node exclusion keywords applied during import/refresh. */
    val excludeKeywords: List<String> = emptyList(),
    /** v1.9.0: optional per-subscription request mode (`clash` full vs `base64` raw links). */
    val userAgentMode: String? = null,
    /** v2.2.0: per-subscription fetch path (`null`/`auto`, `proxy`, `direct`). */
    val fetchProxyMode: String? = null,
    /** v2.2.0: optional custom HTTP User-Agent string overriding preset `userAgentMode`. */
    val customUserAgent: String? = null,
    /** v2.2.0: filter airport status/traffic/expiry pseudo-nodes by name and preserve as notices. */
    val stripInfoNodes: Boolean = false,
    /** v2.2.0: optional regular expression excluding matching node names on refresh. */
    val excludeRegex: String? = null,
    /** v2.2.0: ordered node display-name replacement rules applied on refresh. */
    val renameRules: List<com.wisp.core.parse.NodeRenameRule> = emptyList(),
    /** Provider advice only, never changes the user's update schedule. */
    val suggestedIntervalHours: Int? = null,
    val vaultId: String? = null,
)

@Serializable
data class PendingUpdate(
    val revision: String,
    val createdAt: String,
    val changes: ChangeSummary = ChangeSummary(),
    val warnings: List<Diagnostic> = emptyList(),
    val fetchedAt: String? = null,
    val requiresConfirmation: Boolean = false,
)

@Serializable
data class ProfileIndex(
    val currentId: String? = null,
    val profiles: List<ProfileSummary> = emptyList(),
)

@Serializable
data class CachedResource(
    val kind: String,
    val key: String,
    val url: String,
    val format: String? = null,
    val behavior: String? = null,
    val ruleSetId: String? = null,
    /** Relative to filesDir. */
    val cachePath: String,
    val sha256: String,
)

@Serializable
data class StoredManifest(
    val resources: List<CachedResource> = emptyList(),
)

object SummaryFields {
    const val KIND_GEOSITE = "geosite"
    const val KIND_GEOIP = "geoip"
    const val KIND_RULESET = "ruleset"
}

fun hostOfUrl(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return try {
        val uri = URI(url)
        uri.host?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }
}

/** File layout: profiles/index.json, profiles/<id>/<revision>/, rule_cache/, exports/ (CONTRACT §7.1). */
class ProfileStore(val filesDir: File) {
    companion object {
        private val random = SecureRandom()
        fun newProfileId(): String {
            val bytes = ByteArray(6)
            random.nextBytes(bytes)
            return "p_" + bytes.joinToString("") { "%02x".format(it) }
        }

        fun newRevision(): String {
            val bytes = ByteArray(3)
            random.nextBytes(bytes)
            val ts = System.currentTimeMillis().toString(36)
            return ts + "-" + bytes.joinToString("") { "%02x".format(it) }
        }

        fun sanitizeName(raw: String?, fallback: String): String {
            val cleaned = raw.orEmpty().replace(Regex("[\\r\\n\\t\\u0000-\\u001f]"), " ").trim().take(64)
            return cleaned.ifBlank { fallback }
        }

        fun safeFileName(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().take(60).ifBlank { "wisp" }
    }

    private val profilesDir = File(filesDir, "profiles")
    private val indexFile = File(profilesDir, "index.json")
    private val exportsDir = File(filesDir, "exports")
    private val cacheDir = File(filesDir, "rule_cache")

    init {
        profilesDir.mkdirs()
        exportsDir.mkdirs()
        cacheDir.mkdirs()
    }

    fun exportsDir(): File = exportsDir

    fun cacheDir(): File = cacheDir

    fun profileDir(profileId: String): File = File(profilesDir, profileId)

    fun revisionDir(profileId: String, revision: String): File = File(profileDir(profileId), revision)

    fun readIndex(): ProfileIndex {
        if (!indexFile.exists()) return ProfileIndex()
        // A read failure is not an empty index: startup GC must never delete all revisions.
        return WispJson.json.decodeFromString<ProfileIndex>(indexFile.readText())
    }

    fun writeIndex(index: ProfileIndex) {
        writeTextAtomic(indexFile, WispJson.json.encodeToString(index))
    }

    fun writeRevision(profileId: String, revision: String, config: WispConfig, resources: List<CachedResource>) {
        val dir = revisionDir(profileId, revision)
        if (dir.exists()) throw IllegalStateException("revision already exists")
        dir.mkdirs()
        writeTextAtomic(File(dir, "config.json"), WispJson.json.encodeToString(config))
        writeTextAtomic(File(dir, "resources.json"), WispJson.json.encodeToString(StoredManifest(resources)))
    }

    fun updateConfigInPlace(profileId: String, revision: String, config: WispConfig) {
        val dir = revisionDir(profileId, revision)
        writeTextAtomic(File(dir, "config.json"), WispJson.json.encodeToString(config))
    }

    fun readConfig(profileId: String, revision: String): WispConfig? {
        val file = File(revisionDir(profileId, revision), "config.json")
        if (!file.exists()) return null
        return try {
            WispJson.json.decodeFromString<WispConfig>(file.readText())
        } catch (_: Throwable) {
            null
        }
    }

    fun readManifest(profileId: String, revision: String): List<CachedResource> {
        val file = File(revisionDir(profileId, revision), "resources.json")
        if (!file.exists()) return emptyList()
        return try {
            WispJson.json.decodeFromString<StoredManifest>(file.readText()).resources
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun revisionExists(profileId: String, revision: String): Boolean =
        File(revisionDir(profileId, revision), "config.json").exists()

    fun deleteRevision(profileId: String, revision: String) {
        runCatching { revisionDir(profileId, revision).deleteRecursively() }
    }

    fun deleteProfile(profileId: String) {
        runCatching { profileDir(profileId).deleteRecursively() }
    }

    fun pruneRevisions(profileId: String, keepRevisions: Set<String>) {
        val dir = profileDir(profileId)
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in keepRevisions) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    /** Removes unreferenced revision directories and stale work directories left by a crash/kill. */
    fun cleanupOnStartup() {
        val index = readIndex()
        val referenced = index.profiles.associate { p ->
            p.id to (listOfNotNull(p.revision, p.pendingUpdate?.revision).toSet())
        }
        profilesDir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val keep = referenced[child.name]
                child.listFiles()?.forEach { rev ->
                    if (rev.isDirectory && (keep == null || rev.name !in keep)) runCatching { rev.deleteRecursively() }
                }
                if (!referenced.containsKey(child.name)) runCatching { child.deleteRecursively() }
            }
        }
        runCatching { File(filesDir, "work").listFiles()?.forEach { it.deleteRecursively() } }
        // Prune exports older than 24 hours.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        exportsDir.listFiles()?.forEach { if (it.lastModified() < cutoff) runCatching { it.delete() } }
    }

    fun cleanupUnreferencedCache(manifests: List<List<CachedResource>>) {
        val keep = manifests.flatten().map { File(filesDir, it.cachePath).absolutePath }.toSet()
        cacheDir.listFiles()?.forEach { sourceDir ->
            if (sourceDir.isDirectory) {
                sourceDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.absolutePath !in keep) runCatching { f.delete() }
                }
                if (sourceDir.listFiles()?.isEmpty() == true) runCatching { sourceDir.delete() }
            }
        }
    }
}

/** Replace the last good file only after its complete successor has been written. */
@Synchronized
internal fun writeTextAtomic(file: File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".tmp")
    try {
        tmp.writeText(text)
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        if (tmp.isFile) tmp.delete()
    }
}
