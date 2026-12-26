# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 当前正式基线：`main` 已发布 **v1.10.0**（`versionCode = 35` / `1.10.0`，Tag `v1.10.0`）。
- 当前待验收开发分支：**`feat/v1.11.0`**（`versionCode = 36` / `1.11.0` — **高级路由编排**，已本地提交，**暂未合并 `main`、未打标签、未推送**，待用户真机验收与审计通过后自行合并）：
  - **可视化组合规则（AND / OR / NOT）与 `sing-box` JSON 核心路由无损导入**：`CompositeRules.kt` + `CompositeRuleEditorUi.kt` + `SingBoxJsonImporter.kt` + `PolicyEngine`/`Compiler`/`PolicyQuery`/`SiteDiagnostics`；最大嵌套 2 层，支持应用、域名/后缀/关键词、IP 网段、端口/端口范围、TCP/UDP、协议与外部规则集，查询与诊断采用 Kleene 三值逻辑避免未知字段误报；不支持的非移动端字段仍明确提示拒绝导入。
  - **两跳可视化链式代理（`pc_*`）与 Surge 风格实时路径拓扑**：`ProxyChains.kt` + `RouteTopology.kt` + `ProxyChainsUi.kt` + `TopologyUi.kt`；支持前置中转（节点 / 自定义策略组 / 当前配置策略组）→ 最终落地（单节点或上限 12 节点的受控自定义策略组），协议兼容守门（阻止 HTTP 承载 QUIC 与自环，提示未实测 UDP 与双层 QUIC）、`CustomGroup` 纳入链式代理且 DFS 防循环、`GroupSelectionCoordinator` 前置全失联防级联误判、单链路防泄漏（`REJECT`）、端到端实测及统一 `TopologyTrail` 实时/预计路径条。
  - **智能策略组选路侧重预设**：`SmartPreference`（均衡 / 稳定可用 / 低延迟 / 带宽优先）与按服务类别推荐默认侧重，无下载测速数据时如实提示。
  - **零凭据策略备份与智能恢复 v3**：`PolicyTransfer.VERSION = 3` 纳入自定义策略组、全局服务分流、组合规则与零凭据链式代理（节点按 `paramHash` 唯一匹配不猜名称），兼容 v1/v2 导入且修复旧版导入不覆盖已有编排配置、修复 `PolicyAuditRepair.repairAll` 保护健康自定义策略组与链路规则。
- 验证结果（JDK 21）：`:core:test` **135** + `:app:testDebugUnitTest` **416** = **551 项全通过**，`lintDebug` / `lintVitalRelease` **0 错误**（新增文件 0 警告）；Android 14 模拟器 + 真实 `libbox 1.14.10` 启动同时运行自定义策略组、TCP/QUIC 双跳 `detour` 链式代理、`logical` 组合规则与服务规则全通过（`VPN_RUNNING=True`，`FATAL=0`，`WISP_ERR=0`），浅色与 OLED 深色模式截图复核通过。
- 候选交付包（正式签名 `CN=Wisp Release` / `3ceafd53...`，`apksigner` 核验通过）：`.local/candidates/Wisp-1.11.0-{arm64-v8a,armeabi-v7a,x86_64}.apk` 与 `SHA256SUMS-1.11.0.txt`。本文滚动替换，不追加历史。
