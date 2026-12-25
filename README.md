# Wisp

Wisp 是一款个人自用的 Android 代理客户端，基于 sing-box。导入自己的节点或订阅后，可一键测试所有来源、切换节点、按应用分流，并从连接页调整策略、核对新请求的实际出口。

**v0.9.0 · 构建 16** ｜ Android 8.0+ · ARM64 · 简体中文。已完成本地审计修复，待真机验收。安装包位置、校验值和验证范围见 [交接](docs/HANDOFF.md)。

- 支持 Clash 订阅、分享链接和 Wisp JSON，更新失败保留可用配置。
- 全局路由可选规则、全局或直连。个人规则和应用分流可设为通用，也可只对当前配置生效。支持规则自检、临时例外和可选广告过滤。
- 换机时可在「设置 → 个人策略迁移」单独导出分流与广告拦截设置，在新设备预览后合并或替换。
- 不提供节点或账号服务，不接入遥测。真实配置、订阅地址和签名文件不入库。

## 开发入口

从 [交接](docs/HANDOFF.md) 开始。本版个人策略迁移的需求和验收见 [PRD §3.11](docs/PRD.md) 和 [契约 §16](docs/CONTRACT.md)，按需查 [工程约定](docs/ARCH.md) 和 [决策记录](docs/DECISIONS.md)。`app/` 是 Android 应用，`core/` 负责配置、规则和编译。

## 构建与安装

要求：JDK 21、Android SDK（compileSdk/targetSdk 35）、Gradle Wrapper（仓库自带）。验收包仅打包 `arm64-v8a`。

```bash
# 1. 获取并校验固定版本的第三方预编译 AAR（sing-box/libbox 1.14.10，来源见 CONTRACT §5）
bash scripts/fetch-libbox.sh

# 2. 测试、检查并打包（release 使用测试签名，尚未正式发布）
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease

# 3. 可直接在 ARM64 手机上打开 APK 覆盖安装，或用 ADB 安装
adb install -r app/build/outputs/apk/release/app-release.apk
```

Windows PowerShell 用 `.\gradlew.bat` 代替 `./gradlew`。CI 执行相同的单测和 lint，打包 `:app:assembleDebug`。x86_64 模拟器用 `./gradlew -PwispEmulator :app:assembleDebug`，该参数不改变 release 的 ABI。候选包为 Android Debug 证书 v2 测试签名；当前候选包与校验值见 [交接](docs/HANDOFF.md)。

## 许可

[GPL-3.0](LICENSE)。分发安装包时提供对应版本的完整源码、依赖版本和构建说明。
