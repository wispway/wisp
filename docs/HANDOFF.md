# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步及管理服务端（`server/`，Go + PostgreSQL 16 + 单容器内嵌 Web 管理后台 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`bcd71d5`）。待验收分支 `feat/v2.3.0-admin-polish` 已完成 **单容器内置 Web 管理后台（含动态注册策略开关）**、**桌面端 v5 Fluid-Horizon Hero 与冷珠光微雾画布/纯白浮起卡片全站重构**、**托盘左/右键职责分离**、**丝滑登录注册弹窗与动态邀请码策略**、**Windows 原生 `.exe` 应用图标提取**，并已完成两轮 `gpt-6.3-astra` 流式高强度独立审计加固（`0d348f2`、`b878b52`）。
- 动态注册策略（`server/` + Web Admin + `:desktop`）：迁移 `0002_server_settings.sql` 持久化 `require_invite`，暴露公开 `GET /v1/auth/config` 与管理端 `GET/PATCH /admin/settings`（写入事务内重检防竞态）；Web 管理后台邀请码页提供实时开关；桌面端注册表单按「用户名 → 密码 → 邮箱 → 邀请码」排列并自动联动必填/选填状态。
- 桌面端 v5 打磨（`:desktop`）：Hero 取消内嵌白盒改为左深右浅有机 S 曲线交接 + 无框底边流动双速率曲线，精简状态文案去多余 `·`；全站升级为微雾画布 + 浮起卡片 + 紧凑控制带 + 2×2 连通性微格（校准跨海 HTTPS 延迟色阶）+ 策略组快览；最近连接与活动页异步提取并合并缓存 Windows `.exe` 图标（回退克制中性首字母徽章）；托盘左键仅唤起主窗、右键打开托盘面板/菜单。
- 验证基线（JDK 21 + Go 1.26+）：Go `go vet` / `go test -count=1 ./...` / Linux AMD64 静态构建全绿；Node SPA 12/12 全通过；Kotlin `:core:test` 164 + `:desktop:test` 67 全通过；最新可执行桌面版见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe`。
- 下一步规划：待用户验收 `feat/v2.3.0-admin-polish` 后合并回 `main` ⇒ 统一发布 **`v2.3.0`**（Android APK + Windows 安装包/便携版 + Docker Compose 服务端）；下一版本优先规划（macOS/iOS 后置）：Android 端同步对接动态注册策略 + E2EE 订阅/节点保险库加密同步（端到端加密同步订阅）、Windows 开机自启与自动更新器、桌面端与移动端体验细化。本文滚动替换，不追加历史。
