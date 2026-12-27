# Wisp｜当前交接

Android 个人代理客户端，Kotlin + Compose + libbox 1.14.10，`:core` 纯 JVM。接手先看 `git status -sb`、`git log -3 --oneline`，按需读 [CHANGELOG](../CHANGELOG.md) 与代码。

- 当前基线：`main`（已含 `v2.2.4` 发布版 44 / `2.2.4` + 独立安全与稳定性审计加固提交，已推送）。最新已发布 GitHub Release 为 `v2.2.4`（尚未为本轮审计加固单独打新 Release，按需可直接发 `v2.2.5`）。
- 本轮审计加固：修复 `SyncPayload v2` 冲突全序收敛/重复 ID/墓碑保留/`@EncodeDefault schemaVersion`/无变化不递增 revision；修复凭据含 `|` 时节点 ID 碰撞且保持旧节点兼容；修复云同步并发串号/CAS 覆盖/规则顺序漂移/取消残留与云端场景篡改 `allowLan`；补齐 WireGuard/AnyTLS/SOCKS 密钥日志脱敏；加固应用更新防 HTTPS 降级、体积与总超时上限；限制局域网混合代理仅接受 RFC1918/回环/链路本地来源；补齐订阅/规则集体积、数量、64 MB 累计上限与路径穿越防护；修复 VPN 过期启动请求、服务停止竞态及切网后旧探测误判。
- 成品交付：`.local/candidates/Wisp-2.2.4-{arm64-v8a,armeabi-v7a,x86_64}.apk`（`arm64-v8a` 30.30 MB）与 `SHA256SUMS.txt` 对应 `v2.2.4` Release。
- 验证基线（JDK 21）：`:core:test` 162 + `:app:testDebugUnitTest` 454 = 616 项全通过，`lintDebug` / `lintVitalRelease` 0 错误。下一步规划（已共识，Android 与 `:core` 审计过审后正式启动）：云端同步 API（PostgreSQL 规范底座，预留 `/admin/*` 管理后台）⇒ Windows 客户端（Compose Multiplatform Desktop 复用 `:core`）。本文滚动替换，不追加历史。
