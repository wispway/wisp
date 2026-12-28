package com.wisp.desktop.cloud

import com.sun.net.httpserver.HttpServer
import com.wisp.desktop.data.DesktopAccountSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class OAuthPkcePair(
    val verifier: String,
    val challenge: String,
)

sealed interface OAuthCallbackOutcome {
    data class Code(val code: String, val provider: String? = null) : OAuthCallbackOutcome
    data class Error(val errorCode: String) : OAuthCallbackOutcome
}

/**
 * End-to-end Desktop OAuth 2.0 + PKCE S256 sign-in flow using a short-lived loopback HTTP listener
 * (`http://127.0.0.1:<ephemeral-port>/oauth/callback`).
 */
object DesktopOAuthFlow {
    private val rng = SecureRandom()

    fun generatePkce(): OAuthPkcePair {
        val raw = ByteArray(48)
        rng.nextBytes(raw)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return OAuthPkcePair(verifier = verifier, challenge = challenge)
    }

    fun buildAuthorizeUrl(baseAuthUrl: String, redirectUri: String, codeChallenge: String): String {
        val base = baseAuthUrl.substringBefore('#')
        val sep = if (base.contains("?")) "&" else "?"
        val encRedirect = URLEncoder.encode(redirectUri, Charsets.UTF_8)
        val encChallenge = URLEncoder.encode(codeChallenge, Charsets.UTF_8)
        return "$base${sep}redirect_uri=$encRedirect&code_challenge=$encChallenge&code_challenge_method=S256" +
            baseAuthUrl.removePrefix(base)
    }

    fun parseCallbackQuery(rawQuery: String?): OAuthCallbackOutcome {
        val params = parseQueryParams(rawQuery)
        val err = params["error"]?.trim()?.takeIf { it.isNotEmpty() }
        if (err != null) return OAuthCallbackOutcome.Error(err)
        val code = params["code"]?.trim()?.takeIf { it.isNotEmpty() }
        if (code != null) return OAuthCallbackOutcome.Code(code, params["provider"])
        return OAuthCallbackOutcome.Error("missing_code")
    }

    fun friendlyErrorMessage(code: String): String = when (code) {
        "oauth_denied" -> "已取消第三方授权登录"
        "invite_required" -> "当前服务器仅支持邀请码注册，请先注册账号"
        "account_disabled" -> "该账号已被停用"
        "email_unavailable" -> "未能从第三方账号获取已验证邮箱"
        else -> "第三方登录失败，请重试"
    }

    suspend fun signIn(
        provider: DesktopAuthProvider,
        cloudService: DesktopCloudService,
        timeoutMs: Long = 120_000L,
        browserOpener: (URI) -> Boolean = ::openSystemBrowser,
    ): DesktopCloudResult<DesktopAccountSession> = withContext(Dispatchers.IO) {
        val epoch = cloudService.sessionEpoch
        val pkce = generatePkce()
        val deferred = CompletableDeferred<OAuthCallbackOutcome>()
        val server = runCatching {
            HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        }.getOrElse {
            return@withContext DesktopCloudResult.Error("无法启动本地授权回调服务")
        }

        try {
            val port = server.address.port
            val redirectUri = "http://127.0.0.1:$port/oauth/callback"
            server.createContext("/oauth/callback") { exchange ->
                if (exchange.requestMethod != "GET" || exchange.requestURI.path != "/oauth/callback") {
                    exchange.use { it.sendResponseHeaders(404, -1) }
                    return@createContext
                }
                val outcome = parseCallbackQuery(exchange.requestURI.rawQuery)
                val ok = outcome is OAuthCallbackOutcome.Code
                val html = callbackHtmlPage(ok)
                val bytes = html.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
                exchange.responseHeaders.set("Cache-Control", "no-store")
                try {
                    exchange.use {
                        it.sendResponseHeaders(200, bytes.size.toLong())
                        it.responseBody.write(bytes)
                    }
                } finally {
                    // The user can close the browser before it reads the response.
                    deferred.complete(outcome)
                }
            }
            server.start()

            val targetUri = runCatching {
                URI(buildAuthorizeUrl(provider.authUrl.trim(), redirectUri, pkce.challenge))
            }.getOrNull() ?: return@withContext DesktopCloudResult.Error("无效的第三方登录地址")

            if (!browserOpener(targetUri)) {
                return@withContext DesktopCloudResult.Error("未能打开系统浏览器")
            }

            val outcome = withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: return@withContext DesktopCloudResult.Error("等待浏览器授权超时，请重试")

            when (outcome) {
                is OAuthCallbackOutcome.Error -> DesktopCloudResult.Error(friendlyErrorMessage(outcome.errorCode))
                is OAuthCallbackOutcome.Code -> cloudService.exchangeOAuthCode(
                    code = outcome.code,
                    codeVerifier = pkce.verifier,
                    redirectUri = redirectUri,
                    expectedEpoch = epoch,
                )
            }
        } finally {
            runCatching { server.stop(0) }
        }
    }

    private fun openSystemBrowser(uri: URI): Boolean = runCatching {
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(uri)
            true
        } else {
            false
        }
    }.getOrDefault(false)

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val dk = runCatching { URLDecoder.decode(key, Charsets.UTF_8) }.getOrDefault(key)
            val dv = runCatching { URLDecoder.decode(value, Charsets.UTF_8) }.getOrDefault(value)
            if (dk.isNotEmpty()) out[dk] = dv
        }
        return out
    }

    private fun callbackHtmlPage(success: Boolean): String {
        val title = if (success) "授权完成" else "授权未完成"
        val body = if (success) "已返回 Wisp 客户端，您可以关闭此标签页。" else "请返回 Wisp 客户端查看提示或重试。"
        return """
            <!doctype html>
            <html lang="zh-CN"><head><meta charset="utf-8"><title>Wisp · $title</title>
            <style>
            body{margin:0;min-height:100vh;display:grid;place-items:center;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#071738;color:#fff}
            .card{padding:32px 36px;border-radius:20px;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.16);text-align:center;max-width:360px}
            h1{margin:0 0 10px;font-size:20px}p{margin:0;opacity:.82;font-size:14px;line-height:1.6}
            </style></head><body><div class="card"><h1>$title</h1><p>$body</p></div></body></html>
        """.trimIndent()
    }
}
