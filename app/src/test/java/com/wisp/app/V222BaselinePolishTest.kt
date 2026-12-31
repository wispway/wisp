package com.wisp.app

import com.wisp.app.data.ConnectivityUiState
import com.wisp.app.feature.proxy.cleanPolicyTargetLabel
import com.wisp.app.feature.proxy.policyTargetLabel
import com.wisp.app.ui.connectivityBentoDisplay
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import com.wisp.core.policy.PolicyTarget
import com.wisp.core.policy.PolicyTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V222BaselinePolishTest {

    @Test
    fun cleanPolicyTargetLabel_prefersActualDefaultGroupNameWithoutMiddleDotConcatenation() {
        val node = Node(
            id = "n1",
            name = "日本 01",
            type = NodeTypes.SHADOWSOCKS,
            server = "198.51.100.1",
            port = 443,
            params = NodeParams(method = "aes-128-gcm", password = "p"),
        )
        val cfgWithGroup = WispConfig(
            id = "p1",
            name = "主力",
            defaultProxy = "g_select",
            nodes = listOf(node),
            groups = listOf(Group(id = "g_select", name = "节点选择", type = GroupType.SELECT, members = listOf("n1"))),
        )
        assertEquals("节点选择", cleanPolicyTargetLabel(cfgWithGroup, PolicyTarget.PROXY))
        assertEquals("节点选择", policyTargetLabel(cfgWithGroup, PolicyTargets.PROXY))
        assertEquals("直连", cleanPolicyTargetLabel(cfgWithGroup, PolicyTarget.DIRECT))
        assertEquals("拒绝", cleanPolicyTargetLabel(cfgWithGroup, PolicyTarget.REJECT))

        val cfgNoDefault = cfgWithGroup.copy(defaultProxy = "missing")
        assertEquals("默认代理", cleanPolicyTargetLabel(cfgNoDefault, PolicyTarget.PROXY))
    }

    @Test
    fun connectivityBentoDisplay_omitsPromptCopyWhenUntested() {
        val idle = connectivityBentoDisplay(ConnectivityUiState())
        assertEquals("一键测速", idle.headline)
        assertEquals("", idle.subline)
        assertFalse(idle.subline.contains("轻触"))
    }

    @Test
    fun v222UiInvariants_diagnosticsSettingsBentoAndCleanLabels() {
        val root = findRepoRoot()

        // 1. Node diagnostics: no jitter subtitle, distinct Radar icon, soft mist progress bar, no "(默认)" group row
        val nodeSheetsSrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/NodeSheets.kt").readText()
        assertFalse("节点综合检测行不应保留延迟抖动解释副标题", nodeSheetsSrc.contains("延迟抖动、出口信息"))
        assertTrue("节点综合检测行应使用专属雷达图标 WispIcons.Radar", nodeSheetsSrc.contains("WispIcons.Radar"))
        assertFalse("节点详情不应再显示冗余的 '（默认）' 策略组后缀", nodeSheetsSrc.contains("（默认）"))

        val nodeDiagSrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/NodeDiagnosticsSheet.kt").readText()
        assertTrue("节点综合检测应使用柔和推进进度条 SoftProgressProbeBar", nodeDiagSrc.contains("SoftProgressProbeBar"))
        assertTrue("下载测速/UDP 应使用柔和细轨进度 SoftLinearProgressRail", nodeDiagSrc.contains("SoftLinearProgressRail"))

        val iconsSrc = File(root, "app/src/main/java/com/wisp/app/ui/WispIcons.kt").readText()
        assertTrue("WispIcons 应定义 Radar 图标", iconsSrc.contains("val Radar: ImageVector"))

        // 2. Settings: Network & Control follows NetworkRuntimeScreen design without floating "全部应用"
        val settingsSrc = File(root, "app/src/main/java/com/wisp/app/feature/settings/SettingsScreen.kt").readText().replace("\r\n", "\n")
        val rootSettingsBlock = settingsSrc.substringAfter("WispPage(title = s.settingsTitle").substringBefore("@Composable\nprivate fun LanguageSheet")
        assertFalse("设置一级页网络与控制不应漂浮 '全部应用' 文案", rootSettingsBlock.contains("全部应用"))
        assertFalse("设置页不应再保留三胶囊 SettingsInlinePill", settingsSrc.contains("SettingsInlinePill"))
        assertTrue("设置页应具备独立的 NetworkControlScreen 子页", settingsSrc.contains("private fun NetworkControlScreen("))
        val idxControl = rootSettingsBlock.indexOf("title = s.networkControl")
        val idxRuntime = rootSettingsBlock.indexOf("title = s.networkRuntime")
        val idxScenes = rootSettingsBlock.indexOf("title = s.networkScenes")
        assertTrue("设置页顺序应为：网络与控制 -> 网络与运行 -> 网络场景", idxControl in 0 until idxRuntime && idxRuntime < idxScenes)
        assertTrue("设置页应包含独立语言切换项", rootSettingsBlock.contains("title = s.languageLabel"))
        val languageSheet = settingsSrc.substringAfter("private fun LanguageSheet(").substringBefore("@Composable")
        assertTrue("关闭语言面板不应取消写入", languageSheet.contains("graph.scope.launch"))
        assertEquals("轻盈、克制的多端网络引擎", com.wisp.app.ui.ZhAppStrings.brandTagline)
        val previousLanguage = com.wisp.app.ui.AppLang.isEnglish
        try {
            assertEquals("设置", com.wisp.app.ui.appStringsFor("zh", java.util.Locale.US).settingsTitle)
            assertEquals("Settings", com.wisp.app.ui.appStringsFor("en", java.util.Locale.CHINA).settingsTitle)
        } finally {
            com.wisp.app.ui.AppLang.isEnglish = previousLanguage
        }
        assertEquals("en", com.wisp.app.ui.resolveAppLanguage("system", java.util.Locale.US))
        assertEquals("zh", com.wisp.app.ui.resolveAppLanguage("system", java.util.Locale.SIMPLIFIED_CHINESE))

        // 3. Routing rules: clean target label without "默认代理 · "
        val rulesSrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/PolicyRulesTab.kt").readText()
        assertTrue("分流规则其他流量应使用 cleanPolicyTargetLabel", rulesSrc.contains("cleanPolicyTargetLabel(config, effectivePolicy.finalTarget)"))
        assertFalse("分流方案不应再用 ' · 自动' 中点硬拼", rulesSrc.contains("\" · 自动\""))

        val egressSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/EgressLookupSheet.kt").readText()
        assertFalse("出口信息弹层副标题不应拼接 '默认代理 · '", egressSrc.contains("\"默认代理 · "))

        // 4. Home 2x2 Bento grid: unified WispBentoMetricCard & "连通性测试" title
        val homeCardsSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeCards.kt").readText()
        assertTrue("应使用统一的 WispBentoMetricCard 锁定 2x2 对齐几何", homeCardsSrc.contains("internal fun WispBentoMetricCard("))
        val homeSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeScreen.kt").readText()
        val connBlock = homeSrc.substringAfter("private fun ConnectivityBentoCard(").substringBefore("private fun ProfileStatusBentoCard(")
        assertTrue("连通性卡片标题应命名为 '连通性测试'", connBlock.contains("title = s.tr(\"连通性测试\", \"Latency Test\")"))
        assertTrue("连通性测试卡片应使用 WispBentoMetricCard", connBlock.contains("WispBentoMetricCard("))
        val proxyBentoBlock = homeSrc.substringAfter("private fun DefaultProxyBentoCard(").substringBefore("private fun ConnectivityBentoCard(")
        assertTrue("默认代理卡片应使用 WispBentoMetricCard", proxyBentoBlock.contains("WispBentoMetricCard("))
        val profileBentoBlock = homeSrc.substringAfter("private fun ProfileStatusBentoCard(")
        assertTrue("配置卡片应使用 WispBentoMetricCard", profileBentoBlock.contains("WispBentoMetricCard("))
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
