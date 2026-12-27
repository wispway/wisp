# Wisp Desktop (Windows)

Compose Multiplatform Desktop client reusing `:core` (parsers, rule engine, `SyncPayload v2` cloud sync, E2EE vault) and managing the pinned `sing-box 1.14.10` engine on Windows.

## Quick Start

1. Fetch the pinned `sing-box.exe` binary (`v1.14.10`) into `desktop/bin/`:

```powershell
pwsh -ExecutionPolicy Bypass -File scripts/fetch-singbox-windows.ps1
```

2. Run Wisp Desktop directly with JDK 21:

```powershell
.\gradlew.bat :desktop:run
```

3. Build portable distributable or Windows installer:

```powershell
.\gradlew.bat :desktop:createDistributable
.\gradlew.bat :desktop:packageMsi
```

## Features

- **System Proxy & TUN Dual Control**: Per-user WinINet system proxy (no admin rights needed; original proxy automatically restored on stop/exit/crash recovery) + optional TUN virtual adapter.
- **Shared `:core` Engine**: Clash YAML, sing-box JSON, and share links (`vless://`, `trojan://`, `ss://`, `hy2://`, `wg://`, `anytls://`), personal rules, bundled services, Windows process routing (`process_name`), and ad blocking.
- **Cross-Device Cloud Sync**: Connects to self-hosted Wisp `server/` (HTTPS or loopback HTTP) with Email + Password + Invite Code, rotating Refresh Tokens, optimistic-lock `409 Conflict` re-merge, rolling snapshots & rollback, and strict isolation of `windowsAppPolicies` vs `androidAppPolicies`.
- **Windows System Tray**: Minimize to tray on close, right-click quick toggle & mode switching, clean process teardown on quit.
