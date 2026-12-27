# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步服务端（`server/`，Go + PostgreSQL 16 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`5ec67e4`，含 `v2.2.4` + `server/` 云同步后端与 Android 端对齐）。开发分支 `feat/v2.3.0-desktop` 已完成 **Windows 桌面端 v4 视觉质感重构**（`7ce7fdc`）及 **`gpt-6.3-astra` 第二轮独立流式审计加固**（`dfe64a9`），待用户实机验收（F01 已定为方案 A：退出必恢复原始系统代理快照）。
- Windows 桌面端（`:desktop`）：采用锁定的 **v4 圆润外壳 + 内嵌浮动画布**（无边框圆角窗口 + 一体化自定义顶栏、去 90% 纵横分割线改 1 层柔和材质面、macOS 滑动分段器、Windows 原生现代字体 `msyh`/`CascadiaMono`、左下角未登录仅显示“未登录”/已登录仅显示用户名 + 裸设置齿轮、去除发行版服务器地址输入改由编译/环境内置、Swing 纯 Unicode 系统托盘菜单彻底杜绝中文乱码）。运行时复用 `:core` 编译器、托管 `sing-box 1.14.10`、WinINet 系统代理备份/恢复与 `DesktopCloudService`。
- 验证基线（JDK 21 + Go 1.26+）：`:core:test` 163 + `:desktop:test` 30（含真实 `sing-box.exe 1.14.10`、窗口/托盘生命周期、云端端点绑定与系统代理回归）+ `:app:testDebugUnitTest` 459 = **652 项全通过**；Go `server/` 全测绿灯；可运行绿色版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-desktop` 后合并回 `main` ⇒ 补齐内嵌 `wisp-server` 单容器的极简 Web 管理后台 ⇒ 独立审计后统一发布 **`v2.3.0`**（Android + Windows + Server）。本文滚动替换，不追加历史。
