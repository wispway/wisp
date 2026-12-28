# Wisp 正式发布与签名指南

本文档记录 Wisp `v1.0.0` 及后续版本的正式发布签名、升级迁移与验收流程。

## 1. 正式签名配置

Release 构建在 `app/build.gradle.kts` 中支持两种正式签名配置来源（优先读取本地 `keystore.properties`，其次读取环境变量）：

1. 项目根目录创建 `keystore.properties`（已加入 `.gitignore`，严禁提交到 Git）：

```properties
storeFile=.local/signing/wisp-release.jks
storePassword=<keystore-password>
keyAlias=wisp-release
keyPassword=<key-password>
```

2. 或通过环境变量传入：

- `WISP_STORE_FILE`
- `WISP_STORE_PASSWORD`
- `WISP_KEY_ALIAS`
- `WISP_KEY_PASSWORD`

未配置正式签名时，本地和 CI 默认回退到 Debug 签名以保持可构建；在执行正式发布打包时，请始终携带 `-PwispRequireReleaseSigning`，缺少正式签名将直接中止构建。

## 2. 标准发布命令

需要 JDK 21、Android SDK 35 以及固定版本 `app/libs/libbox.aar`（`sing-box 1.14.10`）：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

.\gradlew.bat --offline --no-daemon --max-workers=4 -PwispRequireReleaseSigning -PwispAbiSplits `
  :core:test :app:testDebugUnitTest :app:lintDebug :app:lintVitalRelease :app:assembleRelease --console=plain
```

构建后逐包核验包名、版本、单一架构和正式证书 v2/v3 签名；签名证书 SHA-256 必须与上一正式版一致。

```powershell
$tools = Join-Path $env:ANDROID_HOME 'build-tools/35.0.0'
foreach ($abi in 'arm64-v8a', 'armeabi-v7a', 'x86_64') {
    $apk = "app/build/outputs/apk/release/app-$abi-release.apk"
    & "$tools/apksigner.bat" verify --verbose --print-certs $apk
    if ($LASTEXITCODE) { throw "签名校验失败：$abi" }
    & "$tools/aapt2.exe" dump badging $apk | Select-String '^(package|native-code):'
    if ($LASTEXITCODE) { throw "包信息读取失败：$abi" }
    Get-FileHash $apk -Algorithm SHA256
}
```

附件命名为 `Wisp-<版本>-<ABI>.apk`，同时发布 `SHA256SUMS-<版本>.txt`（每行小写散列、两个空格、附件文件名）。先核对草稿附件，再公开发布。未指定 `-PwispAbiSplits` 时默认仅生成 `arm64-v8a` 的 `app-release.apk`。

## 3. 从测试版迁移到 v1.0.0 正式签名（仅需一次）

`v0.9.0` 及之前版本使用 Android Debug 测试签名，`v1.0.0` 起启用独立正式签名，Android 不允许不同签名直接覆盖安装。首次升级按以下四步操作，后续所有正式版本均可直接覆盖安装：

1. 在旧版 Wisp 的「配置」页导出需要保留的本地配置（订阅保留好地址即可）。
2. 在旧版 Wisp 的「设置 → 个人策略迁移」导出个人策略备份（文件或复制文本）。
3. 卸载旧测试版 Wisp，安装 `v1.0.0` 正式签名 APK。
4. 导入配置与个人策略备份即可完整恢复。

## 4. 密钥保管提醒

- 正式签名密钥位于本机 `.local/signing/wisp-release.jks`，配合根目录 `keystore.properties` 使用，两者均被 `.gitignore` 忽略且不会进入 Git 历史。
- 请及时将 `.local/signing/wisp-release.jks` 与对应口令加密备份到离机位置；一旦丢失，后续版本将无法覆盖安装。

## Windows 内核与 TUN 服务升级

- `scripts/fetch-singbox-windows.ps1` 和 `desktop/service` 共用 `desktop/service/sing-box-windows-amd64.sha256`，校验解压后的 **sing-box.exe**，不是 ZIP。当前固定值来自本地 1.14.10 amd64 构建样本；发布前请独立核对上游发行包。变更版本时，更新脚本、校验值和离线测试，重新构建 `wisp-service.exe`。
- 服务安装会将两个程序复制到受保护的 `%ProgramFiles%\WispTunService`，不再直接运行用户目录中的程序。桌面端升级不会自动替换该副本。旧版明文 HTTP 服务与新客户端不兼容，请在升级前卸载旧服务，升级后重新安装；后续更换核心时也需要重新安装服务。
- 发布前以普通用户验证 UAC 安装、TUN 启停、服务重启后重新连接和卸载。不要把旧版 `%ProgramData%\WispService` 中的令牌或配置复制到新目录。
