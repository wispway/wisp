# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.2.2`（42 / `2.2.2`，已合入、打标签、推送并发布 GitHub Release，Android 2.x 最终稳定基线）。上一正式版为 `v2.2.1`（41）。
- v2.2.2 收口内容：概览 2×2 Bento 四卡通过统一 `WispBentoMetricCard`（108dp 三轨模板）像素对齐，「连通性测试」保留「一键测速」并去冗余提示；「节点综合检测」删注释、换专属 `WispIcons.Radar` 图标并新增无百分比低饱和浅雾推进进度条与 Tier-2 柔和细轨；清理节点详情冗余「节点选择（默认）」条目；「设置 → 网络与控制」改为对齐「网络与运行」的独立全屏子页并去悬浮「全部应用」；全 UI 去「默认代理 · 」中点套娃，直接显示实际出口组名（如「节点选择」）。
- 成品交付：`.local/candidates/Wisp-2.2.2-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.30 MB）与 `SHA256SUMS.txt` / `SHA256SUMS-2.2.2.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.2.2`。
- 验证基线（JDK 21）：`:core:test` 158 + `:app:testDebugUnitTest` 443 = 601 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。下一步规划（已共识）：冻结 `:core` 与 `SyncPayload v2` ⇒ 极简云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台扩展）⇒ Windows 端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
