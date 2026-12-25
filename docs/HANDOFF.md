# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10），`:core` 为纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- **`v1.6.0`（Build 30）** 已完成审计修复、合并至 `main`、打标注 Tag `v1.6.0` 并发布 GitHub Release（附 `arm64-v8a`、`armeabi-v7a`、`x86_64` 三架构正式签名 APK 及同名 `.sha256`）。
- v1.6.0 支持跨配置附加节点（`ext:<refId>` 引用，不合并来源规则/DNS/凭据）、近期结束连接与网站诊断闭环、三架构分包与按本机 ABI 自动匹配的云更新、v2 跨端策略备份及 `RunController`/`ConnectionsLogsScreen` 模块化拆分。
- 本轮审计修复：规则检查/批量修复误改有效附加节点、策略恢复丢挂载或跨端清应用分流、热切换出口与失效提示不同步、近期列表截断、云更新架构误选及来源同步失败回退保护。

## 验证与下一步
- 98 core + 359 app = **457 项通过**（0 失败/跳过）；`lintDebug`（0 错误）、`lintVitalRelease`、Debug 与三架构正式签名 Release 全通过；证书 `CN=Wisp Release`（`3ceafd53...88c65e6`，v2/v3）。
- Android 14 x86_64 模拟器实测 29 → 30 覆盖安装、附加节点热联动、来源改名与删除回退。待真机验证 `v1.5.0 → v1.6.0` 线上自动检查更新闭环与实网转发。
- 已确认的 **v1.7.0** 方向（待 `1.5.0 → 1.6.0` 真机云更新验收通过后启动）：附加节点随时无损换绑 + 单节点级失效拒绝模式 + 克制的影响预览/反向引用 + 改后双轨验证与旧连接一键断开 + `RunController` 持续瘦身（拆出健康探测与附加节点协调器）。

偏好：专业克制、对齐 Surge 6 质感并保持 Wisp 原创、无多余绿色/紫色与开发术语；新功能先沟通再开发。本文滚动替换，不追加历史。
