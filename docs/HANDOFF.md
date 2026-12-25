# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose。先看 `git status -sb` 和 `git log -3 --oneline`；下文是交接时的快照，以工作区和用户最新反馈为准。

## 当前落点
- 1.3.0（24），`feat/v1.3.0`，基线 `main@18e9f6a`，功能 `4946055`，审计修复 `e26448b`。修复已本地提交，未推送、合并或打标签，待用户真机验收。
- 本版：首页滑动启动、网络场景、按应用统计、临时应用策略、四个桌面快捷操作。全量连通性测试一处，点击延迟单独测试当前节点。
- 修复：启动和重载统一应用场景；手动覆盖不改默认，离网恢复；修正流量重计、清空回填、快捷操作冷启动和暂停时拉起主界面等问题。
- 正式包（本机，不入库）：`.local/candidates/Wisp-1.3.0-e26448b-arm64-v8a.apk`，Android 8+ / ARM64，v2 + v3，证书与前版记录一致。
- APK SHA-256：`4b595f0ad80494e4806a443772518b332025708981bc545d70a4bf2a73e9e7a3`。

## 证据与缺口
- 90 core + 318 app 全通过，零跳过；Debug / Release 构建和 Lint 通过（Debug 22 条警告）。Android 14 模拟器验证了场景启停、手动覆盖和恢复、Wi-Fi 断开重连、冷启动选节点、桌面暂停和恢复。
- 模拟器用示例配置，未验证公网代理可用性、真实指定 Wi-Fi 与蜂窝切换、实际按应用流量精度或 ARM64 覆盖安装。用户只有单节点订阅，其他组合优先用本地样例覆盖。

## 按需定位
- `app`：`feature` 页面；`service/RunController.kt` 串联连接事务，`service/network/SessionRouting.kt` 管场景与临时覆盖，`data/AppUsageStats.kt` 管归集。`core`：分流和配置编译。回归入口 `V130AutomationStatsAndShortcutsTest`。
- 构建看 [README](../README.md)，签名看 [RELEASE](RELEASE.md)。其余文档仅按问题查相关章节，历史版本看 Git。本页滚动替换，不追加迭代流水账。
- 偏好：稳定实用、少解释少开关、沿用现有视觉，不为优化而重构。先沟通再开发，区分自动化、模拟器和真机结论。
