# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10）。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **v1.5.0（28）** 已合并至 `main@1bd8fa1` 并打 Tag `v1.5.0` 推送至远端，等待在 GitHub Releases 页面上传 `.local/candidates/Wisp-1.5.0-build28-arm64-v8a.apk` 及同名 `.sha256` 发布首个正式 Release。
- **`feat/v1.6.0`**（代码提交 `32314d6`，版本 **1.6.0 / build 29**）已推送远端，暂未合并 `main`、未打 `v1.6.0` Tag，待真机验收与审计：
  - **跨配置附加节点（节点引用）**：纯 `:core` 模块 `AttachedNodes.kt` 以 `ext:<refId>` 隔离出站标签并按参数指纹自动跟随来源改名；不合并对方规则/DNS/策略组，不复制凭据到宿主配置，失效时安全回退默认代理（绝不静默直连）。单配置用户隐藏入口，多配置在配置详情提供「附加节点」(`AttachedNodesSheet`)，个人规则、应用分流、走向查询、网站诊断与实时连接全面打通。
  - **连接观测与诊断闭环**：拆分 `ConnectionDetailSheet` 与 `LogsScreen`，连接详情一键跳转「诊断此网站」（自动带入真实域名与应用包名）；列表新增「最近结束」与「仅看改后新连接」筛选及改前/改后标记，不伪造独立 DNS 记录。
  - **多架构分包与云更新适配**：支持 `-PwispAbiSplits` 一次产出 `arm64-v8a` / `armeabi-v7a` / `x86_64` 正式签名分包，`AppUpdater` 按设备 `Build.SUPPORTED_ABIS` 自动匹配对应架构 APK。
  - **模块化瘦身与跨端准备**：从 `RunController` 拆出 `ProfileMaintenanceCoordinator`，从 `ConnectionsLogsScreen` 拆出 `ConnectionDetailSheet` 与 `LogsScreen`；`PolicyTransfer` 升级 v2 区分通用规则与平台专属应用策略（兼容 v1 与未来 Windows v2 备份），新增 `:core` 零 `android.*` 导入守门测试。

## 验证与待办
- **自动化回归**：94 core + 351 app = **445 项测试全通过（0 失败 / 0 跳过）**；`lintDebug`、`lintVitalRelease` 及多架构正式签名 Release 全通过。新增测试：`V160AttachedNodesAndPortabilityTest`、`V160AttachedNodesAndConnectionsTest`。
- **Android 14 x86_64 模拟器 + 真实 `libbox 1.14.10`**：实测双配置下附加节点添加/移除、深浅色界面、个人规则指定附加节点、走向查询、离线/在线网站诊断、含 `ext:<refId>` 出站的真实 VPN 启动、近期结束连接展开与「连接详情 → 诊断此网站」一键闭环（0 崩溃、0 内核报错）。
- **本机正式签名候选包**（`.local/candidates/`，均已 `apksigner` v2+v3 校验 `CN=Wisp Release` 证书 `3ceafd53...88c65e6` 及 `aapt2` `versionCode=29` 单架构校验）：
  - `Wisp-1.6.0-32314d6-arm64-v8a.apk`（主力 64 位真机，`03e38c53...`）
  - `Wisp-1.6.0-32314d6-armeabi-v7a.apk`（旧 32 位 ARM 设备，`10604bde...`）
  - `Wisp-1.6.0-32314d6-x86_64.apk`（x86_64 平板/模拟器，`29ee8e35...`）
  - 同步保留 `Wisp-1.5.0-build28-arm64-v8a.apk` 及 `.sha256` 供发布首个 `v1.5.0` Release。
- **待真机验收**：`v1.4.0 → v1.5.0` 线上云更新闭环；真机实网验证 `v1.6.0` 覆盖安装、跨订阅附加节点真实流量转发、来源订阅更新改名/下线回退提示及连接改后验证流畅度。

偏好：专业克制、对齐 Surge 6 质感并保持 Wisp 原创、无多余绿色/紫色与开发术语；新功能先沟通再开发。本文滚动替换，不追加历史。
