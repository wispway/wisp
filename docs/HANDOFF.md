# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步服务端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`5ec67e4`，含 `v2.2.4` + `server/` 云同步后端与 Android 端对齐）。开发分支 `feat/v2.3.0-desktop` 已完成 **Windows 桌面端 v4 质感升级、外框黑边消除、WinINet 系统代理修复、全局右下角 Toast、批量订阅导入与 Compose 托盘面板/菜单**，并完成三轮 **`gpt-6.3-astra` 独立流式审计加固**（`fcb97fc` / `dfe64a9` / `c0651ff`），待用户实机验收（F01 已定为方案 A）。
- Windows 桌面端（`:desktop`）：无边框圆角窗口（零透明黑边）+ 一体化自定义顶栏 + 内嵌浮动画布 + 1 层柔和材质面 + Windows 原生现代字体；全局右下角带进度条 Toast 统一承接所有反馈；配置管理支持订阅链接/批量订阅/粘贴内容并自动关闭；设置支持切换 **托盘样式（面板 / 菜单）**，均由 Compose 原生渲染并支持浅/深色自适应。运行时托管 `sing-box 1.14.10`、`New-ItemProperty` WinINet 代理与 `DesktopCloudService`。
- 验证基线（JDK 21 + Go 1.26+）：`:core:test` 163 + `:desktop:test` 44 + `:app:testDebugUnitTest` 459 = **666 项全通过**；Go `server/` 全测绿灯；可运行绿色版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-desktop` 后合并回 `main` ⇒ 补齐内嵌 `wisp-server` 单容器的极简 Web 管理后台 ⇒ 独立审计后统一发布 **`v2.3.0`**（Android + Windows + Server）。本文滚动替换，不追加历史。
