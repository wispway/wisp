package store

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/migrations"
)

type PostgresStore struct {
	pool *pgxpool.Pool
}

// NewPostgres opens a pooled PostgreSQL connection and runs embedded SQL migrations atomically.
func NewPostgres(ctx context.Context, dsn string) (*PostgresStore, error) {
	cfg, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		return nil, fmt.Errorf("parse database url: %w", err)
	}
	cfg.MaxConns = 16
	cfg.MinConns = 2
	cfg.MaxConnLifetime = 30 * time.Minute
	cfg.MaxConnIdleTime = 5 * time.Minute

	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		return nil, fmt.Errorf("connect postgres: %w", err)
	}
	if err := pool.Ping(ctx); err != nil {
		pool.Close()
		return nil, fmt.Errorf("ping postgres: %w", err)
	}
	s := &PostgresStore{pool: pool}
	if err := s.migrate(ctx); err != nil {
		pool.Close()
		return nil, fmt.Errorf("run migrations: %w", err)
	}
	return s, nil
}

func (s *PostgresStore) migrate(ctx context.Context) error {
	// Concurrent server startups must serialize the version check, DDL and
	// version insert, including creation of the migration table itself.
	tx, err := s.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.ReadCommitted})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtext('wisp.schema_migrations'))`); err != nil {
		return err
	}
	_, err = tx.Exec(ctx, `
		CREATE TABLE IF NOT EXISTS schema_migrations (
			version TEXT PRIMARY KEY,
			applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
		)
	`)
	if err != nil {
		return err
	}
	entries, err := fs.ReadDir(migrations.FS, ".")
	if err != nil {
		return err
	}
	var names []string
	for _, e := range entries {
		if !e.IsDir() && strings.HasSuffix(e.Name(), ".sql") {
			names = append(names, e.Name())
		}
	}
	sort.Strings(names)
	for _, name := range names {
		var exists bool
		if err := tx.QueryRow(ctx, `SELECT EXISTS(SELECT 1 FROM schema_migrations WHERE version = $1)`, name).Scan(&exists); err != nil {
			return err
		}
		if exists {
			continue
		}
		sqlBytes, err := fs.ReadFile(migrations.FS, name)
		if err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, string(sqlBytes)); err != nil {
			return fmt.Errorf("apply migration %s: %w", name, err)
		}
		if _, err := tx.Exec(ctx, `INSERT INTO schema_migrations (version) VALUES ($1)`, name); err != nil {
			return err
		}
	}
	return tx.Commit(ctx)
}

func (s *PostgresStore) Ping(ctx context.Context) error { return s.pool.Ping(ctx) }
func (s *PostgresStore) Close()                         { s.pool.Close() }

func isUniqueViolation(err error) bool {
	var pgErr *pgconn.PgError
	return errors.As(err, &pgErr) && pgErr.Code == "23505"
}

func (s *PostgresStore) RegisterUser(ctx context.Context, params RegisterUserParams) (model.User, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return model.User{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var usedInvite *string
	code := strings.ToUpper(strings.TrimSpace(params.InviteCode))
	if code == "" {
		// The handler's early check predates password processing. Serialize the
		// final decision with policy writes, including the *first* INSERT when
		// there is no row to lock yet. Readers can still register concurrently.
		if _, err := tx.Exec(ctx, `LOCK TABLE server_settings IN SHARE MODE`); err != nil {
			return model.User{}, err
		}
		var required bool
		if err := tx.QueryRow(ctx, `SELECT COALESCE(
			(SELECT require_invite FROM server_settings WHERE id = 1), $1
		)`, params.RequireInvite).Scan(&required); err != nil {
			return model.User{}, err
		}
		if required {
			return model.User{}, ErrInvalidInvite
		}
	} else {
		var maxUses, usedCount int
		var revoked bool
		var expiresAt *time.Time
		err := tx.QueryRow(ctx, `
			SELECT max_uses, used_count, revoked, expires_at
			FROM invite_codes WHERE code = $1 FOR UPDATE
		`, code).Scan(&maxUses, &usedCount, &revoked, &expiresAt)
		if errors.Is(err, pgx.ErrNoRows) {
			return model.User{}, ErrInvalidInvite
		}
		if err != nil {
			return model.User{}, err
		}
		if revoked || usedCount >= maxUses || (expiresAt != nil && !params.Now.Before(*expiresAt)) {
			return model.User{}, ErrInvalidInvite
		}
		if _, err := tx.Exec(ctx, `UPDATE invite_codes SET used_count = used_count + 1 WHERE code = $1`, code); err != nil {
			return model.User{}, err
		}
		usedInvite = &code
	}

	u := params.User
	u.InvitedByCode = usedInvite
	u.CreatedAt = params.Now
	u.UpdatedAt = params.Now
	_, err = tx.Exec(ctx, `
		INSERT INTO users (id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)
	`, u.ID, u.Email, u.Username, u.AvatarURL, u.PasswordHash, u.PasswordSet, model.EncodeOAuthProviders(u.OAuthProviders), u.Role, u.Disabled, u.InvitedByCode, u.CreatedAt, u.UpdatedAt)
	if err != nil {
		if isUniqueViolation(err) {
			return model.User{}, ErrAlreadyExists
		}
		return model.User{}, err
	}

	if !params.DeferSession {
		d := params.InitialDevice
		_, err = tx.Exec(ctx, `
		INSERT INTO devices (user_id, device_id, name, platform, app_version, last_ip, last_seen_at, revoked, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7, FALSE, $7)
	`, u.ID, d.DeviceID, d.Name, d.Platform, d.AppVersion, d.LastIP, params.Now)
		if err != nil {
			return model.User{}, err
		}

		rt := params.RefreshToken
		_, err = tx.Exec(ctx, `
		INSERT INTO refresh_tokens (id, user_id, device_id, family_id, token_hash, expires_at, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7)
	`, rt.ID, u.ID, d.DeviceID, rt.FamilyID, rt.TokenHash, rt.ExpiresAt, params.Now)
		if err != nil {
			return model.User{}, err
		}

	}
	if err := tx.Commit(ctx); err != nil {
		return model.User{}, err
	}
	return u, nil
}

func (s *PostgresStore) EnsureBootstrapAdmin(ctx context.Context, user model.User) (bool, error) {
	tag, err := s.pool.Exec(ctx, `
		INSERT INTO users (id, email, username, password_hash, role, disabled, created_at, updated_at)
		VALUES ($1, $2, $3, $4, 'admin', FALSE, $5, $5)
		ON CONFLICT (email) DO NOTHING
	`, user.ID, user.Email, user.Username, user.PasswordHash, user.CreatedAt)
	if err != nil {
		return false, err
	}
	return tag.RowsAffected() > 0, nil
}

func (s *PostgresStore) FindUserByEmail(ctx context.Context, email string) (model.User, error) {
	var u model.User
	var providersRaw string
	err := s.pool.QueryRow(ctx, `
        SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
        FROM users WHERE email = $1
    `, email).Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.User{}, ErrNotFound
	}
	u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
	return u, err
}

func (s *PostgresStore) FindUserByEmailOrUsername(ctx context.Context, identifier string) (model.User, error) {
	lower := strings.ToLower(strings.TrimSpace(identifier))
	var u model.User
	var providersRaw string
	err := s.pool.QueryRow(ctx, `
		SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
		FROM users
		WHERE email = $1 OR LOWER(username) = $1
		LIMIT 1
	`, lower).Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.User{}, ErrNotFound
	}
	u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
	return u, err
}

func (s *PostgresStore) GetUserByID(ctx context.Context, userID string) (model.User, error) {
	var u model.User
	var providersRaw string
	err := s.pool.QueryRow(ctx, `
		SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
		FROM users WHERE id = $1
	`, userID).Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.User{}, ErrNotFound
	}
	u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
	return u, err
}

func (s *PostgresStore) ChangePassword(ctx context.Context, userID, expectedPasswordHash, newPasswordHash, keepDeviceID string, generation int64, now time.Time) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	tag, err := tx.Exec(ctx, `UPDATE users SET password_hash = $2, password_set = TRUE, updated_at = $3 WHERE id = $1 AND password_hash = $4 AND NOT disabled`, userID, newPasswordHash, now, expectedPasswordHash)
	if err != nil {
		return err
	}
	if tag.RowsAffected() == 0 {
		return ErrRevisionConflict
	}
	if keepDeviceID != "" {
		// Authentication may predate a revocation (or same-ID re-login) while
		// hashing the password. Revalidate under the user -> device lock order.
		var valid bool
		err = tx.QueryRow(ctx, `SELECT NOT revoked AND generation = $3 FROM devices
			WHERE user_id = $1 AND device_id = $2 FOR UPDATE`, userID, keepDeviceID, generation).Scan(&valid)
		if errors.Is(err, pgx.ErrNoRows) || (err == nil && !valid) {
			return ErrTokenInvalid
		}
		if err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE devices SET revoked = TRUE WHERE user_id = $1 AND device_id <> $2`, userID, keepDeviceID); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET revoked_at = $3 WHERE user_id = $1 AND device_id <> $2 AND revoked_at IS NULL`, userID, keepDeviceID, now); err != nil {
			return err
		}
	} else {
		if _, err := tx.Exec(ctx, `UPDATE devices SET revoked = TRUE WHERE user_id = $1`, userID); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET revoked_at = $2 WHERE user_id = $1 AND revoked_at IS NULL`, userID, now); err != nil {
			return err
		}
	}
	return tx.Commit(ctx)
}

func (s *PostgresStore) UpsertDeviceAndIssueRefresh(ctx context.Context, device model.Device, token model.RefreshToken, expectedPasswordHash string) (int64, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return 0, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	// Serialize issuance with account disable and password changes. A login
	// verified against an old password must not reactivate a revoked device.
	var valid bool
	err = tx.QueryRow(ctx, `SELECT NOT disabled AND password_hash = $2 FROM users WHERE id = $1 FOR NO KEY UPDATE`, device.UserID, expectedPasswordHash).Scan(&valid)
	if err != nil {
		return 0, err
	}
	if !valid {
		return 0, ErrTokenInvalid
	}
	var generation int64
	err = tx.QueryRow(ctx, `
		INSERT INTO devices (user_id, device_id, name, platform, app_version, last_ip, last_seen_at, revoked, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7, FALSE, $7)
		ON CONFLICT (user_id, device_id) DO UPDATE SET
			name = EXCLUDED.name,
			platform = EXCLUDED.platform,
			app_version = EXCLUDED.app_version,
			last_ip = EXCLUDED.last_ip,
			last_seen_at = EXCLUDED.last_seen_at,
			generation = devices.generation + CASE WHEN devices.revoked THEN 1 ELSE 0 END,
			revoked = FALSE
		RETURNING generation
	`, device.UserID, device.DeviceID, device.Name, device.Platform, device.AppVersion, device.LastIP, device.LastSeenAt).Scan(&generation)
	if err != nil {
		return 0, err
	}
	_, err = tx.Exec(ctx, `
		INSERT INTO refresh_tokens (id, user_id, device_id, family_id, token_hash, expires_at, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7)
	`, token.ID, token.UserID, token.DeviceID, token.FamilyID, token.TokenHash, token.ExpiresAt, token.CreatedAt)
	if err != nil {
		return 0, err
	}
	return generation, tx.Commit(ctx)
}

func (s *PostgresStore) GetDevice(ctx context.Context, userID, deviceID string) (model.Device, error) {
	var d model.Device
	err := s.pool.QueryRow(ctx, `
		SELECT user_id, device_id, name, platform, app_version, last_ip, last_seen_at, revoked, created_at, generation
		FROM devices WHERE user_id = $1 AND device_id = $2
	`, userID, deviceID).Scan(&d.UserID, &d.DeviceID, &d.Name, &d.Platform, &d.AppVersion, &d.LastIP, &d.LastSeenAt, &d.Revoked, &d.CreatedAt, &d.Generation)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.Device{}, ErrNotFound
	}
	d.LastSeenMs = d.LastSeenAt.UnixMilli()
	return d, err
}

func (s *PostgresStore) TouchDevice(ctx context.Context, userID, deviceID, ip string, now time.Time) error {
	_, err := s.pool.Exec(ctx, `
		UPDATE devices SET last_seen_at = $3, last_ip = CASE WHEN $4 <> '' THEN $4 ELSE last_ip END
		WHERE user_id = $1 AND device_id = $2
	`, userID, deviceID, now, ip)
	return err
}

func (s *PostgresStore) ListDevices(ctx context.Context, userID string) ([]model.Device, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT user_id, device_id, name, platform, app_version, last_ip, last_seen_at, revoked, created_at
		FROM devices WHERE user_id = $1 AND revoked = FALSE
		ORDER BY last_seen_at DESC
	`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.Device, 0)
	for rows.Next() {
		var d model.Device
		if err := rows.Scan(&d.UserID, &d.DeviceID, &d.Name, &d.Platform, &d.AppVersion, &d.LastIP, &d.LastSeenAt, &d.Revoked, &d.CreatedAt); err != nil {
			return nil, err
		}
		d.LastSeenMs = d.LastSeenAt.UnixMilli()
		out = append(out, d)
	}
	return out, rows.Err()
}

func (s *PostgresStore) RevokeDevice(ctx context.Context, userID, deviceID string, expectedGeneration *int64, now time.Time) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx, `UPDATE devices SET revoked = TRUE WHERE user_id = $1 AND device_id = $2 AND ($3::bigint IS NULL OR generation=$3)`, userID, deviceID, expectedGeneration)
	if err != nil {
		return err
	}
	if tag.RowsAffected() == 0 {
		return ErrNotFound
	}
	if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET revoked_at = $3 WHERE user_id = $1 AND device_id = $2 AND revoked_at IS NULL`, userID, deviceID, now); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (s *PostgresStore) RotateRefreshToken(ctx context.Context, oldTokenHash string, nextToken model.RefreshToken, now time.Time) (model.User, model.Device, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return model.User{}, model.Device{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	// Lock in the same device -> token order as revocation. Otherwise a
	// rotation can deadlock with a reset or insert a token after revocation.
	if _, err := tx.Exec(ctx, `SELECT 1 FROM devices WHERE (user_id, device_id) =
		(SELECT user_id, device_id FROM refresh_tokens WHERE token_hash = $1) FOR UPDATE`, oldTokenHash); err != nil {
		return model.User{}, model.Device{}, err
	}
	var cur model.RefreshToken
	err = tx.QueryRow(ctx, `
		SELECT id, user_id, device_id, family_id, token_hash, expires_at, rotated_at, revoked_at, created_at
		FROM refresh_tokens WHERE token_hash = $1 FOR UPDATE
	`, oldTokenHash).Scan(&cur.ID, &cur.UserID, &cur.DeviceID, &cur.FamilyID, &cur.TokenHash, &cur.ExpiresAt, &cur.RotatedAt, &cur.RevokedAt, &cur.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.User{}, model.Device{}, ErrTokenInvalid
	}
	if err != nil {
		return model.User{}, model.Device{}, err
	}
	// Reuse detection: if an already-rotated token is presented again, revoke the entire family!
	if cur.RotatedAt != nil || cur.RevokedAt != nil {
		if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET revoked_at = $2 WHERE family_id = $1 AND revoked_at IS NULL`, cur.FamilyID, now); err != nil {
			return model.User{}, model.Device{}, err
		}
		if err := tx.Commit(ctx); err != nil {
			return model.User{}, model.Device{}, err
		}
		return model.User{}, model.Device{}, ErrTokenReused
	}
	if !now.Before(cur.ExpiresAt) {
		return model.User{}, model.Device{}, ErrTokenInvalid
	}

	var u model.User
	var providersRaw string
	err = tx.QueryRow(ctx, `
		SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
		FROM users WHERE id = $1
	`, cur.UserID).Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt)
	if err != nil {
		return model.User{}, model.Device{}, err
	}
	u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
	if u.Disabled {
		return model.User{}, model.Device{}, ErrUserDisabled
	}

	var d model.Device
	err = tx.QueryRow(ctx, `
		SELECT user_id, device_id, name, platform, app_version, last_ip, last_seen_at, revoked, created_at, generation
		FROM devices WHERE user_id = $1 AND device_id = $2
	`, cur.UserID, cur.DeviceID).Scan(&d.UserID, &d.DeviceID, &d.Name, &d.Platform, &d.AppVersion, &d.LastIP, &d.LastSeenAt, &d.Revoked, &d.CreatedAt, &d.Generation)
	if err != nil {
		return model.User{}, model.Device{}, err
	}
	if d.Revoked {
		return model.User{}, model.Device{}, ErrDeviceRevoked
	}

	if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET rotated_at = $2 WHERE id = $1`, cur.ID, now); err != nil {
		return model.User{}, model.Device{}, err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO refresh_tokens (id, user_id, device_id, family_id, token_hash, expires_at, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7)
	`, nextToken.ID, cur.UserID, cur.DeviceID, cur.FamilyID, nextToken.TokenHash, nextToken.ExpiresAt, now); err != nil {
		return model.User{}, model.Device{}, err
	}
	if _, err := tx.Exec(ctx, `UPDATE devices SET last_seen_at = $3 WHERE user_id = $1 AND device_id = $2`, cur.UserID, cur.DeviceID, now); err != nil {
		return model.User{}, model.Device{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return model.User{}, model.Device{}, err
	}
	d.LastSeenAt = now
	d.LastSeenMs = now.UnixMilli()
	return u, d, nil
}

func (s *PostgresStore) GetSyncState(ctx context.Context, userID string) (model.SyncState, error) {
	var st model.SyncState
	var vaultBytes []byte
	err := s.pool.QueryRow(ctx, `
		SELECT user_id, schema_version, revision, payload_json, vault_json, updated_by_device, updated_at
		FROM sync_states WHERE user_id = $1
	`, userID).Scan(&st.UserID, &st.SchemaVersion, &st.Revision, &st.PayloadJSON, &vaultBytes, &st.UpdatedByDevice, &st.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.SyncState{
			UserID:        userID,
			SchemaVersion: model.MaxSchemaVersion,
			Revision:      0,
			PayloadJSON:   model.DefaultEmptySyncPayload(),
			UpdatedAtMs:   0,
		}, nil
	}
	if err != nil {
		return model.SyncState{}, err
	}
	if len(vaultBytes) > 0 && string(vaultBytes) != "null" {
		st.VaultJSON = json.RawMessage(vaultBytes)
	}
	st.UpdatedAtMs = st.UpdatedAt.UnixMilli()
	return st, nil
}

func (s *PostgresStore) SaveSyncState(ctx context.Context, params SaveSyncParams) (model.SyncState, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return model.SyncState{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	if _, err := tx.Exec(ctx, `SELECT id FROM users WHERE id = $1 FOR NO KEY UPDATE`, params.UserID); err != nil {
		return model.SyncState{}, err
	}

	var cur model.SyncState
	var curVault []byte
	err = tx.QueryRow(ctx, `
		SELECT user_id, schema_version, revision, payload_json, vault_json, updated_by_device, updated_at
		FROM sync_states WHERE user_id = $1 FOR UPDATE
	`, params.UserID).Scan(&cur.UserID, &cur.SchemaVersion, &cur.Revision, &cur.PayloadJSON, &curVault, &cur.UpdatedByDevice, &cur.UpdatedAt)
	exists := true
	if errors.Is(err, pgx.ErrNoRows) {
		exists = false
		cur = model.SyncState{
			UserID:        params.UserID,
			SchemaVersion: model.MaxSchemaVersion,
			Revision:      0,
			PayloadJSON:   model.DefaultEmptySyncPayload(),
		}
	} else if err != nil {
		return model.SyncState{}, err
	}
	if len(curVault) > 0 && string(curVault) != "null" {
		cur.VaultJSON = json.RawMessage(curVault)
	}
	if exists {
		cur.UpdatedAtMs = cur.UpdatedAt.UnixMilli()
	}

	if params.ExpectedRevision != nil && *params.ExpectedRevision != cur.Revision {
		return cur, ErrRevisionConflict
	}

	if params.PreserveVault {
		params.VaultJSON = cur.VaultJSON
	}
	nextRev := cur.Revision + 1
	updatedPayload, err := prepareSyncPayload(params, cur.PayloadJSON, nextRev)
	if err != nil {
		return model.SyncState{}, err
	}
	var vaultParam any
	if len(params.VaultJSON) > 0 && strings.TrimSpace(string(params.VaultJSON)) != "null" {
		vaultParam = string(params.VaultJSON)
	}

	if !exists {
		_, err = tx.Exec(ctx, `
			INSERT INTO sync_states (user_id, schema_version, revision, payload_json, vault_json, updated_by_device, updated_at)
			VALUES ($1, $2, $3, $4::jsonb, $5::jsonb, $6, $7)
		`, params.UserID, params.SchemaVersion, nextRev, string(updatedPayload), vaultParam, params.DeviceID, params.Now)
	} else {
		_, err = tx.Exec(ctx, `
			UPDATE sync_states
			SET schema_version = $2, revision = $3, payload_json = $4::jsonb, vault_json = $5::jsonb, updated_by_device = $6, updated_at = $7
			WHERE user_id = $1
		`, params.UserID, params.SchemaVersion, nextRev, string(updatedPayload), vaultParam, params.DeviceID, params.Now)
	}
	if err != nil {
		return model.SyncState{}, err
	}

	if _, err := tx.Exec(ctx, `
		INSERT INTO sync_snapshots (user_id, revision, schema_version, payload_json, vault_json, device_id, created_at)
		VALUES ($1, $2, $3, $4::jsonb, $5::jsonb, $6, $7)
	`, params.UserID, nextRev, params.SchemaVersion, string(updatedPayload), vaultParam, params.DeviceID, params.Now); err != nil {
		return model.SyncState{}, err
	}

	if params.MaxSnapshots > 0 {
		if _, err := tx.Exec(ctx, `
			DELETE FROM sync_snapshots
			WHERE user_id = $1 AND id NOT IN (
				SELECT id FROM sync_snapshots WHERE user_id = $1 ORDER BY revision DESC LIMIT $2
			)
		`, params.UserID, params.MaxSnapshots); err != nil {
			return model.SyncState{}, err
		}
	}

	if err := tx.Commit(ctx); err != nil {
		return model.SyncState{}, err
	}
	return model.SyncState{
		UserID:          params.UserID,
		SchemaVersion:   params.SchemaVersion,
		Revision:        nextRev,
		PayloadJSON:     updatedPayload,
		VaultJSON:       params.VaultJSON,
		UpdatedByDevice: params.DeviceID,
		UpdatedAt:       params.Now,
		UpdatedAtMs:     params.Now.UnixMilli(),
	}, nil
}

func (s *PostgresStore) ListSyncSnapshots(ctx context.Context, userID string, limit int) ([]model.SyncSnapshot, error) {
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	rows, err := s.pool.Query(ctx, `
		SELECT id, user_id, revision, schema_version, device_id, created_at, vault_json IS NOT NULL AND vault_json <> 'null'::jsonb
		FROM sync_snapshots WHERE user_id = $1
		ORDER BY revision DESC LIMIT $2
	`, userID, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.SyncSnapshot, 0)
	for rows.Next() {
		var sn model.SyncSnapshot
		if err := rows.Scan(&sn.ID, &sn.UserID, &sn.Revision, &sn.SchemaVersion, &sn.DeviceID, &sn.CreatedAt, &sn.HasVault); err != nil {
			return nil, err
		}
		sn.CreatedAtMs = sn.CreatedAt.UnixMilli()
		out = append(out, sn)
	}
	return out, rows.Err()
}

func (s *PostgresStore) RollbackSyncState(ctx context.Context, userID string, targetRevision int64, deviceID string, maxSnapshots int, now time.Time) (model.SyncState, error) {
	var schemaVersion int
	var payloadJSON []byte
	var vaultJSON []byte
	err := s.pool.QueryRow(ctx, `
		SELECT schema_version, payload_json, vault_json
		FROM sync_snapshots WHERE user_id = $1 AND revision = $2
	`, userID, targetRevision).Scan(&schemaVersion, &payloadJSON, &vaultJSON)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.SyncState{}, ErrNotFound
	}
	if err != nil {
		return model.SyncState{}, err
	}
	var vaultRaw json.RawMessage
	if len(vaultJSON) > 0 && string(vaultJSON) != "null" {
		vaultRaw = json.RawMessage(vaultJSON)
	}
	return s.SaveSyncState(ctx, SaveSyncParams{
		rollback:      true,
		UserID:        userID,
		DeviceID:      deviceID,
		SchemaVersion: schemaVersion,
		PayloadJSON:   json.RawMessage(payloadJSON),
		VaultJSON:     vaultRaw,
		MaxSnapshots:  maxSnapshots,
		Now:           now,
	})
}

func (s *PostgresStore) LatestRelease(ctx context.Context, platform string) (model.AppRelease, error) {
	var r model.AppRelease
	var assetsRaw []byte
	err := s.pool.QueryRow(ctx, `
		SELECT id, platform, version_name, version_code, release_notes, assets_json, published, created_at
		FROM app_releases WHERE platform = $1 AND published = TRUE
		ORDER BY version_code DESC, id DESC LIMIT 1
	`, platform).Scan(&r.ID, &r.Platform, &r.VersionName, &r.VersionCode, &r.ReleaseNotes, &assetsRaw, &r.Published, &r.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.AppRelease{}, ErrNotFound
	}
	if err != nil {
		return model.AppRelease{}, err
	}
	_ = json.Unmarshal(assetsRaw, &r.Assets)
	return r, nil
}

func (s *PostgresStore) ListReleases(ctx context.Context, platform string, limit int) ([]model.AppRelease, error) {
	if limit <= 0 || limit > 100 {
		limit = 30
	}
	var rows pgx.Rows
	var err error
	if platform != "" {
		rows, err = s.pool.Query(ctx, `
			SELECT id, platform, version_name, version_code, release_notes, assets_json, published, created_at
			FROM app_releases WHERE platform = $1 ORDER BY version_code DESC, id DESC LIMIT $2
		`, platform, limit)
	} else {
		rows, err = s.pool.Query(ctx, `
			SELECT id, platform, version_name, version_code, release_notes, assets_json, published, created_at
			FROM app_releases ORDER BY created_at DESC LIMIT $1
		`, limit)
	}
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.AppRelease, 0)
	for rows.Next() {
		var r model.AppRelease
		var assetsRaw []byte
		if err := rows.Scan(&r.ID, &r.Platform, &r.VersionName, &r.VersionCode, &r.ReleaseNotes, &assetsRaw, &r.Published, &r.CreatedAt); err != nil {
			return nil, err
		}
		_ = json.Unmarshal(assetsRaw, &r.Assets)
		out = append(out, r)
	}
	return out, rows.Err()
}

func (s *PostgresStore) UpsertRelease(ctx context.Context, rel model.AppRelease) (model.AppRelease, error) {
	return upsertRelease(ctx, s.pool, rel)
}

func (s *PostgresStore) UpsertReleases(ctx context.Context, releases []model.AppRelease) ([]model.AppRelease, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return nil, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	saved := make([]model.AppRelease, 0, len(releases))
	for _, rel := range releases {
		row, err := upsertRelease(ctx, tx, rel)
		if err != nil {
			return nil, err
		}
		saved = append(saved, row)
	}
	if err := tx.Commit(ctx); err != nil {
		return nil, err
	}
	return saved, nil
}

func upsertRelease(ctx context.Context, db interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}, rel model.AppRelease) (model.AppRelease, error) {
	assetsBytes, err := json.Marshal(rel.Assets)
	if err != nil {
		return model.AppRelease{}, err
	}
	err = db.QueryRow(ctx, `
		INSERT INTO app_releases (platform, version_name, version_code, release_notes, assets_json, published, created_at)
		VALUES ($1, $2, $3, $4, $5::jsonb, $6, $7)
		ON CONFLICT (platform, version_name) DO UPDATE SET
			version_code = EXCLUDED.version_code,
			release_notes = EXCLUDED.release_notes,
			assets_json = EXCLUDED.assets_json,
			published = EXCLUDED.published
		RETURNING id, created_at
	`, rel.Platform, rel.VersionName, rel.VersionCode, rel.ReleaseNotes, string(assetsBytes), rel.Published, rel.CreatedAt).Scan(&rel.ID, &rel.CreatedAt)
	return rel, err
}

func (s *PostgresStore) LatestPolicyBundle(ctx context.Context) (model.PolicyBundle, error) {
	var b model.PolicyBundle
	err := s.pool.QueryRow(ctx, `
		SELECT id, version, sha256, download_url, notes, published, created_at
		FROM policy_bundles WHERE published = TRUE
		ORDER BY created_at DESC, id DESC LIMIT 1
	`).Scan(&b.ID, &b.Version, &b.SHA256, &b.DownloadURL, &b.Notes, &b.Published, &b.CreatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.PolicyBundle{}, ErrNotFound
	}
	return b, err
}

func (s *PostgresStore) CreatePolicyBundle(ctx context.Context, bundle model.PolicyBundle) (model.PolicyBundle, error) {
	err := s.pool.QueryRow(ctx, `
		INSERT INTO policy_bundles (version, sha256, download_url, notes, published, created_at)
		VALUES ($1, $2, $3, $4, $5, $6)
		RETURNING id, created_at
	`, bundle.Version, bundle.SHA256, bundle.DownloadURL, bundle.Notes, bundle.Published, bundle.CreatedAt).Scan(&bundle.ID, &bundle.CreatedAt)
	if isUniqueViolation(err) {
		return model.PolicyBundle{}, ErrAlreadyExists
	}
	return bundle, err
}

func (s *PostgresStore) CreateInvite(ctx context.Context, invite model.InviteCode) (model.InviteCode, error) {
	_, err := s.pool.Exec(ctx, `
		INSERT INTO invite_codes (code, created_by, max_uses, used_count, expires_at, revoked, note, created_at)
		VALUES ($1, $2, $3, 0, $4, FALSE, $5, $6)
	`, invite.Code, invite.CreatedBy, invite.MaxUses, invite.ExpiresAt, invite.Note, invite.CreatedAt)
	if isUniqueViolation(err) {
		return model.InviteCode{}, ErrAlreadyExists
	}
	return invite, err
}

func (s *PostgresStore) ListInvites(ctx context.Context, limit, offset int) ([]model.InviteCode, error) {
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	rows, err := s.pool.Query(ctx, `
		SELECT code, created_by, max_uses, used_count, expires_at, revoked, note, created_at
		FROM invite_codes ORDER BY created_at DESC LIMIT $1 OFFSET $2
	`, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.InviteCode, 0)
	for rows.Next() {
		var inv model.InviteCode
		if err := rows.Scan(&inv.Code, &inv.CreatedBy, &inv.MaxUses, &inv.UsedCount, &inv.ExpiresAt, &inv.Revoked, &inv.Note, &inv.CreatedAt); err != nil {
			return nil, err
		}
		out = append(out, inv)
	}
	return out, rows.Err()
}

func (s *PostgresStore) RevokeInvite(ctx context.Context, code string) error {
	tag, err := s.pool.Exec(ctx, `UPDATE invite_codes SET revoked = TRUE WHERE code = $1`, strings.ToUpper(strings.TrimSpace(code)))
	if err != nil {
		return err
	}
	if tag.RowsAffected() == 0 {
		return ErrNotFound
	}
	return nil
}

func (s *PostgresStore) ListUsers(ctx context.Context, query string, limit, offset int) ([]model.User, error) {
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	q := "%" + strings.ToLower(strings.TrimSpace(query)) + "%"
	rows, err := s.pool.Query(ctx, `
		SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
		FROM users
		WHERE ($1 = '%%' OR email LIKE $1 OR LOWER(username) LIKE $1)
		ORDER BY created_at DESC LIMIT $2 OFFSET $3
	`, q, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.User, 0)
	for rows.Next() {
		var u model.User
		var providersRaw string
		if err := rows.Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt); err != nil {
			return nil, err
		}
		u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
		out = append(out, u)
	}
	return out, rows.Err()
}

func (s *PostgresStore) UpdateUser(ctx context.Context, userID string, patch UserPatch, now time.Time) (model.User, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return model.User{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var u model.User
	var providersRaw string
	err = tx.QueryRow(ctx, `
		SELECT id, email, username, avatar_url, password_hash, password_set, oauth_providers, role, disabled, invited_by_code, created_at, updated_at
		FROM users WHERE id = $1 FOR NO KEY UPDATE
	`, userID).Scan(&u.ID, &u.Email, &u.Username, &u.AvatarURL, &u.PasswordHash, &u.PasswordSet, &providersRaw, &u.Role, &u.Disabled, &u.InvitedByCode, &u.CreatedAt, &u.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.User{}, ErrNotFound
	}
	if err != nil {
		return model.User{}, err
	}
	u.OAuthProviders = model.DecodeOAuthProviders(providersRaw)
	revokeSessions := false
	if patch.Disabled != nil {
		u.Disabled = *patch.Disabled
		if u.Disabled {
			revokeSessions = true
		}
	}
	if patch.Role != nil && (*patch.Role == model.RoleUser || *patch.Role == model.RoleAdmin) {
		u.Role = *patch.Role
	}
	if patch.PasswordHash != nil {
		u.PasswordHash = *patch.PasswordHash
		u.PasswordSet = true
		revokeSessions = true
	}
	if patch.AvatarURL != nil && !u.Disabled {
		u.AvatarURL = *patch.AvatarURL
	}
	if patch.AddOAuthProvider != nil && !u.Disabled {
		u.OAuthProviders = model.MergeOAuthProviders(u.OAuthProviders, *patch.AddOAuthProvider)
	}
	u.UpdatedAt = now
	if _, err := tx.Exec(ctx, `
		UPDATE users SET disabled = $2, role = $3, password_hash = $4, password_set = $5, oauth_providers = $6, avatar_url = $7, updated_at = $8 WHERE id = $1
	`, u.ID, u.Disabled, u.Role, u.PasswordHash, u.PasswordSet, model.EncodeOAuthProviders(u.OAuthProviders), u.AvatarURL, u.UpdatedAt); err != nil {
		return model.User{}, err
	}
	if revokeSessions {
		if _, err := tx.Exec(ctx, `UPDATE devices SET revoked = TRUE WHERE user_id = $1`, u.ID); err != nil {
			return model.User{}, err
		}
		if _, err := tx.Exec(ctx, `UPDATE refresh_tokens SET revoked_at = $2 WHERE user_id = $1 AND revoked_at IS NULL`, u.ID, now); err != nil {
			return model.User{}, err
		}
	}
	if err := tx.Commit(ctx); err != nil {
		return model.User{}, err
	}
	return u, nil
}

func (s *PostgresStore) GetAdminStats(ctx context.Context) (model.AdminStats, error) {
	var st model.AdminStats
	err := s.pool.QueryRow(ctx, `
		SELECT
			(SELECT COUNT(*) FROM users),
			(SELECT COUNT(*) FROM users WHERE disabled = FALSE),
			(SELECT COUNT(*) FROM devices WHERE revoked = FALSE),
			(SELECT COUNT(*) FROM invite_codes WHERE revoked = FALSE AND used_count < max_uses AND (expires_at IS NULL OR expires_at > NOW())),
			(SELECT COUNT(*) FROM sync_states WHERE revision > 0)
	`).Scan(&st.TotalUsers, &st.ActiveUsers, &st.ActiveDevices, &st.ActiveInviteCodes, &st.SyncedAccounts)
	return st, err
}

func (s *PostgresStore) GetServerSettings(ctx context.Context, defaultRequireInvite bool) (model.ServerSettings, error) {
	var requireInvite bool
	var updatedAt time.Time
	err := s.pool.QueryRow(ctx, `
		SELECT require_invite, updated_at
		FROM server_settings WHERE id = 1
	`).Scan(&requireInvite, &updatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return model.ServerSettings{RequireInvite: defaultRequireInvite}, nil
	}
	if err != nil {
		return model.ServerSettings{}, err
	}
	return model.ServerSettings{
		RequireInvite: requireInvite,
		UpdatedAt:     &updatedAt,
	}, nil
}

func (s *PostgresStore) UpdateServerSettings(ctx context.Context, requireInvite bool, now time.Time) (model.ServerSettings, error) {
	var t time.Time
	err := s.pool.QueryRow(ctx, `
		INSERT INTO server_settings (id, require_invite, updated_at)
		VALUES (1, $1, $2)
		ON CONFLICT (id) DO UPDATE SET
			require_invite = EXCLUDED.require_invite,
			updated_at = EXCLUDED.updated_at
		RETURNING updated_at
	`, requireInvite, now.UTC()).Scan(&t)
	if err != nil {
		return model.ServerSettings{}, err
	}
	return model.ServerSettings{
		RequireInvite: requireInvite,
		UpdatedAt:     &t,
	}, nil
}

func (s *PostgresStore) ListAnnouncements(ctx context.Context, activeOnly bool) ([]model.Announcement, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT id, title, body, level, active, created_at, updated_at
		FROM announcements
		WHERE ($1 = FALSE OR active = TRUE)
		ORDER BY updated_at DESC, id DESC
		LIMIT CASE WHEN $1 THEN 100 ELSE NULL END
	`, activeOnly)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.Announcement, 0)
	for rows.Next() {
		var a model.Announcement
		if err := rows.Scan(&a.ID, &a.Title, &a.Body, &a.Level, &a.Active, &a.CreatedAt, &a.UpdatedAt); err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, rows.Err()
}

func (s *PostgresStore) UpsertAnnouncement(ctx context.Context, item model.Announcement, expected *time.Time) (model.Announcement, error) {
	var out model.Announcement
	if expected != nil {
		err := s.pool.QueryRow(ctx, `
			UPDATE announcements SET title = $2, body = $3, level = $4, active = $5,
				updated_at = GREATEST($6, updated_at + INTERVAL '1 microsecond')
			WHERE id = $1 AND updated_at = $7
			RETURNING id, title, body, level, active, created_at, updated_at
		`, item.ID, item.Title, item.Body, item.Level, item.Active, item.UpdatedAt, *expected).
			Scan(&out.ID, &out.Title, &out.Body, &out.Level, &out.Active, &out.CreatedAt, &out.UpdatedAt)
		if errors.Is(err, pgx.ErrNoRows) {
			return model.Announcement{}, ErrRevisionConflict
		}
		return out, err
	}
	err := s.pool.QueryRow(ctx, `
		INSERT INTO announcements (id, title, body, level, active, created_at, updated_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7)
		ON CONFLICT (id) DO UPDATE SET
			title = EXCLUDED.title,
			body = EXCLUDED.body,
			level = EXCLUDED.level,
			active = EXCLUDED.active,
			updated_at = GREATEST(EXCLUDED.updated_at, announcements.updated_at + INTERVAL '1 microsecond')
		RETURNING id, title, body, level, active, created_at, updated_at
	`, item.ID, item.Title, item.Body, item.Level, item.Active, item.CreatedAt, item.UpdatedAt).
		Scan(&out.ID, &out.Title, &out.Body, &out.Level, &out.Active, &out.CreatedAt, &out.UpdatedAt)
	return out, err
}

func (s *PostgresStore) DeleteAnnouncement(ctx context.Context, id string, expected *time.Time) error {
	tag, err := s.pool.Exec(ctx, `DELETE FROM announcements WHERE id = $1 AND ($2::timestamptz IS NULL OR updated_at = $2)`, id, expected)
	if err != nil {
		return err
	}
	if tag.RowsAffected() == 0 {
		if expected != nil {
			return ErrRevisionConflict
		}
		return ErrNotFound
	}
	return nil
}

func (s *PostgresStore) AppendAuditLog(ctx context.Context, entry model.AuditLog) error {
	detail := "{}"
	if len(entry.Detail) > 0 {
		detail = string(entry.Detail)
	}
	_, err := s.pool.Exec(ctx, `
		INSERT INTO audit_logs (actor_user_id, actor_role, action, target_type, target_id, ip_address, detail_json, created_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7::jsonb, $8)
	`, entry.ActorUserID, entry.ActorRole, entry.Action, entry.TargetType, entry.TargetID, entry.IPAddress, detail, entry.CreatedAt)
	return err
}

func (s *PostgresStore) ListAuditLogs(ctx context.Context, filter AuditFilter) ([]model.AuditLog, error) {
	limit := filter.Limit
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	actionPrefix := strings.HasSuffix(filter.Action, ".")
	rows, err := s.pool.Query(ctx, `
		SELECT a.id, a.actor_user_id, COALESCE(au.username, ''), a.actor_role, a.action, a.target_type, a.target_id,
			COALESCE(
				CASE
					WHEN a.target_type = 'user' THEN tu.username
					WHEN a.target_type = 'announcement' THEN ta.title
					ELSE ''
				END,
				''
			),
			a.ip_address, a.detail_json, a.created_at
		FROM audit_logs a
		LEFT JOIN users au ON au.id = a.actor_user_id
		LEFT JOIN users tu ON a.target_type = 'user' AND tu.id = a.target_id
		LEFT JOIN announcements ta ON a.target_type = 'announcement' AND ta.id = a.target_id
		WHERE ($1 = '' OR a.actor_user_id = $1)
		  AND ($2 = '' OR ($3 = TRUE AND starts_with(a.action, $2)) OR ($3 = FALSE AND a.action = $2))
		ORDER BY a.id DESC LIMIT $4 OFFSET $5
	`, filter.ActorUserID, filter.Action, actionPrefix, limit, filter.Offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]model.AuditLog, 0)
	for rows.Next() {
		var l model.AuditLog
		var detail []byte
		if err := rows.Scan(&l.ID, &l.ActorUserID, &l.ActorUsername, &l.ActorRole, &l.Action, &l.TargetType, &l.TargetID, &l.TargetLabel, &l.IPAddress, &detail, &l.CreatedAt); err != nil {
			return nil, err
		}
		l.Detail = json.RawMessage(detail)
		out = append(out, l)
	}
	return out, rows.Err()
}

func prepareSyncPayload(params SaveSyncParams, current json.RawMessage, revision int64) (json.RawMessage, error) {
	raw, schemaVersion, updatedAtMs := params.PayloadJSON, params.SchemaVersion, params.Now.UnixMilli()
	var obj map[string]json.RawMessage
	if err := json.Unmarshal(raw, &obj); err != nil {
		return nil, err
	}
	if obj == nil {
		return nil, errors.New("sync payload must be an object")
	}
	if err := model.PrepareSyncFavorites(obj, current, params.rollback, params.DeviceID, updatedAtMs); err != nil {
		return nil, err
	}
	obj["schemaVersion"] = json.RawMessage(strconv.Itoa(schemaVersion))
	obj["revision"] = json.RawMessage(strconv.FormatInt(revision, 10))
	obj["updatedAtMs"] = json.RawMessage(strconv.FormatInt(updatedAtMs, 10))
	return json.Marshal(obj)
}
