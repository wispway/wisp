# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 正式基线：`main` / `v1.10.0`（35）。待验收：`feat/v1.11.0`（36，高级路由编排），未合并、未打标签、未推送。
- 本版范围：两层 AND / OR / NOT 组合规则与 sing-box JSON 路由导入；两跳链式代理（`pc_*`，落地组最多 12 个节点）与路径展示；智能策略组四种侧重；零凭据策略备份 v3，兼容 v1/v2。
- 审计修复：拦截跨组链路循环及含直连的原生前置组；组合规则修正 IP 规则集解析、应用条件兼容和负端口；智能选路尊重服务不可达与落地偏好。HTTPS 诊断复核两跳，历史连接按事件展示出口。
- 恢复：预览与落盘共用 `PolicyState.withImport`，合并服务冲突默认保留本机。新备份按指纹恢复手动成员、来源限制和原生前置组；旧备份缺失的指纹无法补推，匹配不唯一时不猜测。
- 本轮验证（JDK 21）：`:core:test` 144 + `:app:testDebugUnitTest` 420 = 564 项全通过，无跳过；`lintDebug` 0 错误、22 条警告，`lintVitalRelease`、`assembleDebug` 通过。
- 下一步：重打签名候选包并真机验收，重点测双跳切换后旧连接、网站实测、仅恢复编排和服务冲突。`.local/candidates/` 的 v1.11.0 三架构 APK、校验清单与此前 Android 14 模拟器记录仅对应 `4004fe5`，不包含本轮修复。本文滚动替换，不追加历史。
