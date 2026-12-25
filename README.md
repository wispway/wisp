# Wisp

Wisp 是一款基于 sing-box 的 Android 代理客户端，面向日常省心稳定使用与清晰可控的个人分流。

**v1.3.0** ｜ Android 8.0+ · ARM64 · 简体中文 · 正式签名 · 开源仓库 [github.com/wispway/wisp](https://github.com/wispway/wisp)。安装包位置、校验值和验证范围见 [交接](docs/HANDOFF.md)，正式签名与迁移流程见 [发布指南](docs/RELEASE.md)。

- **网络场景自动化**：按指定 Wi-Fi、任意 Wi-Fi、移动数据或其他网络自动切换分流方案、路由模式、默认线路与场景应用例外；支持手动临时覆盖、离开网络自动恢复，以及节点改名保留与失效自动回退。
- **按应用流量统计**：连接页升级为「应用 / 连接 / 统计」三段视图，提供今日、本周、本月按应用流量排行及代理/直连双色占比，点应用即可直达分流调整；系统及息屏间隙无法归属的流量单独诚实列出，仅存本地汇总字节，不保存访问域名。
- **临时应用策略**：支持对单个应用设置 15 分钟、1 小时或本次连接的临时直连/代理，到期自动恢复原策略不污染长期规则，也支持提前结束或一键转为永久策略。
- **系统快捷操作与桌面小组件**：长按桌面图标可直接启动/断开、暂停 15 分钟/恢复、快速切换节点或触发连通性测试；同时提供小/中尺寸毛玻璃桌面小组件。
- **Surge 质感高阶仪表盘**：首页断开态配备空间擦除与蓄力充能动效启动卡及上次会话回顾，运行态突出双向竖条脉冲网络活动；代理页支持双列磁贴与策略组原位平滑展开；纯 OLED 深色与冰蓝浅色并重，本机优先不上传任何配置、凭据与流量记录。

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
