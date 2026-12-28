package com.wisp.app.service.cloud

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

data class AndroidOAuthCallback(
    val id: Long,
    val code: String?,
    val error: String?,
    val provider: String?,
    val codeVerifier: String,
    val redirectUri: String,
)

/**
 * Coordinates Android PKCE S256 OAuth 2.0 browser redirects back into `MainActivity`
 * via `wisp://oauth/callback`.
 */
object AndroidOAuthBus {
    const val REDIRECT_URI = "wisp://oauth/callback"
    private const val SESSION_TTL_MS = 5 * 60 * 1000L

    private val rng = SecureRandom()
    private val seq = AtomicLong(0L)
    private val lock = Any()
    private var pendingVerifier: String? = null
    private var pendingExpiresAtMs: Long = 0L

    private val _pending = MutableStateFlow<AndroidOAuthCallback?>(null)
    val pending: StateFlow<AndroidOAuthCallback?> = _pending.asStateFlow()

    fun begin(authUrl: String, nowMs: Long = System.currentTimeMillis()): Uri {
        val raw = ByteArray(48)
        rng.nextBytes(raw)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        synchronized(lock) {
            pendingVerifier = verifier
            pendingExpiresAtMs = nowMs + SESSION_TTL_MS
        }
        val sep = if (authUrl.contains("?")) "&" else "?"
        val encRedirect = URLEncoder.encode(REDIRECT_URI, Charsets.UTF_8.name())
        val encChallenge = URLEncoder.encode(challenge, Charsets.UTF_8.name())
        return Uri.parse("$authUrl${sep}redirect_uri=$encRedirect&code_challenge=$encChallenge&code_challenge_method=S256")
    }

    fun handleIntent(intent: Intent?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (intent?.action != Intent.ACTION_VIEW) return false
        val uri = intent.data ?: return false
        if (!uri.scheme.equals("wisp", ignoreCase = true) ||
            !uri.host.equals("oauth", ignoreCase = true) ||
            uri.path != "/callback"
        ) {
            return false
        }
        val verifier = synchronized(lock) {
            val v = pendingVerifier
            val exp = pendingExpiresAtMs
            pendingVerifier = null
            pendingExpiresAtMs = 0L
            if (v != null && nowMs <= exp) v else null
        } ?: return true

        val code = uri.getQueryParameter("code")?.trim()?.takeIf { it.isNotEmpty() }
        val error = uri.getQueryParameter("error")?.trim()?.takeIf { it.isNotEmpty() }
        val provider = uri.getQueryParameter("provider")?.trim()?.takeIf { it.isNotEmpty() }
        _pending.value = AndroidOAuthCallback(
            id = seq.incrementAndGet(),
            code = code,
            error = error,
            provider = provider,
            codeVerifier = verifier,
            redirectUri = REDIRECT_URI,
        )
        return true
    }

    fun consume(id: Long) {
        if (_pending.value?.id == id) {
            _pending.value = null
        }
    }

    fun friendlyErrorMessage(code: String): String = when (code) {
        "oauth_denied" -> "已取消第三方授权登录"
        "invite_required" -> "当前服务器仅支持邀请码注册，请先注册账号"
        "account_disabled" -> "该账号已被停用"
        "email_unavailable" -> "未能从第三方账号获取已验证邮箱"
        else -> "第三方登录失败，请重试"
    }
}
