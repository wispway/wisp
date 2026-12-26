# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10），`:core` 为纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **`main`** 位于 **`v1.8.0`（Build 33，含 `v1.7.0 + v1.8.0` 全部改动）**，已合入并打 `v1.8.0` Tag：
  1. **附加节点生命周期与改后验证（源自 `v1.7.0`）**：支持无损替换指向 / 重新绑定、单节点级失效拒绝（防泄漏）、反向引用查看、删除/更新前影响预警、域名规则「保存并实测」、连接页改后追踪验证条（一键断开旧长连接 / 一键排查），以及默认开启的全局主动静默更新检查（支持 GitHub Releases 与未来服务端 JSON 清单双源解析与强更可控）。
  2. **Wisp 账号与跨端云同步基础架构（`v1.8.0`）**：纯 `:core` 三级数据分层（`STANDARD_SYNC` / `E2EE_VAULT` / `LOCAL_ONLY`）、`SyncMergeEngine`（确定性 LWW + 软删除墓碑合并，Android 与桌面端应用策略隔离）与 `CloudVaultCrypto`（AES-256-GCM + PBKDF2 + 账号 AAD 本机零知识加密）；`:app` 落地 `WispAccountStore`、`WispCloudService`（预留代码级 `WispCloudConfig` 供自建/官方服务端接入，已连代理走活动节点，退出仅清云端凭据不碰本机数据）、设置页 iOS 18 风格雕塑感头像卡片与全画布主次渐进式账号页（用户名 → 继续 → 原位展开密码）。
  3. **内置规则数据在线热更新**：`BundledPolicyData` 支持原子运行时覆盖与条目数安全下限校验；`PolicyDataUpdater` 支持 SHA-256 清单校验、代理加速下载、原子落盘与损坏自动回退随包基线；入口收敛在「代理 → 规则 → 规则详情 → 内置数据 → 检查数据更新」。
  4. **全局大厂细节精修与瘦身**：全量清理多余 `·`、句号、括号与说教文案并建立 `uiCopyDiscipline` 单测守门；设置二级子页自动收起底部悬浮导航栏；修复 `PrimaryButton` 禁用态对比度；`HomeScreen`（1,300 行）拆分为 `HomeScreen` + `HomeCards` + `ChargeConnectSlider`。

## 验证与下一步
- 106 core + 371 app = **477 项全通过（0 失败/跳过）**；`lintDebug`（0 错误）、`lintVitalRelease`、Debug 与三架构正式签名 Release 全通过；证书 `CN=Wisp Release`（`3ceafd53...88c65e6`，v2/v3）。
- Android 14 x86_64 模拟器 + 真实 `libbox 1.14.10` 多轮实测：全画布主次账号页深浅色两步交互（含软键盘托举底部主按钮）、雕塑感设置头像、子页自动隐藏底栏、规则详情蓝色数据更新入口与实时 VPN 启动（0 崩溃、0 内核报错）。
- 本机现场已清理（移除 `audit110`–`audit160`、`build/`、`mitm_mcp_traffic.db` 与已合并旧分支）；`.local/candidates/` 仅保留正式签名 `Wisp-1.8.0-<abi>.apk` 与用于在线升级验证的 `Wisp-1.7.0-9a5e906-arm64-v8a.apk`。

偏好：专业克制、对齐 Surge 6 与 Apple 原生主次质感并保持 Wisp 原创、无多余绿色/紫色/说教文案与标点；新功能先沟通再开发。本文滚动替换，不追加历史。
