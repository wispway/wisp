# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 本地 `main` 已快进合入 `feat/v1.9.0`（1.9.0，Build 34），修复已验收。尚未推送、打 Tag 或发布；上一发布版 `v1.8.0` 为 `e2b3b1e`。
- 订阅支持格式协商、元数据、占位节点分离和失败保留旧配置；HTTP(S) 节点与订阅分开识别。sing-box JSON 仅支持部分路由，无法保留的匹配条件直接报字段错误。
- 会使跨配置附加节点失效的更新只暂存，刷新与重连均不代替确认。精确域名与后缀分开验证，纯规则调序计入变更。
- 多节点异常切换由网络恢复等事件触发，不是常驻轮询。手动与跟随全局分开存储，连续失败两次并验证备用后才切换，内核确认后冷却 90 秒。Wi-Fi 规则周检成功才计时，失败退避；账号服务未配置且未登录时隐藏入口。
- JDK 21：`:core:test` 120 + `:app:testDebugUnitTest` 396 = **516 全通过**；`lintDebug` 0 错误 / 22 警告，`lintVitalRelease` 通过。`:app:assembleRelease -PwispAbiSplits` 三架构正式签名 v2/v3 已核验。
- Android 14 x86_64 模拟器：正式包从 1.8 覆盖升级保留配置；本地订阅移除被引用节点，重复刷新及冷启动仍待确认，确认后应用。另验 HTTPS / SOCKS5 导入、端口条件拒绝、Wi-Fi 七天调度。真机弱网切换待验。
- 修复包与 SHA-256：`.local/candidates/1.9.0-audit-fixed-20261226-131326/`。上层同版本 APK 是修复前候选，勿混用。

下一版方向待定：优先讨论用户能新增哪些用法，不把回滚、诊断等维护工作当版本主题。保持原生、克制，本文滚动替换，不追加历史。
