# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10），`:core` 为纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **`main`** 位于 `v1.6.1`（`8c963f9`，Build 31，已发布正式 Release）。
- **`feat/v1.7.0`**（代码 `9a5e906`，版本 **1.7.0 / Build 32**）已推送至远端，**暂未合并 `main`、未打 `v1.7.0` Tag、未发 Release**，待真机动态验收与审计：
  1. **附加节点生命周期管理**：纯 `:core` `AttachedNodeLifecycle` + `AttachedMissingPolicy`（`FALLBACK_DEFAULT` / `REJECT`）+ 事务协调器 `rebindAttachedNode` / `setAttachedMissingPolicy` / `migrateAndRemoveAttachedNode`。支持随时无损「替换指向 / 重新绑定」（保持 `ext:<refId>` 与全部规则/应用/场景零改写）、单节点级「失效拒绝（防泄漏）」编译为 `action: "reject"`、反向引用展开、节点详情页跨配置引用提示、删除来源与待应用订阅更新前影响预警、只读被动延迟健康展示，以及网络场景应用例外对附加节点的支持。
  2. **改后双轨效果验证与旧连接一键断开**：域名规则支持「保存并实测该网站」；纯内存 `RoutingVerificationTracker` + `RoutingVerificationEvaluator` 在连接页顶部自动追踪改后新连接，清晰区分验证通过、改前旧长连接残留（一键断开旧连接）与实际出口不符（一键排查）。
  3. **服务端/GitHub 双源主动更新与强更可控架构**：全局唯一 `AppUpdateCoordinator` 统一协调静默主动检查（启动延迟 4s + 首次连上代理 2.5s 补查 + 24h 冷却 + 普通版本每版最多主动弹 1 次）与关于页手动检查（关于页保持 3 行极简无开关）；同时支持 GitHub Release 隐形注释 `<!-- wisp-min-version: x.y.z -->` 与未来自建管理端标准 JSON 清单 `ServerUpdateManifest` + `UpdateEndpointConfig` 主备降级，强制更新保持当前 VPN 运行以支持代理下载并提供防锁死兜底。
  4. **工程模块化瘦身**：从 `RunController` 拆出 `AttachedNodeCoordinator`、`RoutingVerificationTracker`、`AppUpdateCoordinator` 与 `AppUpdateDialog`，并合并规则热重载 3 处重复链路。

## 验证与下一步
- 102 core + 366 app = **468 项全通过（0 失败/跳过）**；`lintDebug`（0 错误）、`lintVitalRelease`、Debug 与三架构正式签名 Release 全通过；证书 `CN=Wisp Release`（`3ceafd53...88c65e6`，v2/v3）。
- Android 14 x86_64 模拟器 + 真实 `libbox 1.14.10` 实测：附加节点防泄漏开关、反向引用展开、无损替换指向弹层、来源删除影响弹窗、含防泄漏附加节点的 VPN 启动、规则页「保存并实测该网站」、连接页改后验证条（已修正边距与紧凑排版）、关于页 3 行极简及深浅色模式（0 崩溃、0 内核报错）。
- 本机候选包（`.local/candidates/`，均通过 `apksigner` v2+v3 与 `aapt2` `versionCode=32` 单架构校验）：`Wisp-1.7.0-9a5e906-arm64-v8a.apk`（`ab1bbeac...`）、`armeabi-v7a`（`5f71eb56...`）、`x86_64`（`0b55e815...`）。
- 待真机实网验收：覆盖安装升级、真实多订阅下附加节点无损换绑与防泄漏断开、改完应用分流后一键断开旧长连接，以及通过真机实测 `v1.6.1 → v1.7.0`（发版后）主动更新弹窗与代理高速下载。

偏好：专业克制、对齐 Surge 6 质感并保持 Wisp 原创、无多余绿色/紫色与开发术语；新功能先沟通再开发。本文滚动替换，不追加历史。
