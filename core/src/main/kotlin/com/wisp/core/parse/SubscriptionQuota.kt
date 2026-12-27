package com.wisp.core.parse

import kotlinx.serialization.Serializable

/**
 * Pure JVM parser for `Subscription-Userinfo` HTTP response headers across Android & Desktop.
 */
@Serializable
data class SubscriptionQuota(
    val upload: Long? = null,
    val download: Long? = null,
    val total: Long? = null,
    val expireEpochSec: Long? = null,
) {
    val usedBytes: Long?
        get() {
            val u = upload ?: return null
            val d = download ?: return null
            val t = total ?: return null
            if (t <= 0L || u < 0L || d < 0L || u > Long.MAX_VALUE - d) return null
            return u + d
        }

    val hasQuota: Boolean get() = usedBytes != null

    val usedRatio: Float
        get() {
            val used = usedBytes ?: return 0f
            val tot = total ?: return 0f
            if (tot <= 0L) return 0f
            return (used.toDouble() / tot.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val remainingBytes: Long?
        get() {
            val used = usedBytes ?: return null
            return (total!! - used).coerceAtLeast(0L)
        }

    val hasExpire: Boolean get() = expireEpochSec != null && expireEpochSec in 1L..MAX_EXPIRY

    fun remainingDays(nowMs: Long = System.currentTimeMillis()): Long? {
        val exp = expireEpochSec?.takeIf { hasExpire } ?: return null
        val diffSec = exp - (nowMs / 1000L)
        return if (diffSec <= 0L) 0L else (diffSec + 86_399L) / 86_400L
    }

    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        hasExpire && expireEpochSec!! <= nowMs / 1000L

    val isEmpty: Boolean
        get() = upload == null && download == null && total == null && expireEpochSec == null

    companion object {
        private const val MAX_EXPIRY = 253_402_300_799L
        private const val MILLIS_THRESHOLD = 25_000_000_000L
        private val DIGITS = Regex("\\d{1,19}")

        fun parse(header: String?): SubscriptionQuota? {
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
                if (!DIGITS.matches(valueText)) continue
                val value = valueText.toLongOrNull() ?: continue
                if (value < 0L) continue
                when (key) {
                    "upload" -> upload = value
                    "download" -> download = value
                    "total" -> total = value
                    "expire" -> expire = value.takeIf { it > 0L }
                }
            }
            if (expire != null && expire > MILLIS_THRESHOLD) expire /= 1000L
            val quota = SubscriptionQuota(upload, download, total, expire?.takeIf { it <= MAX_EXPIRY })
            return if (quota.isEmpty) null else quota
        }
    }
}
