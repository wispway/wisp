package com.wisp.app

import com.wisp.app.feature.proxy.shouldShowGroupsTab
import com.wisp.core.model.Group
import com.wisp.core.model.GroupType
import com.wisp.core.model.Node
import com.wisp.core.model.NodeParams
import com.wisp.core.model.NodeTypes
import com.wisp.core.model.WispConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvergenceStageBTest {
    private fun node(id: String) = Node(
        id = id, name = id, type = NodeTypes.SHADOWSOCKS, server = "127.0.0.1", port = 1080,
        params = NodeParams(method = "aes-128-gcm", password = "pw"),
    )

    @Test
    fun singleNodeTrivialGroupHidesGroupTabWhileRealChoicesKeepIt() {
        val single = WispConfig(
            id = "s", name = "单节点",
            nodes = listOf(node("n1")),
            groups = listOf(Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n1"))),
            defaultProxy = "g_default",
        )
        assertFalse(shouldShowGroupsTab(single))

        val multi = single.copy(
            nodes = listOf(node("n1"), node("n2")),
            groups = listOf(Group(id = "g_default", name = "默认代理", type = GroupType.SELECT, members = listOf("n1", "n2"))),
        )
        assertTrue(shouldShowGroupsTab(multi))

        val multiGroups = single.copy(
            groups = listOf(
                Group(id = "g1", name = "组1", type = GroupType.SELECT, members = listOf("n1")),
                Group(id = "g2", name = "组2", type = GroupType.SELECT, members = listOf("n1")),
            ),
        )
        assertTrue(shouldShowGroupsTab(multiGroups))
    }
}
