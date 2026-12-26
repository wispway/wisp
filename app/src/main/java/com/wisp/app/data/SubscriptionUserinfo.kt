package com.wisp.app.data

import kotlinx.serialization.Serializable

/**
 * Parsed `Subscription-Userinfo` header (PRD §3.3 C). Only fields that are present and valid are
 * kept; anything missing or malformed stays null so the UI never invents a balance or a date.
 *
 * - Remaining/used traffic requires a valid upload, download and total (> 0).
 * - `expire` is handled independently of the traffic fields.
 */
@Serializable
data class SubscriptionUserinfo(
    val upload: Long? = null,
    val download: Long? = null,
    val total: Long? = null,
    /** Unix epoch seconds; normalized from milliseconds when a server sends a 13-digit value. */
    val expireEpochSec: Long? = null,
) {
    /** Only defined when all three traffic fields are valid. */
    val usedBytes: Long?
        get() {
            val u = upload ?: return null
            val d = download ?: return null
            val t = total ?: return null
            if (t <= 0L || u < 0L || d < 0L || u > Long.MAX_VALUE - d) return null
            return u + d
        }

    val hasQuota: Boolean get() = usedBytes != null

    val remainingBytes: Long?
        get() {
            val used = usedBytes ?: return null
            return (total!! - used).coerceAtLeast(0L)
        }

    val exhausted: Boolean
        get() {
            val used = usedBytes ?: return false
            return used >= total!!
        }

    val hasExpire: Boolean get() = expireEpochSec != null && expireEpochSec in 1..MAX_EXPIRY

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        hasExpire && expireEpochSec!! <= nowMs / 1000L

    val isEmpty: Boolean
        get() = upload == null && download == null && total == null && expireEpochSec == null

    companion object {
        /**
         * Parses `upload=1; download=2; total=3; expire=1700000000`. Unknown keys, negative or
         * non-numeric values are ignored. Returns null when nothing valid is present.
         */
        fun parse(header: String?): SubscriptionUserinfo? {
            val raw = header?.trim().orEmpty()
            if (raw.isEmpty()) return null
            var upload: Long? = null
            var download: Long? = null
            var total: Long? = null
            var expire: Long? = null
            for (part in raw.split(';', ',', '&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val key = part.substring(0, idx).trim().lowercase()
                val valueText = part.substring(idx + 1).trim()
                if (!valueText.matches(Regex("\\d{1,19}"))) continue
                val value = valueText.toLongOrNull() ?: continue
                if (value < 0L) continue
                when (key) {
                    "upload" -> upload = value
                    "download" -> download = value
                    "total" -> total = value
                    "expire" -> expire = value.takeIf { it > 0L }
                }
            }
            if (expire != null && expire > MILLIS_THRESHOLD) expire = expire / 1000L
            val info = SubscriptionUserinfo(upload, download, total, expire?.takeIf { it <= MAX_EXPIRY })
            return if (info.isEmpty) null else info
        }

        private const val MAX_EXPIRY = 253_402_300_799L // Last second of year 9999.

        /** Values above this are treated as milliseconds (year ~2759 in seconds). */
        private const val MILLIS_THRESHOLD = 25_000_000_000L
    }
}
