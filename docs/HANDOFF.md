# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步服务端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`5ec67e4`，含 `v2.2.4` + `server/` 云同步后端与 Android 端对齐）。开发分支 `feat/v2.3.0-desktop` 已完成 **Windows 桌面端 v5 液态玻璃质感打磨、Win10/Win11 双路径原生圆角（零黑角）、官方多分辨率图标、真实进程/出站名称解析与 `gpt-6.3-astra` 独立流式审计加固**（`ec9f604`），待用户实机验收（F01 已定为方案 A）。
- Windows 桌面端（`:desktop`）：不透明无边框窗口 + Win11 DWM 原生圆角 / Win10 `RoundRectangle2D` 物理裁剪（彻底根治透明窗口黑角）；内置多分辨率官方 `wisp.ico` 与 `wisp-256/64.png`；左上角带编辑铅笔的液态玻璃配置下拉（展开时导航栏柔和淡隐）+ 指针跟随悬停液态玻璃透镜与弹性滑动选中胶囊 + 280ms 丝滑深浅主题渐变；运行/待机 Hero 排版与平滑波形、全局右下角 Toast、批量订阅导入、Compose 原生托盘「面板/菜单」；桌面端启用 `find_process: true` 并按会话有效配置解析真实出站名与中文规则标签。
- 验证基线（JDK 21 + Go 1.26+）：`:core:test` 164 + `:desktop:test` 52 + `:app:testDebugUnitTest` 459 = **675 项全通过**；Go `server/` 全测绿灯；可运行绿色版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-desktop` 后合并回 `main` ⇒ 补齐内嵌 `wisp-server` 单容器的极简 Web 管理后台 ⇒ 独立审计后统一发布 **`v2.3.0`**（Android + Windows + Server）。本文滚动替换，不追加历史。
