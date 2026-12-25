# Wisp

Wisp 是一款基于 sing-box 的 Android 代理客户端，面向日常稳定使用与清晰可控的个人分流。

**v1.1.0** ｜ Android 8.0+ · ARM64 · 简体中文 · 正式签名。安装包位置、校验值和验证范围见 [交接](docs/HANDOFF.md)，正式签名与迁移流程见 [发布指南](docs/RELEASE.md)。

- **长连稳定与后台协调**：Wi-Fi 与蜂窝切换平滑过渡不频繁重载，锁屏与 Doze 休眠自动降频停探，退到后台仍可低开销确认真实代理流量，网络恢复与多节点故障转移协同联动。
- **异常就地排查**：健康状态下零打扰；遇到无网络、需认证 Wi-Fi、DNS 异常、节点无响应或订阅失效时，首页可直接一键排查并给出对症操作按钮。
- **实时连接与个人分流**：连接页支持暂停刷新、批量断开活动连接、按应用就地改分流与断开旧连接，以及更直白的中文规则命中说明；支持通用与单配置两层个人规则、广告拦截、独立策略备份恢复和外部远程规则集。
- **统一导入与日常控制**：支持扫码、相册识图、订阅地址、剪贴板、本地文件与系统分享导入，单节点分享链接与二维码，5 / 15 / 30 分钟定时暂停自动恢复，通知栏与快捷磁贴一键操作。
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
