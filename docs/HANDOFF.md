# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.2.3`（43 / `2.2.3`，Android 2.x 正式封版稳定基线，已合入、打标签、推送并发布 GitHub Release）。上一正式版为 `v2.2.2`（42）。
- v2.2.3 封版内容：设置主分组顺次理顺为「网络与控制 → 网络与运行 → 网络场景」，合并延续 `v2.2.0`–`v2.2.2` 全量体验基线（2×2 瑞士三轨对齐 Bento、未连接隐藏网络速率并弹性渐现、6 点拖动排序、分流筛选/编辑分离、节点综合检测柔和推进进度条与专属雷达图标、独立网络与控制子页、全 UI 去中点套娃短语）。
- 成品交付：`.local/candidates/Wisp-2.2.3-{arm64-v8a,armeabi-v7a,x86_64}.apk` 与 `SHA256SUMS.txt` / `SHA256SUMS-2.2.3.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.2.3`。
- 验证基线（JDK 21）：`:core:test` 158 + `:app:testDebugUnitTest` 443 = 601 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。下一步规划（已共识，Android 封版后启动）：冻结 `:core` 与 `SyncPayload v2` ⇒ 极简云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台扩展）⇒ Windows 端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
