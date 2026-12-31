package com.wisp.app.feature.proxy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisp.app.AppGraph
import com.wisp.app.data.AppSettings
import com.wisp.app.data.LocalNodeEdit
import com.wisp.app.data.NodePickResult
import com.wisp.app.data.NodePref
import com.wisp.app.data.NodeQuickPick
import com.wisp.app.data.nodeParamHash
import com.wisp.app.service.ConnPhase
import com.wisp.app.service.MemberPick
import com.wisp.app.ui.AppRoute
import com.wisp.app.ui.InsetDivider
import com.wisp.app.ui.LocalRouteNavigator
import com.wisp.app.ui.LocalWispColors
import com.wisp.app.ui.PrimaryButton
import com.wisp.app.ui.RowAction
import com.wisp.app.ui.RowIconBadge
import com.wisp.app.ui.SheetController
import com.wisp.app.ui.SheetHeader
import com.wisp.app.ui.SheetPanel
import com.wisp.app.ui.SheetRow
import com.wisp.app.ui.SheetSpec
import com.wisp.app.ui.ToggleRow
import com.wisp.app.ui.WispIcons
import com.wisp.app.ui.WispRow
import com.wisp.app.ui.WispTextField
import com.wisp.app.ui.WispType
import com.wisp.app.ui.nodeProtocolLabel
import com.wisp.core.model.Node
import com.wisp.core.model.WispConfig
import com.wisp.core.parse.ShareLinkEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
 * Node details: info, direct group pick, single-node share link & QR code (v1.0.0),
 * local alias, favorite/pin and (for manually imported profiles) parameter edits.
 */
@Composable
fun NodeDetailSheet(
    graph: AppGraph,
    profileId: String,
    nodeId: String,
    controller: SheetController,
) {
    val c = LocalWispColors.current
    val s = com.wisp.app.ui.LocalAppStrings.current
    val nav = LocalRouteNavigator.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val (profileConfig, loaded) = rememberProfileConfig(graph, profileId)
    val index by graph.repository.index.collectAsStateWithLifecycle()
    val prefsState by graph.nodePrefs.state.collectAsStateWithLifecycle()
    val testState by graph.nodeTestStore.state.collectAsStateWithLifecycle()
    val settings by graph.settingsStore.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val live = profileConfig?.nodes?.firstOrNull { it.id == nodeId }
    val sourceExists = index.profiles.any { it.id == profileId }
    if (live == null) {
        SheetHeader(title = s.tr("节点详情", "Node Details"), controller = controller)
        if (!loaded) {
            SheetPanel { SheetRow(title = s.tr("正在读取节点…", "Loading node…")) }
        } else {
            SheetPanel {
                SheetRow(title = if (sourceExists) s.tr("节点已不存在", "Node no longer exists") else s.tr("来源已删除", "Source profile deleted"))
            }
        }
        return
    }
    val isCurrent = profileConfig.id == index.currentId
    val isSubscription = index.profiles.firstOrNull { it.id == profileId }?.sourceUrl?.isNotBlank() == true
    val profileName = index.profiles.firstOrNull { it.id == profileId }?.name ?: profileConfig.name
    val pref = prefsState.profiles[profileId]?.get(nodeId) ?: NodePref()
    val shareLink = remember(live) { ShareLinkEncoder.encode(live) }
    var aliasDialog by remember { mutableStateOf(false) }
    var busyGroup by remember { mutableStateOf<String?>(null) }
    var pickError by remember { mutableStateOf<String?>(null) }
    var linkCopied by remember { mutableStateOf(false) }

    LaunchedEffect(linkCopied) {
        if (linkCopied) {
            delay(2_200L)
            linkCopied = false
        }
    }

    SheetHeader(title = s.tr("节点详情", "Node Details"), subtitle = live.name, controller = controller)
    SheetPanel {
        SheetRow(title = s.tr("来源", "Profile"), value = profileName)
        InsetDivider(16.dp)
        SheetRow(title = s.tr("协议", "Protocol"), value = nodeProtocolLabel(live))
        InsetDivider(16.dp)
        SheetRow(title = s.tr("服务器", "Server"), value = live.server)
        InsetDivider(16.dp)
        SheetRow(title = s.tr("端口", "Port"), value = live.port.toString())
        val portHops = live.params.serverPorts
        if (!portHops.isNullOrEmpty()) {
            InsetDivider(16.dp)
            SheetRow(title = s.tr("端口跳跃", "Port Hopping"), value = portHops.joinToString(", "))
        }
        val localAddrs = live.params.localAddress
        if (!localAddrs.isNullOrEmpty()) {
            InsetDivider(16.dp)
            SheetRow(title = s.tr("本地隧道地址", "Local Tunnel"), value = localAddrs.joinToString(", "))
        }
        val wgMtu = live.params.mtu
        if (wgMtu != null) {
            InsetDivider(16.dp)
            SheetRow(title = "MTU", value = wgMtu.toString())
        }
    }

    val diagSnap = remember(testState, profileId, nodeId) { graph.nodeTestStore.snapshot(profileId, nodeId) }
    val diagSummary = remember(diagSnap, s.isEnglish) {
        when {
            diagSnap?.downloadMbps != null && diagSnap.avgLatencyMs != null ->
                String.format(java.util.Locale.US, "%d ms  %.1f Mbps", diagSnap.avgLatencyMs, diagSnap.downloadMbps)
            diagSnap?.avgLatencyMs != null -> "${diagSnap.avgLatencyMs} ms"
            diagSnap?.downloadMbps != null -> String.format(java.util.Locale.US, "%.1f Mbps", diagSnap.downloadMbps)
            diagSnap != null && diagSnap.lossPercent >= 100 -> s.tr("无响应", "No reply")
            else -> s.tr("未检测", "Not tested")
        }
    }
    Spacer(Modifier.height(12.dp))
    SheetPanel {
        WispRow(
            title = s.tr("节点综合检测", "Node Diagnostics"),
            value = diagSummary,
            valueColor = if (diagSnap?.avgLatencyMs != null) c.accent else c.mid,
            leading = { RowIconBadge(WispIcons.Radar, tint = c.accent, containerColor = c.focus) },
            onClick = {
                if (nav != null) {
                    controller.close()
                    nav.push(AppRoute.NodeDiagnostics(profileId, live.id))
                } else {
                    controller.open(SheetSpec("node-diag-$profileId-$nodeId") { ctl ->
                        NodeDiagnosticsSheet(graph, profileId, live, live.id, ctl)
                    })
                }
            },
        )
    }

    val directGroups = NodeQuickPick.directSelectGroups(profileConfig, live.id)
    val defaultGroup = NodeQuickPick.defaultSelectGroup(profileConfig)
    // Current-profile nodes are already selected by tapping the node tile directly;
    // only surface secondary manual groups (without "(默认)") or a clear cross-profile switch action.
    if (!isCurrent && directGroups.isNotEmpty()) {
        val targetGroup = defaultGroup?.takeIf { it in directGroups } ?: directGroups.first()
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            SheetRow(
                title = s.tr("切换并选用此节点", "Switch Profile & Use Node"),
                subtitle = s.tr("切换至 $profileName", "Switch to $profileName"),
                onClick = {
                    controller.open(SheetSpec("cross-pick-$profileId-${targetGroup.id}-${live.id}") { ctl ->
                        CrossProfilePickSheet(
                            graph = graph,
                            target = CrossPickTarget(
                                profileId = profileId,
                                profileName = profileName,
                                groupId = targetGroup.id,
                                groupName = targetGroup.name,
                                requireDefault = targetGroup.id == defaultGroup?.id,
                                nodeId = live.id,
                                nodeName = live.name,
                                paramHash = nodeParamHash(live),
                            ),
                            controller = ctl,
                        )
                    })
                },
            )
        }
    } else if (isCurrent) {
        val extraGroups = directGroups.filterNot { it.id == profileConfig.defaultProxy }
        if (extraGroups.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SheetPanel {
                extraGroups.forEachIndexed { i, g ->
                    if (i > 0) InsetDivider(16.dp)
                    val savedForGroup = settings.savedSelections[profileId].orEmpty()
                    val selectedId = state.groups.firstOrNull { it.tag == g.id }?.selected
                        ?: savedForGroup[g.id]
                    SheetRow(
                        title = g.name,
                        checked = selectedId == live.id,
                        value = if (busyGroup == g.id) "…" else null,
                        onClick = {
                            if (busyGroup != null || selectedId == live.id) return@SheetRow
                            pickError = null
                            scope.launch {
                                busyGroup = g.id
                                val res = graph.controller.pickGroupMember(
                                    MemberPick(profileId, g.id, live.id, nodeParamHash(live), requireDefault = false),
                                )
                                busyGroup = null
                                if (res is NodePickResult.Failed) pickError = res.reason
                                else haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
    }

    val referencingHosts = remember(profileId, live) {
        graph.controller.attachedNodes.referencingHosts(profileId, live)
    }
    if (referencingHosts.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            SheetRow(
                title = s.tr("被其他配置引用", "Referenced by Profiles"),
                value = if (referencingHosts.size == 1) referencingHosts.first()
                else s.tr("${referencingHosts.size} 个配置", "${referencingHosts.size} profiles"),
                valueColor = c.accent,
                subtitle = if (referencingHosts.size > 1) referencingHosts.joinToString(s.tr("、", ", ")) else null,
            )
        }
    }

    if (shareLink != null) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            WispRow(
                title = s.tr("复制分享链接", "Copy Share Link"),
                value = if (linkCopied) s.tr("已复制", "Copied") else null,
                valueColor = c.accent,
                leading = { RowIconBadge(WispIcons.Copy, tint = c.accent, containerColor = c.focus) },
                chevron = false,
                onClick = {
                    if (copyShareLink(context, live.name, shareLink)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        linkCopied = true
                    }
                },
            )
            InsetDivider(56.dp)
            WispRow(
                title = s.tr("显示二维码", "Show QR Code"),
                leading = { RowIconBadge(WispIcons.QrCode, tint = c.mid, containerColor = c.neutralBg) },
                onClick = {
                    controller.open(SheetSpec("node-qr-$nodeId") { ctl ->
                        NodeQrSheet(live, shareLink, ctl)
                    })
                },
            )
        }
    }

    Spacer(Modifier.height(12.dp))
    SheetPanel {
        SheetRow(title = s.tr("本地别名", "Local Alias"), value = pref.alias ?: s.tr("未设置", "None"), onClick = { aliasDialog = true })
        if (!isSubscription) {
            InsetDivider(16.dp)
            SheetRow(
                title = s.tr("编辑节点参数", "Edit Parameters"),
                onClick = {
                    controller.open(SheetSpec("node-edit-$nodeId") { ctl ->
                        NodeEditSheet(graph, profileId, nodeId, ctl)
                    })
                },
            )
        }
    }

    if (state.nodeDirty && state.runningProfileId == profileId && state.phase == ConnPhase.CONNECTED) {
        Spacer(Modifier.height(12.dp))
        SheetPanel {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    s.tr("参数已保存，重新加载后生效", "Saved; reload to apply"),
                    style = WispType.label,
                    color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                RowAction(s.tr("重新加载", "Reload"), { graph.controller.reapplySettings() })
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    SheetPanel {
        ToggleRow(
            title = s.tr("收藏", "Starred"),
            checked = pref.favorite,
            onChange = { on ->
                scope.launch { graph.controller.saveNodePref(profileId, nodeId) { it.copy(favorite = on) } }
            },
        )
        InsetDivider(16.dp)
        ToggleRow(
            title = s.tr("置顶", "Pinned"),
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
    val s = com.wisp.app.ui.LocalAppStrings.current
    var alias by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.sheetCard,
        titleContentColor = c.ink,
        shape = RoundedCornerShape(18.dp),
        title = { Text(s.tr("本地别名", "Local Alias"), style = WispType.sheetTitle, color = c.ink) },
        text = {
            Column {
                WispTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = s.tr("显示名称", "Display Name"),
                    placeholder = s.tr("留空恢复原名称", "Leave blank to restore original"),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(alias.trim().takeIf { it.isNotEmpty() }) }) {
                Text(s.tr("保存", "Save"), color = c.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.tr("取消", "Cancel"), color = c.mid) } },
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
    val s = com.wisp.app.ui.LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val (profileConfig, loaded) = rememberProfileConfig(graph, profileId)
    val live: Node? = profileConfig?.nodes?.firstOrNull { it.id == nodeId }
    if (live == null) {
        SheetHeader(title = s.tr("编辑节点参数", "Edit Node Parameters"), controller = controller)
        SheetPanel { SheetRow(title = if (loaded) s.tr("节点已不存在", "Node no longer exists") else s.tr("正在读取节点…", "Loading node…")) }
        return
    }
    val tls = live.tls
    val reality = tls?.reality
    val transport = live.transport
    val showTransport = transport != null && (
        transport.type == "ws" || transport.type == "http" || transport.type == "httpupgrade" ||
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

    SheetHeader(title = s.tr("编辑节点参数", "Edit Node Parameters"), controller = controller)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WispTextField(value = server, onValueChange = { server = it }, label = s.tr("服务器", "Server"), placeholder = s.tr("域名或 IP", "Host or IP"))
        WispTextField(value = port, onValueChange = { port = it }, label = s.tr("端口", "Port"), placeholder = "1–65535")
        if (port.isNotBlank() && !portValid) {
            Text(s.tr("端口范围 1–65535", "Port must be 1–65535"), style = WispType.caption, color = c.warn)
        }
        if (live.params.uuid != null) {
            WispTextField(value = uuid, onValueChange = { uuid = it }, label = "UUID", placeholder = s.tr("输入 UUID", "Enter UUID"))
        }
        if (live.params.password != null) {
            WispTextField(value = password, onValueChange = { password = it }, label = s.tr("密码", "Password"), placeholder = s.tr("输入密码", "Enter password"))
        }
        if (live.params.method != null) {
            WispTextField(value = method, onValueChange = { method = it }, label = s.tr("加密方式", "Cipher"), placeholder = s.tr("如 aes-256-gcm", "e.g. aes-256-gcm"))
        }
        if (tls != null) {
            WispTextField(value = sni, onValueChange = { sni = it }, label = "SNI", placeholder = s.tr("域名", "Domain"))
        }
        if (reality != null) {
            WispTextField(value = publicKey, onValueChange = { publicKey = it }, label = s.tr("Reality 公钥", "Reality Public Key"), placeholder = s.tr("输入公钥", "Enter public key"))
            WispTextField(value = shortId, onValueChange = { shortId = it }, label = "Reality Short ID", placeholder = s.tr("可选", "Optional"))
        }
        if (showTransport) {
            WispTextField(value = wsPath, onValueChange = { wsPath = it }, label = s.tr("路径", "Path"), placeholder = "/")
            WispTextField(value = wsHost, onValueChange = { wsHost = it }, label = "Host", placeholder = s.tr("可选", "Optional"))
        }
    }
    PrimaryButton(
        text = s.tr("保存", "Save"),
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
