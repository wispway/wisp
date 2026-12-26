package com.wisp.app

import com.wisp.app.feature.profiles.ImportRecognizer
import com.wisp.app.feature.profiles.PreviewPlan
import com.wisp.core.model.Node
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.TlsConfig
import com.wisp.core.parse.ProfileParser
import com.wisp.core.parse.ShareLinkEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HttpImportPreviewRegressionTest {
    private val authenticated = "https://alice:secret@edge.demo.test:8443#Private"
    private val subscription = "https://sub.demo.test:8443/?token=secret#Profile"

    @Test
    fun rootCredentialsDefaultToLocalButExplicitSubscriptionEntryCanDisambiguate() {
        val local = ImportRecognizer.plan("扫码结果", authenticated) as PreviewPlan.Content
        assertEquals(authenticated, local.text)
        assertEquals("节点链接", local.typeTitle)
        assertFalse(local.summary.contains("alice"))
        assertFalse(local.summary.contains("secret"))
        val remote = ImportRecognizer.plan("订阅地址", authenticated, "Work", preferSubscription = true) as PreviewPlan.Subscription
        assertEquals("Work", remote.name)
        assertEquals(authenticated, remote.rawUrl)
        assertEquals("https://edge.demo.test  路径与令牌已隐藏", remote.summary)
    }

    @Test
    fun ordinaryUrlsRemainSubscriptionsRegardlessOfPortFragmentOrBasicAuthOnAPath() {
        for (url in listOf(
            subscription, "http://sub.demo.test:1234", "https://sub.demo.test:443/#Profile",
            "https://alice:secret@sub.demo.test:443/subscribe", "https://alice:secret@sub.demo.test:443?token=a",
            "https://sub.demo.test/path?redirect=https://alice:secret@edge.demo.test:8443",
        )) {
            val plan = ImportRecognizer.plan("剪贴板", url) as PreviewPlan.Subscription
            assertEquals(url, plan.rawUrl)
            assertFalse(plan.summary.contains("secret"))
        }
        val wrapped = Base64.getEncoder().encodeToString(subscription.toByteArray())
        assertTrue(ImportRecognizer.plan("剪贴板", wrapped) is PreviewPlan.Invalid)
        assertTrue(ImportRecognizer.plan("扫码结果", "https://host:99999?wisp-proxy=1") is PreviewPlan.Invalid)
        assertTrue(ImportRecognizer.plan("扫码结果", "https://host:8443?wisp-proxy=0") is PreviewPlan.Invalid)
        assertTrue(ImportRecognizer.plan("扫码结果", "https://host:8443/path?wisp-proxy=1") is PreviewPlan.Invalid)
    }

    @Test
    fun anonymousWispSharesNeverBecomeDownloadsEvenWithoutAFragment() {
        for (tls in listOf(null, TlsConfig(enabled = true, sni = "peer.demo.test"))) {
            val node = Node(type = NodeTypes.HTTP, server = "edge.demo.test", port = 8443, tls = tls)
            val encoded = requireNotNull(ShareLinkEncoder.encode(node))
            for (prefer in listOf(false, true)) {
                val plan = ImportRecognizer.plan("输入", encoded, preferSubscription = prefer) as PreviewPlan.Content
                val parsed = ProfileParser.parse(plan.text, "p_preview", "preview", "2026-12-26T00:00:00Z")
                assertEquals(tls, requireNotNull(parsed.config).nodes.single().tls)
            }
        }
    }

    @Test
    fun plainAndWrappedListsCountOnlyProxyLinksAndKeepInlineMetadata() {
        val anonymous = requireNotNull(ShareLinkEncoder.encode(Node(name = "A", type = NodeTypes.HTTP, server = "proxy", port = 8080)))
        val links = "#profile-title: Team\n$subscription\n$anonymous\n$authenticated\nHTTP://u:p@edge.demo.test:3128\n" +
            "https://edge.demo.test:9443?sni=peer.demo.test#TLS"
        val wrapped = Base64.getUrlEncoder().withoutPadding().encodeToString("\uFEFF$links".toByteArray()).chunked(32).joinToString("\r\n")
        for (raw in listOf(links, wrapped)) {
            val preview = ImportRecognizer.plan("本地文件", raw, "Fallback") as PreviewPlan.Content
            assertEquals("4 个节点链接", preview.typeTitle)
            assertEquals(links, preview.text)
            assertEquals("Fallback", preview.name)
            assertFalse(preview.summary.contains("secret"))
            val parsed = ProfileParser.parse(preview.text, "p_preview", "preview", "2026-12-26T00:00:00Z")
            assertEquals(4, requireNotNull(parsed.config).nodes.size)
            assertEquals("Team", parsed.inlineMeta?.title)
        }
    }
}
