# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 发布基线：`main` / `v2.2.0`（40 / `2.2.0`，已合入、打标签、推送并发布 GitHub Release，Android 旗舰稳态收官版）。上一正式版为 `v2.1.0`（39）。
- v2.2.0 核心内容：归一化出口 ISP（剥离 `AS\d+` 前缀）；分流「自定义」重命名与按分组/单项编辑显示；清理专项排查多余内存注释；单订阅更新通道（自动/仅经由代理/仅直连）、自定义 UA、过滤信息节点/正则排除/批量重命名；概览卡片编排排序 + 常用服务探活卡 + 局域网共享与扫码二维码卡；活动页新增 DNS 解析洞察分段与连接一键永久规则；桌面小组件 2.0（含订阅余量条）。
- 成品交付：`.local/candidates/Wisp-2.2.0-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.26 MB）与 `SHA256SUMS.txt` / `SHA256SUMS-2.2.0.txt` 均通过正式 v2/v3 证书 `apksigner` 校验并已上传 GitHub Release `v2.2.0`。
- 验证基线（JDK 21）：`:core:test` 158 + `:app:testDebugUnitTest` 436 = 594 项全通过，`lintDebug` / `lintVitalRelease` 0 错误，R8 压缩与三架构签名构建通过。下一步规划（已共识）：冻结核心 Schema ⇒ 极简云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台扩展）⇒ Windows 端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
