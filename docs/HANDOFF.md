# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.2.1`（41 / `2.2.1`，已合入、打标签、推送并发布 GitHub Release）。上一正式版为 `v2.2.0`（40）。
- v2.2.1 核心打磨：未连接自动隐藏「网络速率」卡片并在连接后弹性渐现（含首帧采样浅呼吸占位，零待机动画开销）；新增 6 点 `⋮⋮` 拖动排序手柄与 `WispDraggableReorderPanel`，替换首页卡片编排上下箭头并支持分流服务分组拖动排序（`serviceCategoryOrder` 持久化）；分流顶栏仅留诊断搜索，「全部 / 自定义 / 已钉选」行最右侧新增「筛选」（路由方向 + 分组快筛）与「编辑」（排序 + 显示开关）；精简「连通性」Bento 卡为三行对称布局（右上角刷新图标 + 最快延迟单行，去除「查看明细 / 重测」）；首页卡片编排提至顶栏常驻入口并支持长按卡片直达，临时暂停收纳至 Hero 状态胶囊 / 长按停止花章。
- 成品交付：`.local/candidates/Wisp-2.2.1-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.29 MB）与 `SHA256SUMS.txt` / `SHA256SUMS-2.2.1.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.2.1`。
- 验证基线（JDK 21）：`:core:test` 158 + `:app:testDebugUnitTest` 440 = 598 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。下一步规划（已共识）：冻结核心 Schema ⇒ 极简云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台扩展）⇒ Windows 端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
