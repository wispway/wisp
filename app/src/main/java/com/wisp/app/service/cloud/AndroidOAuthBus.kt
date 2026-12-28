package com.wisp.app.service.cloud

import android.content.Intent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

data class AndroidOAuthCallback(
    val sessionEpoch: Long,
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
    private const val SESSION_TTL_MS = 10 * 60 * 1000L
    private data class Attempt(val state: String, val verifier: String, val expires: Long, val epoch: Long)
    private val rng = SecureRandom()
    private var attempt: Attempt? = null

    // A callback belongs to one consumer even while the veil and shell overlap.
    private val callbacks = Channel<AndroidOAuthCallback>(Channel.CONFLATED)
    internal val pending = callbacks.receiveAsFlow()

    @Synchronized
    internal fun begin(authUrl: String, sessionEpoch: Long, nowMs: Long = System.currentTimeMillis()): String {
        val raw = ByteArray(48)
        rng.nextBytes(raw)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        val state = UUID.randomUUID().toString()
        attempt = Attempt(state, verifier, nowMs + SESSION_TTL_MS, sessionEpoch)
        val base = authUrl.substringBefore('#')
        val sep = if (base.contains("?")) "&" else "?"
        val encRedirect = URLEncoder.encode(REDIRECT_URI, Charsets.UTF_8.name())
        return "$base${sep}redirect_uri=$encRedirect&code_challenge=$challenge&code_challenge_method=S256&client_state=$state" +
            authUrl.removePrefix(base)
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
        complete(uri.getQueryParameter("client_state"), uri.getQueryParameter("code"),
            uri.getQueryParameter("error"), uri.getQueryParameter("provider"), nowMs)
        return true
    }

    @Synchronized
    internal fun complete(state: String?, code: String?, error: String?, provider: String?, nowMs: Long) {
        val current = attempt ?: return
        if (state != current.state) return
        attempt = null
        if (nowMs >= current.expires) return
        callbacks.trySend(AndroidOAuthCallback(
            sessionEpoch = current.epoch,
            code = code?.trim()?.takeIf { it.isNotEmpty() },
            error = error?.trim()?.takeIf { it.isNotEmpty() },
            provider = provider,
            codeVerifier = current.verifier,
            redirectUri = REDIRECT_URI,
        ))
    }

    fun friendlyErrorMessage(code: String): String = when (code) {
        "oauth_denied" -> "已取消第三方授权登录"
        "invite_required" -> "当前服务器仅支持邀请码注册，请先注册账号"
        "account_disabled" -> "该账号已被停用"
        "email_unavailable" -> "未能从第三方账号获取已验证邮箱"
        else -> "第三方登录失败，请重试"
    }
}
