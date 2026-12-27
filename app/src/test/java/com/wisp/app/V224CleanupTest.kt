package com.wisp.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V224CleanupTest {

    @Test
    fun v224UiCleanup_lanQrActivityDnsStatsSchemeAndProfilePreprocess() {
        val root = findRepoRoot()

        // 1. LAN Share card & QR sheet
        val homeExtra = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeExtraCards.kt").readText()
        val lanCardBlock = homeExtra.substringAfter("internal fun WispLanShareCard(").substringBefore("private fun LanShareQrSheet(")
        assertFalse("首页局域网共享卡不应在 IP 下展示长说明文案", lanCardBlock.contains("开启后允许同局域网设备接入"))
        val lanQrBlock = homeExtra.substringAfter("private fun LanShareQrSheet(").substringBefore("fun DashboardLayoutSheet(")
        assertTrue("局域网二维码弹层应保留简洁接入提示", lanQrBlock.contains("开启后允许同局域网设备接入"))
        assertFalse("局域网二维码弹层标题下不应重复展示 IP:Port", lanQrBlock.contains("subtitle = \"\$ip:\$port\""))
        assertFalse("局域网二维码弹层底部不应保留重复的复制按钮", lanQrBlock.contains("LaterButton("))

        // 2. Activity DNS & Stats
        val dnsSrc = File(root, "app/src/main/java/com/wisp/app/feature/connections/DnsInsight.kt").readText()
        assertFalse("DNS 页不应保留冗余观测说明文案", dnsSrc.contains("当前展示连接观测与已记录解析"))
        assertFalse("DNS 页不应保留冗余详细日志提示", dnsSrc.contains("详细 DNS 内核日志已开启"))

        val statsSrc = File(root, "app/src/main/java/com/wisp/app/feature/connections/AppTrafficAnalysisSection.kt").readText()
        assertFalse("统计页底部不应埋藏清空统计按钮", statsSrc.contains("清空统计"))

        val connLogsSrc = File(root, "app/src/main/java/com/wisp/app/feature/connections/ConnectionsLogsScreen.kt").readText()
        assertTrue("活动页顶栏应提供统计清空操作", connLogsSrc.contains("\"清空统计\""))
        assertTrue("活动页顶栏应提供 DNS 完整日志切换", connLogsSrc.contains("\"完整 DNS\""))

        // 3. Site Diagnosis redesigned into structured Verdict + 3-row panel
        val siteDiagSrc = File(root, "app/src/main/java/com/wisp/app/feature/settings/SiteDiagnosisSheet.kt").readText()
        assertTrue("网站诊断应使用结构化 SheetRow 呈现走向/解析/连通", siteDiagSrc.contains("title = \"走向\"") && siteDiagSrc.contains("title = \"解析\"") && siteDiagSrc.contains("title = \"连通\""))
        assertFalse("网站诊断不应保留旧的裸 StepLine 排版", siteDiagSrc.contains("private fun StepLine("))

        // 4. SchemeSheet & NetworkPolicySheets free of reload hints
        val schemeSrc = File(root, "app/src/main/java/com/wisp/app/ui/SchemeSheet.kt").readText()
        assertFalse("分流方案弹层不应提示 '切换会重新加载连接'", schemeSrc.contains("切换会重新加载连接"))
        val netPolicySrc = File(root, "app/src/main/java/com/wisp/app/feature/settings/NetworkPolicySheets.kt").readText()
        assertFalse("网络方案弹层不应提示 '切换当前网络方案会重新加载连接'", netPolicySrc.contains("切换当前网络方案会重新加载连接"))

        // 5. Profile NodePreprocessSheet cleaned & WispTextField refined
        val profileSheetsSrc = File(root, "app/src/main/java/com/wisp/app/feature/profiles/ProfileSheets.kt").readText()
        assertFalse("过滤套餐信息节点不应保留长解释副标题", profileSheetsSrc.contains("自动隐藏剩余流量、到期时间、官网等提示节点"))
        assertFalse("节点重命名占位不应过于冗长", profileSheetsSrc.contains("留空右侧即删除前缀"))

        val componentsSrc = File(root, "app/src/main/java/com/wisp/app/ui/Components.kt").readText()
        assertFalse("多行输入框最小高度不应过于厚重 (80.dp)", componentsSrc.contains("if (singleLine) 44.dp else 80.dp"))

        // 6. README refreshed without stale 1.x screenshot references
        val readme = File(root, "README.md").readText()
        assertFalse("README 不应继续展示过时的 1.x 旧图", readme.contains("docs/assets/home-light.png"))
        assertTrue("README 应保留 Wisp Logo 与核心特性介绍", readme.contains("docs/assets/wisp-logo.svg"))
    }

    private fun findRepoRoot(): File {
        var cur: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (cur != null) {
            if (File(cur, "settings.gradle.kts").isFile) return cur
            cur = cur.parentFile
        }
        return File(".").canonicalFile
    }
}
