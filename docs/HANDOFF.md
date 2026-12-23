# Wisp · v0.1.0 验收交接

## 当前断点（交接时覆盖，不追加历史）

- **2026-12-23**：P1～P4 已实现，审计修复提交 `d7c203f`。当前只待用户真机验收及问题回归，未正式发布、未打标签。先核对 `git status --short --branch` 和 `git log -3 --oneline`，保留无关改动。
- **本机验收包**：`D:/Code/Wisp/.local/candidates/Wisp-0.1.0-d7c203f-arm64-v8a.apk`，与 `D:/Code/Wisp/app/build/outputs/apk/release/app-release.apk` 本次产物逐字节一致。`com.wisp.app` 0.1.0 (1)，arm64-v8a，min 26 / target 35，35,735,568 字节，Android Debug 测试证书，v2 验签通过。
- **APK SHA-256**：`b62f469b69ff2a6326d230568944904843b2664e36373332c1ad8e7106b8a1fd`。后续构建可能覆盖默认产物，验收优先用上面的带提交号副本。
- **全量回归**：JDK 21，仓库根目录 `.\gradlew.bat :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease --console=plain --rerun-tasks` 成功；core 16、app 18 全过，零跳过；lint 0 错误、26 警告（版本、图标、ChromeOS、Compose 参数顺序）。同版 CLI 检查 5 份配置均返回 0。
- **本地已测**：Android 14 x86_64 模拟器，单链接、换行 Base64 和 Clash 单节点订阅、坏更新保留旧版、六协议分别经 TUN 到本地服务返回 200、模式与分应用、选择隔离、活动连接、通知和磁贴、导出回导、Wi-Fi 恢复。详细证据及限制见 [CONTRACT §5](CONTRACT.md)。
- **待验证**：ARM64 实机和用户公网线路、手动测速成功、完整 DNS 场景、ColorOS 双网切换、开机、撤权、息屏及长期稳定性。多节点运行中故障转移未测；无需用户额外找节点。不要将模拟器结果记作真机通过。
- **下一步**：先确认一加 Ace 5 上安装的是上面这份包，再按下方顺序一次带用户做一步。真实链接、订阅和导出文件留在手机上，只问现象、报错码和脱敏信息。

## 真机验收顺序

1. **先测单链接**：手机内粘贴 VLESS + Reality，确认导入 1 个节点；首次授权可取消再同意。切全局，用同一浏览器对比断开和连接后的实际出口及网页访问，不能只看“已连接”。若节点有使用时限，优先完成这一步和下一步。
2. **再测订阅**：另建订阅配置，导入后主动设为当前，更新一次、断开重连并复查新请求。与单链接是同一节点，出口相同正常；以当前配置名、更新结果和实际联网为准。
3. **再测日常使用**：按 [PRD §5](PRD.md) 补测模式、单节点测速、通知/磁贴、分应用、日志、[DNS](../README.md) 和 ColorOS 恢复。分开记录真机通过、本地已测、失败、未测。无需用一条节点重复模拟多协议或多出口；长期项在日常使用中记录。
4. **遇到问题**：先定位复现，修复后补回归、重新出包，更新本页提交号、路径和 SHA-256，只重验受影响项。未经用户确认不发版、不打标签。

## 按需查阅

- [PRD](PRD.md) 查 FR / AC；[CONTRACT](CONTRACT.md) §3～4 查解析、分流与 DNS，§5～7 查内核、状态与存储，§8～9 查诊断码和回归场景。修改代码前看 [ARCH §1、§5](ARCH.md)，改变选型才读 [DECISIONS](DECISIONS.md)。
- 导入与编译看 `core/parse`、`core/compile` 和 `RealitySubscriptionTest`；切换和恢复看 `RunController`、`ReloadTransaction`、`ProfileRepository`；建隧道和事件看 `corebridge`、`WispVpnService`。设备相关问题先核实系统权限、当前模式和实际运行配置。
