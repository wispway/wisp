# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.0.1`（38 / `2.0.1`，已发布 GitHub Release）；当前开发分支：`feat/v2.1.0`（39 / `2.1.0`，待用户确认概览 UI 预览图后验收合入）。
- feat/v2.1.0 改动：底栏回归纯净 4 等分实心导航（移除底栏启停键）；新增 Wisp 原创 Hero 状态主卡（双层有机花瓣动效光幕 + 唯一 78dp 8 瓣星云花章弹性形变启停主控 + 微缩花章国家码与单会话缓存出口信息）、双贝塞尔曲线网络速率卡、三联出站模式卡；移除概览左上角重复配置胶囊并强化 Bento 配置卡片（余量条+剩余天数）；代理策略组去重对齐（折叠去默认/自动角标，展开将跟随全局改为 `...` 图标并去冗余前缀）；设置「外观与布局」移除右侧跟随系统文案。
- 验证基线（JDK 21，feat/v2.1.0）：`:core:test` 156 + `:app:testDebugUnitTest` 430 = 586 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，Debug APK 编译通过。本文滚动替换，不追加历史。
