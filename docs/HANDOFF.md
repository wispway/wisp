# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 正式基线：`main` / `v1.11.0`（36，已合并、打标签并推送，含组合规则、两跳链式代理、智能选路侧重、策略备份 v3 与终轮审计修复）。
- 成品交付：`.local/candidates/Wisp-1.11.0-{arm64-v8a,armeabi-v7a,x86_64}.apk` 与 `SHA256SUMS-1.11.0.txt` 均基于终轮修复提交以正式 v2/v3 证书重签并通过 `apksigner` 校验。
- 验证基线（JDK 21）：`:core:test` 146 + `:app:testDebugUnitTest` 421 = 567 项全通过，`lintDebug` 0 错误，`lintVitalRelease` 与多架构签名 `assembleRelease` 通过。
- 下一步：基于 `v1.11.0` 基线开启 `feat/v2.0.0` 大重构（4-Tab + 右上角设置齿轮、Surge 6 + FlClash 融合交互与视觉重构、协议与 TUN/DNS 引擎升级、云同步接口对齐与 R8 瘦身）。本文滚动替换，不追加历史。
