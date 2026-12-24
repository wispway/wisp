# Wisp · 迭代交接

## 当前断点（交接时覆盖，不追加历史）

**2026-12-24 · v0.2.0 审计修复已完成，等待用户真机覆盖验收。** 本地 `main` 源码提交 `b9411ab`，基于 `3bd39a7`。不推送；通过后再打 `v0.2.0` 标签，勿移动 `v0.1.0`（`09477ce`）。暂不做下一轮自动更新。

- **验收包**：`D:/Code/Wisp/.local/candidates/Wisp-0.2.0-b9411ab-arm64-v8a.apk`（37,642,205 字节），不要选同目录的旧 `c6bcaf3` 包。SHA-256 `98973e78fa3fa3c065292b0583ffb47d37d6a5672e5b713a9c4b0da5a245e719`。
- **覆盖安装**：已核对 `com.wisp.app`、Android 8.0+、仅 arm64-v8a、`versionCode 1 → 2`。与 v0.1.0 验收包同一 Android Debug 测试证书（SHA-256 `2661cd01…d5c26`），v2 验签通过。直接在手机上安装，不卸载、不清数据，无需 ADB。
- **本轮修复**：五页图标不可见、底栏与长文本布局、默认代理和节点详情；导入与更新切页中断、资源重试误报成功、回滚失败仍显示已连接；剩余流量与到期判断、过时速率、单条连接出口误判；相机帧行填充和像素间距、选图解码。订阅成功即刷新时间及可用配额，配置与规则资源均未变时不重连；失败保留上次结果。单独重试资源不改订阅时间。
- **本机验证**：`:core:test` 16 项、`:app:testDebugUnitTest` 60 项全过，含新增 9 项回归测试；`:app:lintDebug` 0 错误、25 警告；`:app:assembleRelease` 成功。API 35 x86_64 模拟器使用 debug 包，覆盖后原配置、模式与 DNS 偏好保留；已核对五页深浅色及相册二维码（分享链接、订阅地址）识别与确认预览。
- **本地服务实测**：单节点订阅更新中切页，剩余量 8 → 7 GB 且连接计时未重置；HTTP 503 后旧配置、配额与成功时间保留，恢复后重试成功。独立 RULE-SET 缺失、重试失败、恢复、回退缓存、同内容恢复及仅规则变更均已复测。六节点配置验证筛选、排序与切换，VMess 和 VLESS + Reality 两个本机测试出口实际收到请求并返回响应；观察到流量、日志和单条连接关闭。未逐一连通六个节点，隔离环境只验证了公网测速的失败反馈。
- **下一步**：一加 Ace 5 上覆盖安装，检查旧配置与界面；分别用现有单条 VLESS + Reality 和仅含它的订阅连接、浏览、测速，更新时切页再返回，锁屏后复查。两份配置出口相同属正常，不要求额外节点。有二维码再试相机实扫。真机公网、相机对焦、长时间息屏、系统 DNS A/AAAA、真实 geosite-cn 下载恢复及多节点故障转移不在本轮已验证范围。

## 按需查阅

- [PRD](PRD.md) 查 FR / AC；[CONTRACT](CONTRACT.md) §3～4 查解析、分流与 DNS，§5～7 查内核、状态与存储，§8～9 查诊断码和回归场景。修改代码前看 [ARCH §1、§5](ARCH.md)，改变选型才读 [DECISIONS](DECISIONS.md)。
- 导入与编译看 `core/parse`、`core/compile` 和 `RealitySubscriptionTest`；切换和恢复看 `RunController`、`ReloadTransaction`、`ProfileRepository`；建隧道和事件看 `corebridge`、`WispVpnService`。设备相关问题先核实系统权限、当前模式和实际运行配置。
- 扫码与选图看 `feature/profiles/QrScan.kt`、`QrImport.kt`；更新和重试看 `ProfileRepository`、`ResourceService`。对应回归测试在 `app/src/test/java/com/wisp/app/` 下的 `ReleaseRegressionTest.kt`、`PhaseCLogicTest.kt` 和 `QrDecoderTest.kt`。
