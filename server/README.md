# Wisp Cloud Server

Self-hosted cloud sync, device management, distribution feed, and admin API server for Wisp clients (Android, Windows, macOS, iOS, and Web Admin).

## Stack

- **Language**: Go (stdlib `net/http` + `slog`, zero heavy framework lock-in)
- **Database**: PostgreSQL 16 (`pgx/v5`, auto-applied embedded SQL migrations)
- **Auth**: Email + Password (Argon2id 64 MiB) + Invite Code + HS256 Access JWT (15m) + Device-bound Rotating Refresh Token (30d, reuse-detection revoking token family)
- **Sync**: `SyncPayload v2` with optimistic locking (`expectedRevision` → `409 Conflict`), automatic rolling snapshots, and zero-knowledge E2EE Vault blob passthrough

## Quick Start (Docker Compose)

```bash
cd server
cp .env.example .env
# Edit .env: set strong POSTGRES_PASSWORD, WISP_JWT_SECRET (>=32 chars), and WISP_BOOTSTRAP_ADMIN_*
docker compose up -d --build
```

Verify health:

```bash
curl -s http://127.0.0.1:8080/healthz
curl -s http://127.0.0.1:8080/readyz
```

## Reverse Proxy with HTTPS (Caddy Example)

Wisp clients enforce **HTTPS** for all non-loopback servers. Put Caddy (or Nginx) in front of `127.0.0.1:8080`:

```caddyfile
sync.yourdomain.com {
    reverse_proxy 127.0.0.1:8080
}
```

## Built-in Web Admin Console

`wisp-server` embeds a zero-dependency Web Admin console directly in the single Go binary (no extra frontend container required):

- URL: `https://sync.yourdomain.com/admin/` (visiting `/` automatically redirects to `/admin/`)
- Sign in with the bootstrapped admin account (`WISP_BOOTSTRAP_ADMIN_EMAIL` / `WISP_BOOTSTRAP_ADMIN_PASSWORD`)
- Features: system overview KPIs, batch invite generation/revocation, user & device management (disable/role/password reset/force logout), Android & Windows release/policy-data publishing, and audit logs.

## Generate Invite Codes (Admin Quickstart)

1. Sign in as the bootstrapped admin:

```bash
ADMIN_TOKEN=$(curl -sS -X POST https://sync.yourdomain.com/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"admin@example.com","password":"ReplaceWithStrongAdminPass123!","platform":"web","deviceName":"Admin CLI"}' \
  | jq -r .token)
```

2. Create 5 single-use invite codes valid for 7 days:

```bash
curl -sS -X POST https://sync.yourdomain.com/admin/invites \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"count":5,"maxUses":1,"expiresInHours":168,"note":"first batch"}'
```

## Local Development & Tests

```bash
cd server
go vet ./...
go test -race -v ./...
```

Full platform-neutral API reference: [docs/api/cloud-sync-api.md](../docs/api/cloud-sync-api.md).
