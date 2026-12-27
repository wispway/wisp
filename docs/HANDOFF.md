# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步及管理服务端（`server/`，Go + PostgreSQL 16 + 单容器内嵌 Web 管理后台 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`bcd71d5`，已合并经审计的云同步后端 + Android 对齐 + Windows 桌面端）。当前待验收分支 `feat/v2.3.0-admin-polish` 已完成 **单容器内置 Web 管理后台**、**桌面端上传/下载区对齐 Android 双独立 `SpeedSparkTile`**（`8cb7295`）及 **`gpt-6.3-astra` 独立流式审计加固**（`0d348f2`），待用户最终验收后合并并统一发布 **`v2.3.0`**。
- 内置 Web 管理后台（`server/internal/web/`）：零外部 CDN 与前端构建依赖，通过 Go `embed.FS` 直接内嵌于 `wisp-server` 单容器（`/` 自动跳转 `/admin/`），严格 CSP 防 XSS；覆盖管理员登录与单飞续期、系统概览、批量邀请码生成/复制/撤销、用户搜索/停用/角色/密码重置/设备下线、多平台客户端与策略数据包发布、审计日志、浅深色切换与全局右下角 Toast。
- 桌面端速率区对齐（`:desktop`）：概览 Hero 右侧采用与 Android 一致的双独立 `DesktopSpeedSparkTile` + 贴底渐变 `DesktopSmoothSparkline`（暖琥珀上传 + 钴蓝下载，各自独立纵轴与预热骨架屏，断流自动重连并清零陈旧速率）。
- 验证基线（JDK 21 + Go 1.26+）：Go `server/` `go vet` / `go test` / Linux AMD64 静态构建全绿（含 9 项 Node SPA 回归测试）；Kotlin `:core:test` 164 + `:desktop:test` 55 + `:app:testDebugUnitTest` 459 = **678 项全通过**；可运行桌面版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-admin-polish` 后合并回 `main` ⇒ 更新 `CHANGELOG.md` / `README.md` 并统一打 tag 发布 **`v2.3.0`**（Android APK + Windows 安装包/绿色版 + Docker Compose 服务端含内置管理后台）。本文滚动替换，不追加历史。
