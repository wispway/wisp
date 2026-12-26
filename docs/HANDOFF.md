# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.0.1`（38 / `2.0.1`，已合入、打标签、推送并发布 GitHub Release）。上一正式版为 `v2.0.0`（37）。
- v2.0.1 核心修复：贴底全宽实心导航栏（零内容穿透）+ 底栏右侧唯一启停键（零卡片遮挡）；首页待机/实时统一网络活动主卡；修复「活动」页卡片边距、分段滚动隔离、日志按需订阅与列表 Key 稳定性；代理页测速入口收归右上角统一测速；清理设置/二维码等全应用多余注释并将「关于」图标换为圆圈 `i`。
- 成品交付：`.local/candidates/Wisp-2.0.1-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.23 MB）与 `SHA256SUMS-2.0.1.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.0.1`。
- 验证基线（JDK 21）：`:core:test` 156 + `:app:testDebugUnitTest` 427 = 583 项全通过，`lintDebug` 0 错误 / 22 警告，`lintVitalRelease`、R8 压缩与三架构签名构建通过。本文滚动替换，不追加历史。
