# Wisp · 迭代交接

## 当前断点（交接时覆盖，不追加历史）

- **2026-12-24**：用户完成一加 Ace 5 / ColorOS / Android 15 验收，本地附注标签 `v0.1.0` 指向验收记录 `09477ce`，对应代码 `d7c203f`。未对外发布。后续改动用新版本，不移动该标签。
- **验收包**：`D:/Code/Wisp/.local/candidates/Wisp-0.1.0-d7c203f-arm64-v8a.apk`，Android Debug v2 测试签名，SHA-256 `b62f469b69ff2a6326d230568944904843b2664e36373332c1ad8e7106b8a1fd`。本次已复核原包哈希、签名和 ABI，未重打包。JDK 21 离线重跑 `:core:test :app:testDebugUnitTest :app:lintDebug`：34 项全过，lint 0 错误、26 警告。
- **覆盖范围**：真机单链接和单节点订阅主流程通过；多协议、异常更新与分流等另有本地验证。真机 DNS A/AAAA、长时间息屏、连续 3 天稳定性和运行中多节点故障转移等未验证，详见 [CONTRACT §5](CONTRACT.md)。用户暂不方便用 ADB，不要求补买节点或重做整轮验收。
- **已知差异**：自动补组、补兜底规则是正常行为；缺 `geosite-cn` 则规则模式下国内域名不再享受直连 DNS 例外。网页可访问不能证明解析路径正确。资源缺失原因尚未确认，不要直接归因于节点或手机。

## 下一轮 · v0.2.0（设计预览，未改 Android）

先读 [PRD §3.3–3.4](PRD.md) 和 [ARCH §1](ARCH.md)，浏览器打开[交互原型](preview/index.html)看效果即可，无需通读原型源码。以 `v0.1.0` 对照，先做 **A 共用样式与首页**，再做 **B 其余四页**、**C 导入与订阅**，最后统一看五页深浅色。原拟 v0.1.1 的反馈并入本轮。自动更新与待应用流程只是后续演示。

- 蓝白冷灰，不用绿色。重点是读数、开关、短列表和清晰的错误恢复；不复用旧版开发提示，不照搬网页代码和演示数据。五页功能保留，优先复用控制器、导入管线与回滚逻辑。
- 每批独立提交，切换会话时覆盖此处，写清已做、实测、未测和下一步。合版跑单测、lint、构建与受影响的模拟器流程，核对签名与覆盖升级，保留原包。真机只需现有单节点和订阅，不要求用户接 ADB。用户验收后再打新标签。

## 按需查阅

- [PRD](PRD.md) 查 FR / AC；[CONTRACT](CONTRACT.md) §3～4 查解析、分流与 DNS，§5～7 查内核、状态与存储，§8～9 查诊断码和回归场景。修改代码前看 [ARCH §1、§5](ARCH.md)，改变选型才读 [DECISIONS](DECISIONS.md)。
- 导入与编译看 `core/parse`、`core/compile` 和 `RealitySubscriptionTest`；切换和恢复看 `RunController`、`ReloadTransaction`、`ProfileRepository`；建隧道和事件看 `corebridge`、`WispVpnService`。设备相关问题先核实系统权限、当前模式和实际运行配置。
