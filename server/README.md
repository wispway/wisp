# Wisp Cloud Server

Self-hosted cloud sync, account & OAuth 2.0 authentication, device management, release & announcement distribution, and embedded Web Admin Console for Wisp clients.

## Stack

- **Language**: Go (stdlib `net/http` + `slog`, single-binary zero-framework design)
- **Database**: PostgreSQL 16 (`pgx/v5`, auto-applied embedded SQL migrations)
- **Auth**: Email + Password (Argon2id 64 MiB) + Invite Code (runtime toggleable) + GitHub / Google OAuth 2.0 (PKCE S256) + HS256 Access JWT (15m) + Device-bound Rotating Refresh Token (30d)
- **Sync**: `SyncPayload v2` with optimistic locking (`expectedRevision` → `409 Conflict`), rolling snapshots, and zero-knowledge E2EE Vault blob passthrough

## Quick Start (Docker Compose + Nginx Proxy Manager)

```bash
cd server
cp .env.example .env
# Edit .env: set POSTGRES_PASSWORD, WISP_JWT_SECRET (>=32 chars),
# WISP_PUBLIC_BASE_URL=https://sync.yourdomain.com, and WISP_BOOTSTRAP_ADMIN_*
docker compose up -d --build
```

Verify health locally:

```bash
curl -s http://127.0.0.1:8080/healthz
curl -s http://127.0.0.1:8080/readyz
```

### Nginx Proxy Manager (NPM) Configuration

This stack intentionally exposes HTTP on `127.0.0.1:8080` without bundling a duplicate reverse proxy so it fits directly behind your existing **Nginx Proxy Manager**:

1. In NPM, create a **Proxy Host** for `sync.yourdomain.com`:
   - **Scheme**: `http`
   - **Forward Hostname / IP**: `wisp-server` when NPM shares the Compose network, or `127.0.0.1` for a host-network proxy. A bridge-network NPM cannot reach the default loopback binding through the host gateway. To use the gateway, set `WISP_BIND_ADDR` to the bridge gateway IP instead.
   - **Forward Port**: `8080`
   - Enable **Block Common Exploits** and request an SSL certificate with **Force SSL** + **HTTP/2 Support**.
2. Keep `WISP_TRUST_PROXY=true` and set `WISP_PUBLIC_BASE_URL=https://sync.yourdomain.com` in `.env` so client IP rate-limiting and OAuth callback URLs resolve accurately behind NPM.
3. Optional static site hosting: mount `../site:/srv/site:ro` and set `WISP_SITE_DIR=/srv/site` to serve the official Wisp website on `/` while keeping `/admin/` and `/v1/*` active on the same domain.

## OAuth 2.0 Setup (Optional)

Set the client ID & secret in `.env` to automatically surface third-party login buttons on Windows and Android clients:

- **GitHub OAuth App** callback URL: `https://sync.yourdomain.com/v1/auth/oauth/github/callback`
- **Google OAuth Client** redirect URI: `https://sync.yourdomain.com/v1/auth/oauth/google/callback`

Clients complete authentication via PKCE `S256` (`127.0.0.1:<port>/oauth/callback` on Desktop, `wisp://oauth/callback` on Android). When `requireInvite` is enabled, OAuth only signs in existing accounts and never bypasses invite policy.

## Built-in Web Admin Console

- URL: `https://sync.yourdomain.com/admin/`
- Sign in with the bootstrapped admin account (`WISP_BOOTSTRAP_ADMIN_EMAIL` / `WISP_BOOTSTRAP_ADMIN_PASSWORD`)
- Features: KPI overview, invite policy toggle & OAuth status, batch invite generation, user/device management, client release & policy bundle publishing, service announcements, and audit logs.

## Database Backup & Restore

```bash
cd server
chmod +x scripts/backup-db.sh scripts/restore-db.sh
./scripts/backup-db.sh ./backups
./scripts/restore-db.sh ./backups/wisp-db-<timestamp>.sql.gz
```

## Local Development & Tests

```bash
cd server
go vet ./...
go test -race -v ./...
node --test internal/web/app.test.js
```

Full API reference: [docs/api/cloud-sync-api.md](../docs/api/cloud-sync-api.md).
