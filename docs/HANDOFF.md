# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10）。先看 `git status -sb`、`git log -3 --oneline`，按需读代码与 [CHANGELOG](../CHANGELOG.md)。

## 当前落点
- `feat/v1.5.0`，基线 `main@9fccfab`，功能 `dfe0ce6`，HEAD `2024460`。本地审计修复为 **1.5.0（28）**，尚未提交、合并、打 Tag 或发布。保留 build 27 原包。
- 订阅换 ID：预览、规则查询、场景、首次编译及回退使用同一份候选映射；更新成功后才迁移持久化数据。入口 `SettingsResolver`、`SessionRouting`、`RunController`、`ProfileRepository`。
- 网站诊断：离线代理不查系统 DNS，Fake-IP 不探测，Host 映射实际用于连接且保留域名校验；切换输入/会话丢弃失效结果，单站失败不扣节点质量。入口 `SiteDiagnostics`、`SiteDiagnosisSheet`、`NodeProbe`。

## 验证与待办
- 90 core + 347 app 全通过（0 跳过）；Debug / 正式签名 Release、`lintVitalRelease`、`lintDebug`（0 错误，22 警告）。回归重点：`V150TrustAndDiagnosticsTest`、`ProfileRepositoryMaintenanceTest`、`NodeProbeTest`。
- Android 14 x86_64 模拟器：场景预览、离线代理、Host 提示、Fake-IP 和切换输入；VPN 下 `example.com` 测试节点超时 → 改直连 → 自动复测 HTTPS 200。换 ID 同时下线的历史质量回退仅自动化验证。
- 本机候选 `.local/candidates/Wisp-1.5.0-build28-arm64-v8a.apk` 及同名 `.sha256`，v2/v3 签名与 build 27 证书一致。待 ARM64 真机验收覆盖安装、真实代理成功/403、多订阅更新、滑块手感与震动。
- 发布须另行确认。应用按版本名检查更新，线上验收用 1.4.0 → 1.5.0，build 27 → 28 需手动安装。v1.6 待讨论：跨配置附加节点为主，复用近期连接做诊断与改后验证，DNS 仅展示有来源的观测；跨端先锁定策略格式兼容样例。

偏好：专业克制、无紫色、少解释少开关；新功能先沟通再开发。本文滚动替换，不追加历史。
