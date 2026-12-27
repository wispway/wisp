# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.2.4`（44 / `2.2.4`，Android 2.x 全量体验大扫除版，已合入、打标签、推送并发布 GitHub Release）。上一正式版为 `v2.2.3`（43）。
- v2.2.4 清理内容：精简局域网共享卡与二维码弹层（提示移入二维码页，去重复 IP/复制按钮）；活动页多出口统一显示「混合」；DNS 完整日志开关与统计「清空统计」提至活动顶栏；重构「网站诊断」为结论卡 + 走向/解析/连通三行结构；统一清理分流方案、节点综合检测、订阅预处理/更新通道/拉取格式、服务/规则/策略组/链式代理/网络设置中 25+ 处多余说明；优化全局 `WispTextField` 字号与行高；全面重写 `README.md` 并推行面向用户的 Release Notes 规范。
- 成品交付：`.local/candidates/Wisp-2.2.4-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.30 MB）与 `SHA256SUMS.txt` / `SHA256SUMS-2.2.4.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.2.4`。
- 验证基线（JDK 21）：`:core:test` 158 + `:app:testDebugUnitTest` 444 = 602 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。下一步规划（已共识）：冻结 `:core` 与 `SyncPayload v2` ⇒ 极简云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台扩展）⇒ Windows 端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
