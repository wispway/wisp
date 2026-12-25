# Wisp

Wisp 是一款基于 sing-box 的 Android 代理客户端，面向日常稳定使用与清晰可控的个人分流。

**v1.0.0** ｜ Android 8.0+ · ARM64 · 简体中文 · 正式签名。安装包位置、校验值和验证范围见 [交接](docs/HANDOFF.md)，正式签名与迁移流程见 [发布指南](docs/RELEASE.md)。

- **统一导入与分享**：支持扫码、相册识图、订阅地址、剪贴板、本地文件与 Android 系统分享，自动识别配置与个人策略备份，重复导入自动提醒，支持单节点生成二维码与复制分享链接。
- **连接与日常控制**：支持 5 / 15 / 30 分钟临时暂停并自动恢复，通知栏与快捷磁贴可一键切模式、暂停或断开，探测站无响应时不直接判定节点失效。
- **连通性测试**：首页一次测全部订阅和节点，已连接时点「延迟」只测当前节点。
- **个人分流与外部规则集**：支持通用与单配置两层个人规则、按应用查看与就地改分流、广告拦截、个人策略独立备份恢复，以及可按需添加的外部远程规则集（支持 `.srs` 与 Clash 规则，失败保留旧缓存）。
- **隐私与本机优先**：不内置任何节点或账号，不上传配置、凭据或使用记录。

## 文档

- [交接与验收记录](docs/HANDOFF.md)
- [正式发布与签名指南](docs/RELEASE.md)
- [需求文档](docs/PRD.md) · [验收契约](docs/CONTRACT.md) · [工程约定](docs/ARCH.md) · [决策记录](docs/DECISIONS.md)

## 构建与安装

要求 JDK 21、Android SDK（compileSdk / targetSdk 35）与仓库自带 Gradle Wrapper。

```bash
# 1. 获取并校验固定版本 libbox.aar（sing-box 1.14.10）
bash scripts/fetch-libbox.sh

# 2. 单测、静态检查与正式签名打包（需已配置 keystore.properties 或 WISP_* 环境变量）
./gradlew -PwispRequireReleaseSigning :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```

Windows PowerShell 用 `.\gradlew.bat` 代替 `./gradlew`。未配置正式签名时去掉 `-PwispRequireReleaseSigning` 即可使用本地测试签名构建。x86_64 模拟器调试使用 `-PwispEmulator :app:assembleDebug`（不影响 release 仅保留 `arm64-v8a`）。

## 许可

[GPL-3.0](LICENSE)。分发安装包时同步提供对应版本源码、依赖版本与构建说明。
