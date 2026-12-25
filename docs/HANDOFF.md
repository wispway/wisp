# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + sing-box（libbox 1.14.10）。接手先看 `git status -sb`、`git log -3 --oneline` 和相关代码，其余文档按需读取。本页滚动替换。

## 当前落点
- `feat/v1.4.0`，HEAD `da126bd`（功能 `bad9dac`）。1.4.0（26）审计修复在本地工作树，未提交、未推送或发布。正式包仅 ARM64 / Android 8+，构建与签名见 [RELEASE](RELEASE.md)。
- 本地候选：`.local/candidates/Wisp-1.4.0-build26-arm64-v8a.apk`，v2/v3 签名验证通过，证书 `3ceafd53…88c65e6`。APK SHA-256：`3507ba2f5edf82434bb825f34407b6b1128f87521a5cb5cbef1f3551447655b8`。
- 出口查询走运行内核的默认代理节点，不回退本机直连；切换连接或节点后需手动重查。修复滑动启动、隐藏未测得节点和 DNS 预设展示。
- `SessionRouting` 统一场景共享与重载，保留全局默认；LAN / DNS / Host 连接中重载成功才保存。端口与 Host 编辑、编译共用校验。GitHub 更新校验所选 APK 的 SHA-256、包名、版本、递增构建号和签名。

## 验证与下一步
- 90 core + 333 app 测试全通过，无跳过；Debug / 正式签名 Release 构建、`lintDebug`（0 错误、22 警告）、`lintVitalRelease` 通过。回归入口：`V140ProFeaturesTest`、`ProfileRepositoryMaintenanceTest`。
- Android 14 x86_64 模拟器：短滑不启动、长滑与轻触启动；不可达节点查询失败；拒绝保留端口 39080；添加 Host 重载后 7890 仍监听，离开 Wi-Fi 关闭、重入恢复。未验证实际 DNS 应答与公网成功路径。
- 待真机：ARM64 覆盖安装、滑动触感、跨设备 LAN 实连、真实节点出口、正式 Release 下载到系统安装。
- 下轮建议（未开工）：让「下次连接」预览复用真实启动的场景和待应用更新逻辑；从指定网站诊断串起命中原因、规则调整和新连接验证。其次考虑长期节点质量与单节点订阅更新保障。
- 先沟通方向再开发；原创克制、无紫色、少开关。区分自动化、模拟器与真机结论。
