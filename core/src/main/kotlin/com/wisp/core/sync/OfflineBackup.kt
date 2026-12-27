package com.wisp.core.sync

import com.wisp.core.model.WispJson
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * Plaintext payload stored inside a local portable `.wisp` encrypted backup file.
 * Carries both cross-platform routing policy ([syncPayload]) and subscriptions/manual profiles ([vault]).
 */
@Serializable
data class WispOfflineSnapshot(
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val platform: String = "",
    val syncPayload: SyncPayload = SyncPayload(),
    val vault: VaultPayload = VaultPayload(),
) {
    fun isSupported(): Boolean =
        schemaVersion in 1..SCHEMA_VERSION && syncPayload.isSupported() && vault.isSupported()

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

@Serializable
data class WispOfflineBackupEnvelope(
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val format: String = FORMAT_MAGIC,
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val version: Int = 1,
    val encrypted: EncryptedVaultBlob,
) {
    companion object {
        const val FORMAT_MAGIC = "wisp-backup"
        const val MAX_BACKUP_BYTES = 4 * 1024 * 1024
    }
}

/**
 * Pure JVM zero-knowledge offline `.wisp` backup encryption & decryption.
 * Uses AES-256-GCM + PBKDF2WithHmacSHA256 with a dedicated AAD domain so offline files
 * cannot be confused with cloud account vault blobs.
 */
object WispOfflineBackupCrypto {
    private const val BACKUP_AAD_SCOPE = "offline-backup-v1"

    fun seal(
        snapshot: WispOfflineSnapshot,
        passphrase: String,
        iterations: Int = EncryptedVaultBlob.DEFAULT_ITERATIONS,
    ): String {
        require(passphrase.length >= 6) { "Passphrase must be at least 6 characters" }
        require(snapshot.isSupported()) { "Unsupported offline snapshot payload" }
        val plaintext = WispJson.compact.encodeToString(WispOfflineSnapshot.serializer(), snapshot)
        val blob = CloudVaultCrypto.encrypt(
            plaintext = plaintext,
            passphrase = passphrase,
            accountId = BACKUP_AAD_SCOPE,
            iterations = iterations,
        )
        val envelope = WispOfflineBackupEnvelope(encrypted = blob)
        return WispJson.json.encodeToString(WispOfflineBackupEnvelope.serializer(), envelope)
    }

    fun open(rawText: String, passphrase: String): Result<WispOfflineSnapshot> = runCatching {
        if (passphrase.isEmpty()) error("请输入备份口令")
        val bytes = rawText.toByteArray(Charsets.UTF_8)
        if (bytes.size > WispOfflineBackupEnvelope.MAX_BACKUP_BYTES) error("备份文件过大")
        val envelope = runCatching {
            WispJson.json.decodeFromString(WispOfflineBackupEnvelope.serializer(), rawText)
        }.getOrElse { error("无效的 Wisp 备份文件") }
        if (envelope.format != WispOfflineBackupEnvelope.FORMAT_MAGIC || envelope.version != 1) {
            error("不支持的备份文件格式")
        }
        val plaintext = CloudVaultCrypto.decrypt(
            blob = envelope.encrypted,
            passphrase = passphrase,
            accountId = BACKUP_AAD_SCOPE,
        ) ?: error("口令错误或备份文件已损坏")
        val snapshot = runCatching {
            WispJson.json.decodeFromString(WispOfflineSnapshot.serializer(), plaintext)
        }.getOrElse { error("备份内容损坏") }
        if (!snapshot.isSupported()) error("备份版本高于当前客户端")
        snapshot
    }
}
