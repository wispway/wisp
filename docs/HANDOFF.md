# Wisp｜当前交接

多端个人代理客户端：Android（`:app`，Kotlin + Compose + libbox 1.14.10）、Windows 桌面端（`:desktop`，Compose Multiplatform Desktop + `sing-box 1.14.10`）、共享核心（`:core`，纯 JVM）与自建云同步及管理服务端（`server/`，Go + PostgreSQL 16 + 单容器内嵌 Web 管理后台 + Docker Compose）。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与 [cloud-sync-api.md](api/cloud-sync-api.md)。

- 当前基线：`main`（`c745077`，已合并并推送 `v2.3.0` 内置 Web 管理后台与 Fluid-Horizon 桌面端）。待验收封版分支 `feat/v2.4.0-vault-and-polish` 已完成全部 v2.4.0 功能、最终打磨及两轮 `gpt-6.3-astra` 流式高强度独立审计加固（`1ddef32`、`eeaadb3`）。
- 桌面端 v2.4.0 交付（`:desktop`）：
  - 视觉与交互：Google / GitHub / OpenAI / YouTube 全部替换为官方 24×24 精确 SVG 路径（已渲染核验）；分段控件升级弹簧滑动指示条；强调色折叠为单行展开色卡；左上角配置栏改为 `+` 快速导入 + 下拉底部 `管理配置 ›`；设置齿轮新增新版本小红点与悬浮提示；关于页升级为品牌卡 + 项目与资源 + 运行环境结构；全局 Toast 紧凑化并补齐 4 级语义与自然用户文案。
  - 桌面端专属增强：活动页连接详情支持一键 `进程直连` / `进程代理`（统一 Windows 进程校验，直接编译为 `process_name`）；设置常规页新增一键复制终端代理命令（PowerShell / CMD / Bash，含 CMD 引号防尾部空格处理）；新增标准 Windows 安装包 `Wisp-2.4.0.msi`（支持目录选择、开始菜单与桌面快捷方式）。
- 全端零知识加密配置库（`:core` + `:desktop` + `:app`）：共享 `VaultPayload` + `VaultMergeEngine`（跨端规范化订阅 URL 去重与 LWW 合并，`CloudVaultCrypto` AES-256-GCM + PBKDF2 + AAD 客户端加密，口令不落盘、错误口令绝不覆盖远端）；Android 端同步对齐动态邀请码注册与加密配置库。
- 验证基线（JDK 21 + Go 1.26+）：Gradle `:core:test` 167 + `:desktop:test` 87 + `:app:testDebugUnitTest` 462 = **716/716 全通过**；Go `server/` `go vet` / `go test` 与 Node SPA `12/12` 全通过；最新可执行桌面成品见 `desktop/build/compose/binaries/main/app/Wisp/Wisp.exe` 与 `desktop/build/compose/binaries/main/msi/Wisp-2.4.0.msi`。
- 下一步规划：待用户验收 `feat/v2.4.0-vault-and-polish` 后合并回 `main`、重写面向用户的 `README.md` / `CHANGELOG.md` 并发布 `v2.4.0` 正式版（Android APK + Windows `.msi`/绿色版 + Docker Compose 服务端）；macOS 与 iOS 按约定后置。本文滚动替换，不追加历史。
