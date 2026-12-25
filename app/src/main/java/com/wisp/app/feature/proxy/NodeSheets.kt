package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.service.MemberPick
import com.wisp.app.data.AppSettings
import com.wisp.app.data.LocalNodeEdit
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.nodeParamHash
import com.wisp.app.service.ConnPhase
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowDivider
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LoadedProfileConfig(val config: WispConfig?, val loaded: Boolean)

@Composable
private fun rememberProfileConfig(graph: AppGraph, profileId: String): Pair<WispConfig?, Boolean> {
    val currentConfig by graph.repository.currentConfig.collectAsStateWithLifecycle()
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val prefsState by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val revision = index.profiles.firstOrNull { it.id == profileId }?.revision
    val prefs = prefsState.profiles[profileId]
    val state by produceState(
        initialValue = if (currentConfig?.id == profileId) LoadedProfileConfig(currentConfig, true) else LoadedProfileConfig(null, false),
        profileId, revision, prefs, currentConfig,
    ) {
        if (currentConfig?.id == profileId) {
            value = LoadedProfileConfig(currentConfig, true)
        } else {
            value = LoadedProfileConfig(withContext(Dispatchers.IO) { graph.repository.loadProfile(profileId)?.config }, true)
        }
    }
    return state.config to state.loaded
}

/**
 * Node details: local alias, favorite/pin and (for manually imported profiles only) local
 * connection-parameter edits. Also reachable for non-current profiles from quick pick: loads that
 * source's own config and offers direct SELECT group membership with a single cross-source confirm.
 */
@Composable
fun NodeDetailSheet(
    graph: AppGraph,
    profileId: String,
    nodeId: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val (profileConfig, loaded) = rememberProfileConfig(graph, profileId)
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val prefsState by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val live = profileConfig?.nodes?.firstOrNull { it.id == nodeId }
    val sourceExists = index.profiles.any { it.id == profileId }
    if (live == null) {
        SheetHeader(title = "节点详情", controller = controller)
        if (!loaded) {
            SheetPanel { SheetRow(title = "正在读取节点…") }
        } else {
            SheetPanel {
                SheetRow(
                    title = if (sourceExists) "节点已不存在" else "来源已删除",
                )
            }
        }
        return
    }
    val isCurrent = profileConfig.id == index.currentId
    val isSubscription = index.profiles.firstOrNull { it.id == profileId }?.sourceUrl?.isNotBlank() == true
    val profileName = index.profiles.firstOrNull { it.id == profileId }?.name ?: profileConfig.name
    val pref = prefsState.profiles[profileId]?.get(nodeId) ?: NodePref()
    var aliasDialog by remember { mutableStateOf(false) }
    var busyGroup by remember { mutableStateOf<String?>(null) }
    var pickError by remember { mutableStateOf<String?>(null) }

    SheetHeader(title = "节点详情", subtitle = live.name, controller = controller)
    SheetPanel {
        SheetRow(title = "来源", value = profileName)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "协议", value = nodeProtocolLabel(live))
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "服务器", value = live.server)
        RowDivider(Modifier.padding(horizontal = 20.dp))
        SheetRow(title = "端口", value = live.port.toString())
    }

    val directGroups = NodeQuickPick.directSelectGroups(profileConfig, live.id)
    val defaultGroup = NodeQuickPick.defaultSelectGroup(profileConfig)
    if (directGroups.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            directGroups.forEachIndexed { i, g ->
                if (i > 0) RowDivider(Modifier.padding(horizontal = 20.dp))
                val savedForGroup = settings.savedSelections[profileId].orEmpty()
                val selectedId = if (!isCurrent) null else if (g.id == defaultGroup?.id) {
                    NodeQuickPick.manualSelectedNodeId(profileConfig, state.groups, savedForGroup)
                } else {
                    state.groups.firstOrNull { it.tag == g.id }?.selected
                        ?: savedForGroup[g.id]
                }
                SheetRow(
                    title = if (g.id == profileConfig.defaultProxy) "${g.name}（默认）" else g.name,
                    subtitle = if (!isCurrent) "切换来源" else null,
                    checked = selectedId == live.id,
                    value = if (busyGroup == g.id) "…" else null,
                    onClick = {
                        if (busyGroup != null || selectedId == live.id) return@SheetRow
                        pickError = null
                        if (isCurrent) {
                            scope.launch {
                                busyGroup = g.id
                                val res = graph.controller.pickGroupMember(
                                    MemberPick(profileId, g.id, live.id, nodeParamHash(live), requireDefault = g.id == defaultGroup?.id),
                                )
                                busyGroup = null
                                if (res is NodePickResult.Failed) pickError = res.reason
                            }
                        } else {
                            controller.open(SheetSpec("cross-pick-$profileId-${g.id}-${live.id}") { ctl ->
                                CrossProfilePickSheet(
                                    graph = graph,
                                    target = CrossPickTarget(
                                        profileId = profileId,
                                        profileName = profileName,
                                        groupId = g.id,
                                        groupName = g.name,
                                        requireDefault = g.id == defaultGroup?.id,
                                        nodeId = live.id,
                                        nodeName = live.name,
                                        paramHash = nodeParamHash(live),
                                    ),
                                    controller = ctl,
                                )
                            })
                        }
                    },
                )
            }
        }
        if (pickError != null) {
            Text(
                pickError!!,
                style = WispType.caption,
                color = c.warn,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
            )
        }
    }
    if (!isSubscription) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            SheetRow(title = "本地别名", value = pref.alias ?: "未设置", onClick = { aliasDialog = true })
            RowDivider(Modifier.padding(horizontal = 20.dp))
            SheetRow(
                title = "编辑节点参数",
                subtitle = "仅本机生效，不修改原配置",
                onClick = {
                    controller.open(SheetSpec("node-edit-$nodeId") { ctl ->
                        NodeEditSheet(graph, profileId, nodeId, ctl)
                    })
                },
            )
        }
    } else {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            SheetRow(title = "本地别名", value = pref.alias ?: "未设置", onClick = { aliasDialog = true })
        }
    }
    if (state.nodeDirty && state.runningProfileId == profileId && state.phase == ConnPhase.CONNECTED) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "参数已保存，当前连接仍按旧配置",
                    style = WispType.label,
                    color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                RowAction("重新加载", { graph.controller.reapplySettings() })
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    SheetPanel {
        ToggleRow(
            title = "收藏",
            checked = pref.favorite,
            onChange = { on ->
                scope.launch { graph.controller.saveNodePref(profileId, nodeId) { it.copy(favorite = on) } }
            },
        )
        RowDivider(Modifier.padding(horizontal = 20.dp))
        ToggleRow(
            title = "置顶",
            checked = pref.pinned,
            onChange = { on ->
                scope.launch { graph.controller.saveNodePref(profileId, nodeId) { it.copy(pinned = on) } }
            },
        )
    }
    if (aliasDialog) {
        NodeAliasDialog(
            initial = pref.alias.orEmpty(),
            onDismiss = { aliasDialog = false },
            onSave = { value ->
                aliasDialog = false
                scope.launch {
                    graph.controller.saveNodePref(profileId, nodeId) { it.copy(alias = value) }
                }
            },
        )
    }
}

@Composable
private fun NodeAliasDialog(initial: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    val c = LocalWispColors.current
    var alias by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.panel,
        titleContentColor = c.ink,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(21.dp),
        title = { Text("本地别名", style = WispType.sheetTitle, color = c.ink) },
        text = {
            Column {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = nodeFieldColors(),
                )
                Text(
                    "留空恢复原名称",
                    style = WispType.caption,
                    color = c.mid,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(alias.trim().takeIf { it.isNotEmpty() }) }) {
                Text("保存", color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = c.mid) } },
    )
}

/** Local parameter edit form for manually imported nodes; fields depend on what the node supports. */
@Composable
fun NodeEditSheet(
    graph: AppGraph,
    profileId: String,
    nodeId: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val scope = rememberCoroutineScope()
    val (profileConfig, loaded) = rememberProfileConfig(graph, profileId)
    val live: Node? = profileConfig?.nodes?.firstOrNull { it.id == nodeId }
    if (live == null) {
        SheetHeader(title = "编辑节点参数", controller = controller)
        SheetPanel { SheetRow(title = if (loaded) "节点已不存在" else "正在读取节点…") }
        return
    }
    val tls = live.tls
    val reality = tls?.reality
    val transport = live.transport
    val showTransport = transport != null && (
        transport.type == "ws" || transport.type == "http" ||
            !transport.path.isNullOrBlank() || !transport.host.isNullOrBlank()
        )
    var server by remember(nodeId) { mutableStateOf(live.server) }
    var port by remember(nodeId) { mutableStateOf(live.port.toString()) }
    var uuid by remember(nodeId) { mutableStateOf(live.params.uuid.orEmpty()) }
    var password by remember(nodeId) { mutableStateOf(live.params.password.orEmpty()) }
    var method by remember(nodeId) { mutableStateOf(live.params.method.orEmpty()) }
    var sni by remember(nodeId) { mutableStateOf(tls?.sni.orEmpty()) }
    var publicKey by remember(nodeId) { mutableStateOf(reality?.publicKey.orEmpty()) }
    var shortId by remember(nodeId) { mutableStateOf(reality?.shortId.orEmpty()) }
    var wsPath by remember(nodeId) { mutableStateOf(transport?.path.orEmpty()) }
    var wsHost by remember(nodeId) { mutableStateOf(transport?.host.orEmpty()) }
    val portValue = port.trim().toIntOrNull()
    val portValid = portValue != null && portValue in 1..65535
    val valid = server.isNotBlank() && portValid

    SheetHeader(title = "编辑节点参数", subtitle = "仅保存在本机", controller = controller)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        NodeField("服务器", server) { server = it }
        NodeField("端口", port) { port = it }
        if (port.isNotBlank() && !portValid) {
            Text("端口范围 1–65535", style = WispType.caption, color = c.warn)
        }
        if (live.params.uuid != null) NodeField("UUID", uuid) { uuid = it }
        if (live.params.password != null) NodeField("密码", password) { password = it }
        if (live.params.method != null) NodeField("加密方式", method) { method = it }
        if (tls != null) NodeField("SNI", sni) { sni = it }
        if (reality != null) {
            NodeField("Reality 公钥", publicKey) { publicKey = it }
            NodeField("Reality Short ID", shortId) { shortId = it }
        }
        if (showTransport) {
            NodeField("WebSocket 路径", wsPath) { wsPath = it }
            NodeField("WebSocket Host", wsHost) { wsHost = it }
        }
    }
    PrimaryButton(
        text = "保存",
        enabled = valid,
        onClick = {
            val edit = LocalNodeEdit(
                server = server.trim().ifEmpty { null },
                port = portValue,
                uuid = if (live.params.uuid != null) uuid.trim().ifEmpty { null } else null,
                password = if (live.params.password != null) password.ifEmpty { null } else null,
                method = if (live.params.method != null) method.trim().ifEmpty { null } else null,
                sni = if (tls != null) sni.trim().ifEmpty { null } else null,
                realityPublicKey = if (reality != null) publicKey.trim().ifEmpty { null } else null,
                realityShortId = if (reality != null) shortId.trim().ifEmpty { null } else null,
                wsPath = if (showTransport) wsPath.trim().ifEmpty { null } else null,
                wsHost = if (showTransport) wsHost.trim().ifEmpty { null } else null,
            )
            scope.launch {
                val saved = graph.controller.saveNodePref(profileId, nodeId) { current ->
                    current.copy(edit = edit.takeIf { !it.isEmpty })
                }
                if (saved) controller.close()
            }
        },
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun NodeField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = nodeFieldColors(),
    )
}

@Composable
private fun nodeFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = LocalWispColors.current.ink,
    unfocusedTextColor = LocalWispColors.current.ink,
    focusedContainerColor = LocalWispColors.current.panel,
    unfocusedContainerColor = LocalWispColors.current.panel,
    focusedBorderColor = LocalWispColors.current.accent,
    unfocusedBorderColor = LocalWispColors.current.edge,
    focusedLabelColor = LocalWispColors.current.accent,
    unfocusedLabelColor = LocalWispColors.current.mid,
    cursorColor = LocalWispColors.current.accent,
)
