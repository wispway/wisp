# Wisp

Wisp 是一款基于 sing-box 的 Android 代理客户端，面向日常稳定使用与清晰可控的个人分流。

**v1.2.0** ｜ Android 8.0+ · ARM64 · 简体中文 · 正式签名 · 开源仓库 [github.com/wispway/wisp](https://github.com/wispway/wisp)。安装包位置、校验值和验证范围见 [交接](docs/HANDOFF.md)，正式签名与迁移流程见 [发布指南](docs/RELEASE.md)。

- **应用专项排查**：选择任意应用在内存中短时观察实时流量，按目标自动汇总代理与直连分布及命中原因，支持就地调整分流、断开旧连接并实时对比调整前后出口，关闭即清空记录不留历史。
- **Android 桌面小组件**：提供小尺寸（开关与状态）和中尺寸（节点、状态、实时速率与快捷模式/暂停操作）两款毛玻璃桌面组件，自动适配深浅色模式。
- **订阅与节点体验**：订阅更新节点改名且参数唯一一致时自动保留当前选择、收藏、置顶与故障转移偏好；当前节点真正下线时在首页给出明确提示与一键改选入口；单节点配置保持极简。
- **高阶仪表盘与视觉体验**：首页采用模块化 Bento 布局，断开态提供滑动/轻触启动与上次会话回顾，连接态收起至顶部液态玻璃状态胶囊并展示双向竖条脉冲网络活动；策略组支持双列网格原位展开；纯 OLED 深色与冰蓝浅色并重。
- **长连稳定与日常控制**：Wi-Fi 与蜂窝切网平滑过渡，锁屏/Doze 自动节流，异常就地排查，统一导入与分享，5 / 15 / 30 分钟定时暂停自动恢复，本机优先不上传配置、凭据与流量记录。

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
