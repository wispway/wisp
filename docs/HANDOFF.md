# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.1.0`（39 / `2.1.0`，已合入、打标签、推送并发布 GitHub Release）。上一正式版为 `v2.0.1`（38）。
- v2.1.0 核心重构：底栏回归纯净 4 等分实心导航（移除底栏启停键）；新增 Wisp 原创 Hero 状态主卡（瑞士铭牌 3 行全状态等高排版：顶行唯一状态胶囊+无框延迟、中行出口 IP+国家铭牌、待机去多余副行零跳变 + 右下偏心双层有机花瓣动效底幕 + 唯一 78dp 8 瓣星云花章弹性形变启停主控 + 单会话缓存出口信息）、双贝塞尔曲线网络速率卡、三联出站模式卡；移除概览左上角重复配置胶囊并升级 Bento 配置卡（余量条+剩余天数）；代理策略组去重对齐（折叠去默认/自动角标，展开将跟随全局改为 `...` 图标并去冗余前缀）；设置「外观与布局」移除右侧跟随系统文案。
- 成品交付：`.local/candidates/Wisp-2.1.0-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.23 MB）与 `SHA256SUMS.txt` / `SHA256SUMS-2.1.0.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.1.0`。
- 验证基线（JDK 21）：`:core:test` 156 + `:app:testDebugUnitTest` 430 = 586 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。本文滚动替换，不追加历史。
