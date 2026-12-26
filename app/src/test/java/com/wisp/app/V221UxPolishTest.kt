package com.wisp.app

import com.wisp.app.data.AddressCheckState
import com.wisp.app.data.AppSettings
import com.wisp.app.data.ConnectivityUiState
import com.wisp.app.data.ProbeCatalog
import com.wisp.app.data.ProbeCatalogEntry
import com.wisp.app.data.ProbeNodeKey
import com.wisp.app.data.ProbeSourceGroup
import com.wisp.app.data.SpeedState
import com.wisp.app.feature.proxy.ServiceRouteFilter
import com.wisp.app.feature.proxy.matchesServiceRouteFilter
import com.wisp.app.ui.connectivityBentoDisplay
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.Targets
import com.wisp.core.policy.PolicyTargets
import com.wisp.core.policy.SERVICE_FOLLOW
import com.wisp.core.policy.ServicePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V221UxPolishTest {

    @Test
    fun serviceCategoryOrder_normalizesCustomOrderDropsStaleAndAppendsNew() {
        val defaults = listOf("AI 服务", "影音娱乐", "开发与办公", "社交通讯")
        val normalized = AppSettings.normalizeOrder(
            raw = listOf("社交通讯", "不存在的分组", "AI 服务", "社交通讯"),
            defaults = defaults,
        )
        assertEquals(listOf("社交通讯", "AI 服务", "影音娱乐", "开发与办公"), normalized)
    }

    @Test
    fun serviceRouteFilter_matchesEveryDirectionAccurately() {
        val followNull: ServicePolicy? = null
        val followExplicit = ServicePolicy("chatgpt", target = SERVICE_FOLLOW)
        val direct = ServicePolicy("bilibili", target = Targets.DIRECT)
        val reject = ServicePolicy("ads", target = Targets.REJECT)
        val defaultProxy = ServicePolicy("youtube", target = PolicyTargets.PROXY)
        val customGroup = ServicePolicy("openai", target = "GROUP:cg_ai")
        val proxyChain = ServicePolicy("claude", target = "CHAIN:ch_1")
        val fixedNode = ServicePolicy("github", target = "NODE:n1")

        assertTrue(matchesServiceRouteFilter(followNull, ServiceRouteFilter.ALL))
        assertTrue(matchesServiceRouteFilter(followNull, ServiceRouteFilter.FOLLOW))
        assertTrue(matchesServiceRouteFilter(followExplicit, ServiceRouteFilter.FOLLOW))
        assertFalse(matchesServiceRouteFilter(defaultProxy, ServiceRouteFilter.FOLLOW))

        assertTrue(matchesServiceRouteFilter(direct, ServiceRouteFilter.DIRECT))
        assertFalse(matchesServiceRouteFilter(defaultProxy, ServiceRouteFilter.DIRECT))

        assertTrue(matchesServiceRouteFilter(reject, ServiceRouteFilter.REJECT))
        assertFalse(matchesServiceRouteFilter(direct, ServiceRouteFilter.REJECT))

        assertTrue(matchesServiceRouteFilter(defaultProxy, ServiceRouteFilter.PROXY))
        assertTrue(matchesServiceRouteFilter(customGroup, ServiceRouteFilter.PROXY))
        assertTrue(matchesServiceRouteFilter(proxyChain, ServiceRouteFilter.PROXY))
        assertTrue(matchesServiceRouteFilter(fixedNode, ServiceRouteFilter.PROXY))
        assertFalse(matchesServiceRouteFilter(direct, ServiceRouteFilter.PROXY))
        assertFalse(matchesServiceRouteFilter(reject, ServiceRouteFilter.PROXY))
        assertFalse(matchesServiceRouteFilter(followNull, ServiceRouteFilter.PROXY))
    }

    @Test
    fun connectivityBentoDisplay_coversIdleRunningResultAndWarningStates() {
        val n1 = sampleEntry("n1")
        val n2 = sampleEntry("n2")
        val catalog = ProbeCatalog(
            sources = listOf(
                ProbeSourceGroup("p1", "主力", true, "sub.example.com", "https://sub.example.com", "r1", listOf(n1, n2)),
            ),
            capturedAtMs = 1_000L,
        )

        val idle = connectivityBentoDisplay(ConnectivityUiState(catalog = catalog))
        assertEquals("一键测速", idle.headline)
        assertEquals("轻触测试节点", idle.subline)
        assertFalse(idle.running)
        assertFalse(idle.hasResult)

        val running = connectivityBentoDisplay(
            ConnectivityUiState(
                catalog = catalog,
                running = true,
                results = mapOf(n1.key to SpeedState.Success(84, 1L)),
            ),
        )
        assertEquals("1 / 2", running.headline)
        assertEquals("最快 84 ms", running.subline)
        assertTrue(running.running)

        val okMixed = connectivityBentoDisplay(
            ConnectivityUiState(
                catalog = catalog,
                results = mapOf(
                    n1.key to SpeedState.Success(72, 1L),
                    n2.key to SpeedState.Failed,
                ),
            ),
        )
        assertEquals("1 / 2", okMixed.headline)
        assertEquals("最快 72 ms", okMixed.subline)
        assertFalse(okMixed.warnHeadline)
        assertFalse(okMixed.warnSubline)

        val allFailed = connectivityBentoDisplay(
            ConnectivityUiState(
                catalog = catalog,
                results = mapOf(
                    n1.key to SpeedState.Failed,
                    n2.key to SpeedState.Failed,
                ),
            ),
        )
        assertEquals("未测得", allFailed.headline)
        assertEquals("全部超时", allFailed.subline)
        assertTrue(allFailed.warnHeadline)
        assertTrue(allFailed.warnSubline)

        val addrWarn = connectivityBentoDisplay(
            ConnectivityUiState(
                catalog = catalog,
                results = mapOf(
                    n1.key to SpeedState.Success(95, 1L),
                    n2.key to SpeedState.Success(140, 1L),
                ),
                addresses = mapOf("p1" to AddressCheckState.Failed("HTTP 403")),
            ),
        )
        assertEquals("2 / 2", addrWarn.headline)
        assertEquals("订阅地址异常", addrWarn.subline)
        assertTrue(addrWarn.warnSubline)
    }

    @Test
    fun v221UiInvariants_speedHideDragReorderTopLayoutAndRoutingSplit() {
        val root = findRepoRoot()

        val homeSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeScreen.kt").readText().replace("\r\n", "\n")
        assertTrue("网络速率卡应在连接后通过 AnimatedVisibility 展开", homeSrc.contains("AnimatedVisibility(\n                            visible = live,"))
        assertTrue("概览顶栏应包含卡片编排快捷入口", homeSrc.contains("icon = WispIcons.GridView"))
        assertTrue("Hero 卡应承接临时暂停入口", homeSrc.contains("onOpenPause = ::openQuickPause"))
        val connCardBlock = homeSrc.substringAfter("private fun ConnectivityBentoCard(").substringBefore("private fun ProfileStatusBentoCard(")
        assertFalse("连通性卡片不应再堆叠 '查看明细' 文案", connCardBlock.contains("查看明细"))
        assertFalse("连通性卡片不应再堆叠 '重测' 胶囊", connCardBlock.contains("\"重测\""))
        assertTrue("连通性卡片右上角应提供刷新图标", connCardBlock.contains("WispIcons.Refresh"))
        val bottomArea = homeSrc.substringAfter("AppSettings.MODULE_PINNED_SERVICES ->").substringBefore("private fun DefaultProxyBentoCard(")
        assertFalse("概览底部不应再埋藏 '编排首页卡片' 按钮", bottomArea.contains("编排首页卡片"))

        val extraSrc = File(root, "app/src/main/java/com/wisp/app/feature/home/HomeExtraCards.kt").readText()
        val layoutSheetBlock = extraSrc.substringAfter("fun DashboardLayoutSheet(")
        assertTrue("首页卡片编排应使用拖动排序组件", layoutSheetBlock.contains("WispDraggableReorderPanel"))
        assertFalse("首页卡片编排不应保留上移箭头", layoutSheetBlock.contains("WispIcons.Up"))
        assertFalse("首页卡片编排不应保留下移箭头", layoutSheetBlock.contains("WispIcons.Down"))

        val routingSrc = File(root, "app/src/main/java/com/wisp/app/feature/routing/RoutingScreen.kt").readText()
        val routingActions = routingSrc.substringAfter("title = \"分流\",").substringBefore("WispSegment(")
        assertFalse("分流顶栏不应再并排放置编辑按钮", routingActions.contains("WispIcons.Edit"))
        assertTrue("分流顶栏应仅保留搜索诊断按钮", routingActions.contains("WispIcons.Search"))

        val servicesSrc = File(root, "app/src/main/java/com/wisp/app/feature/proxy/ServicesTab.kt").readText()
        assertTrue("服务页芯片行最右侧应包含筛选按钮", servicesSrc.contains("WispIcons.Filter"))
        assertTrue("服务页芯片行最右侧应包含编辑按钮", servicesSrc.contains("WispIcons.Edit"))
        assertTrue("服务页应提供 ServiceFilterSheet", servicesSrc.contains("fun ServiceFilterSheet("))
        val visSheetBlock = servicesSrc.substringAfter("fun ServiceVisibilitySheet(").substringBefore("internal fun ServiceDetailSheet(")
        assertTrue("编辑服务页应支持分组拖动排序", visSheetBlock.contains("WispDraggableReorderPanel"))

        val iconsSrc = File(root, "app/src/main/java/com/wisp/app/ui/WispIcons.kt").readText()
        assertTrue("WispIcons 应提供 6 点拖动排序图标 DragHandle", iconsSrc.contains("val DragHandle: ImageVector"))
    }

    private fun sampleEntry(id: String): ProbeCatalogEntry {
        val node = Node(
            id = id,
            name = "Node $id",
            type = NodeTypes.SHADOWSOCKS,
            server = "198.51.100.1",
            port = 443,
            params = NodeParams(method = "aes-128-gcm", password = "p"),
        )
        return ProbeCatalogEntry(
            key = ProbeNodeKey("p1", id, "hash_$id"),
            outboundTag = "x_$id",
            connectionHash = "conn_$id",
            node = node,
        )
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
