# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10），`:core` 为纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **`main`** 位于 `v1.6.1`（`8c963f9`，Build 31，已发布正式 Release）。
- **`feat/v1.7.0`**（`78fa66b`，版本 **1.7.0 / Build 32**）已完成文案去噪精修并推送至远端，**暂未合并 `main`、未打 Tag**。
- **`feat/v1.8.0`**（基于 `feat/v1.7.0@78fa66b`，代码 `55728e3`，版本 **1.8.0 / Build 33**）已推送至远端，**暂未合并 `main`、未打 Tag、未发 Release**，交付与 `v1.7.0` 一起真机动态验收与审计：
  1. **Wisp 账号与跨端云同步基础架构**：纯 `:core` 三级数据分层（`STANDARD_SYNC` / `E2EE_VAULT` / `LOCAL_ONLY`）、`SyncMergeEngine`（确定性 LWW + 软删除墓碑合并，Android 与桌面端应用策略隔离）与 `CloudVaultCrypto`（AES-256-GCM + PBKDF2 + 账号 AAD 本机零知识加密）；`:app` 新增 `WispAccountStore`、`WispCloudService`（支持已连代理经活动节点加速与自建服务器配置，退出仅清云端会话不碰本地数据）及 iOS 风格设置页雕塑感头像卡片与一体分组账号页。
  2. **内置规则数据在线热更新**：`BundledPolicyData` 支持原子运行时覆盖与条目数安全下限校验；`PolicyDataUpdater` 支持 SHA-256 清单校验、代理加速下载、原子落盘与损坏自动回退随包基线；入口收在「规则详情 → 内置数据 → 检查数据更新」。
  3. **全应用大厂化 UI 细节与文案去噪**：全量清理五页及弹层多余 `·`、句号、括号与说教文案并建立自动化 `uiCopyDiscipline` 单测守门；设置二级子页自动隐藏底部悬浮导航栏；修复 `PrimaryButton` 禁用态对比度；`HomeScreen`（1,300 行）拆分为 `HomeScreen` + `HomeCards` + `ChargeConnectSlider`。

## 验证与下一步
- 106 core + 371 app = **477 项全通过（0 失败/跳过）**；`lintDebug`（0 错误）、`lintVitalRelease`、Debug 与三架构正式签名 Release 全通过；证书 `CN=Wisp Release`（`3ceafd53...88c65e6`，v2/v3）。
- Android 14 x86_64 模拟器 + 真实 `libbox 1.14.10` 实测（含二次视觉复验）：设置页新雕塑感头像、账号登录/注册一体分组表单、二级页自动收起底栏、深浅色与 OLED 纯黑对比、规则详情蓝色「检查数据更新」、首页无中点副标题与实时 VPN 运行（0 崩溃、0 内核报错）。
- 本机候选包（`.local/candidates/`，均通过 `apksigner` v2+v3 与 `aapt2` `versionCode=33` 单架构校验，可直接覆盖安装并一次验收 `v1.7.0 + v1.8.0` 全部改动）：
  - `Wisp-1.8.0-55728e3-arm64-v8a.apk`（`bdfe2381...`）
  - `Wisp-1.8.0-55728e3-armeabi-v7a.apk`（`83834820...`）
  - `Wisp-1.8.0-55728e3-x86_64.apk`（`934663ec...`）
- 待真机实网联合验收（`v1.7.0 + v1.8.0`）：覆盖安装升级、附加节点换绑与防泄漏断开、改后验证条与一键断开旧长连接、主动更新流程、新设置/账号页深浅色手感及规则详情「检查数据更新」。验收通过后再统一合入 `main` 并打 Tag 发布。

偏好：专业克制、对齐 Surge 6 与大厂原生质感并保持 Wisp 原创、无多余绿色/紫色/说教文案与标点；新功能先沟通再开发。本文滚动替换，不追加历史。
