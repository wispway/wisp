# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步服务端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`5ec67e4`，已含 `v2.2.4` + `server/` 云同步后端与 Android 端对齐）。当前开发分支 `feat/v2.3.0-desktop` 已完成 **Windows 桌面端** 实现（`7587b9c`）及 **`gpt-6.3-astra` 独立流式审计加固**（`fcb97fc`），待用户验收。
- Windows 桌面端（`:desktop`）：采用锁定的 v3 瑞士排版 + 1px 发丝线通栏架构（概览左上 Wisp 8 瓣花瓣启停主轴 + 实时贝塞尔速率曲线 + 三列无框控制/连通性/用量 + 底部活跃连接；代理单层节点网格与右侧详情栏；分流 4 类规则含 Windows 进程名 `process_name`；活动全高无缝表与三点路由链路；左下角单外框账号 + 裸设置齿轮；支持系统托盘与单实例锁）。运行时复用 `:core` 编译器、托管 `sing-box 1.14.10`、WinINet 系统代理安全备份/恢复与 `DesktopCloudService` 跨端云同步。
- 验证基线（JDK 21 + Go 1.26+）：`:core:test` 163 + `:desktop:test` 19（含真实 `sing-box.exe 1.14.10` 校验/启停与 PowerShell/系统代理回归）+ `:app:testDebugUnitTest` 459 = **641 项全通过**，`lintVitalRelease` 0 错误；Go `server/` 全测绿灯；可运行桌面包见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-desktop` 并拍板系统代理外部变更策略（F01）后，合并回 `main` ⇒ 补齐内嵌 `wisp-server` 单容器的极简 Web 管理后台 ⇒ 统一封版发布 **`v2.3.0`**（Android + Windows + Server）。本文滚动替换，不追加历史。
