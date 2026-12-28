# Wisp Cloud Sync & Admin API (`v1`)

Platform-neutral JSON/REST API shared across Android, Windows, macOS, iOS, and Web Admin clients.

- **Transport**: HTTPS required for all non-loopback hosts.
- **Auth**: `Authorization: Bearer <access_jwt>` (15m TTL) + rotating `refreshToken` (30d TTL).
- **Error Format**: `{ "message": "..." }` with standard HTTP status codes (`400`, `401`, `403`, `404`, `409`, `413`, `429`).

## Health

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `GET` | `/healthz` | Public | Process liveness |
| `GET` | `/readyz` | Public | Database connectivity readiness |

## Authentication

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `POST` | `/v1/auth/register` | Public | Register with `email`, `password`, optional `username`, `inviteCode`, and device info |
| `POST` | `/v1/auth/login` | Public | Sign in with `email` (or `username`), `password`, and device info |
| `POST` | `/v1/auth/refresh` | Public | Rotate `refreshToken` → fresh Access JWT + new `refreshToken` (reusing old token revokes entire family) |
| `POST` | `/v1/auth/logout` | Bearer | Revoke current device session and all its refresh tokens |
| `POST` | `/v1/auth/change-password` | Bearer | Verify `currentPassword` unless `hasPassword` is false (initial OAuth setup), update password, and revoke all other devices. Concurrent password changes return `409` |

## Account & Devices

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `GET` | `/v1/account/me` | Bearer | Current profile, role, active device count, and sync revision |
| `GET` | `/v1/account/devices` | Bearer | Active signed-in devices (`current: true` marks caller) |
| `DELETE` | `/v1/account/devices/{deviceId}` | Bearer | Revoke a device and its refresh tokens |

## Cloud Sync & Zero-Knowledge Vault

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `GET` | `/v1/sync/state` | Bearer | Fetch `{ payload, vault?, revision, updatedAtMs }` (`SyncPayload v2` + optional `EncryptedVaultBlob`) |
| `PUT` | `/v1/sync/state` | Bearer | Push `{ payload, vault?, expectedRevision? }`. Returns `409 Conflict` with `{ message, state }` when `expectedRevision` lags behind |
| `GET` | `/v1/sync/snapshots` | Bearer | List recent rolling snapshots (`?limit=20`) |
| `POST` | `/v1/sync/snapshots/{revision}/rollback` | Bearer | Restore a historical snapshot as a new monotonic revision |

## Distribution Feeds

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `GET` | `/v1/releases/latest?platform=android` | Public | Latest published release (`android`, `windows`, `macos`, `ios`) with SHA-256 assets |
| `GET` | `/v1/policy-data/latest` | Public | Latest published ruleset/policy bundle with SHA-256 checksum |

## Admin Control Plane (`role == "admin"`)

All write actions are appended to `audit_logs`.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/admin/stats` | User, active device, active invite, and synced account counts |
| `GET` | `/admin/invites` | List invite codes (`limit`, `offset`) |
| `POST` | `/admin/invites` | Batch generate invite codes (`count` 1–50, `maxUses`, `expiresInHours`, `note`) |
| `DELETE` | `/admin/invites/{code}` | Revoke an invite code |
| `GET` | `/admin/users` | Search/list users (`q`, `limit`, `offset`) |
| `PATCH` | `/admin/users/{userId}` | Toggle `disabled`, update `role`, or reset `newPassword` |
| `GET` | `/admin/users/{userId}/devices` | List a user's active devices |
| `DELETE` | `/admin/users/{userId}/devices/{deviceId}` | Force-revoke a user's device |
| `GET` | `/admin/releases` | List releases (`platform`, `limit`) |
| `POST` | `/admin/releases` | Publish or update a release record |
| `POST` | `/admin/releases/sync-github` | Sync verified Windows and Android release metadata atomically (`{}` for latest, optional `repo` and `tag`) |
| `POST` | `/admin/policy-data` | Publish a new policy data bundle |
| `GET` | `/admin/audit-logs` | Query audit logs (`actorUserId`, `action`, `limit`, `offset`) |
