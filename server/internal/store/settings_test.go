package store

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

func TestMemoryRegistrationSettings(t *testing.T) {
	checkRegistrationSettings(t, NewMemory())
}

func TestPostgresRegistrationSettings(t *testing.T) {
	dsn := os.Getenv("WISP_TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("WISP_TEST_DATABASE_URL")
	}
	cfg, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		t.Fatal(err)
	}
	// Isolate the singleton from any existing settings on the test server.
	cfg.MaxConns = 1
	cfg.MinConns = 0
	cfg.ConnConfig.RuntimeParams["search_path"] = "pg_temp"
	pool, err := pgxpool.NewWithConfig(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	if _, err := pool.Exec(t.Context(), `CREATE TEMP TABLE server_settings (
		id SMALLINT PRIMARY KEY, require_invite BOOLEAN NOT NULL, updated_at TIMESTAMPTZ NOT NULL
	)`); err != nil {
		t.Fatal(err)
	}
	checkRegistrationSettings(t, &PostgresStore{pool: pool})
}

func checkRegistrationSettings(t *testing.T, s Store) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	initial, err := s.GetServerSettings(ctx, false)
	if err != nil || initial.RequireInvite || initial.UpdatedAt != nil {
		t.Fatalf("initial: %+v, %v", initial, err)
	}
	now := time.Unix(1700000000, 123456789).UTC()
	updated, err := s.UpdateServerSettings(ctx, true, now)
	if err != nil || updated.UpdatedAt == nil {
		t.Fatalf("update: %+v, %v", updated, err)
	}
	// Simulate an admin update between the registration preflight and insert.
	_, err = s.RegisterUser(ctx, RegisterUserParams{RequireInvite: initial.RequireInvite, Now: now})
	if !errors.Is(err, ErrInvalidInvite) {
		t.Fatalf("registration used stale policy: %v", err)
	}
	storedTime := *updated.UpdatedAt
	*updated.UpdatedAt = time.Time{}
	for range 2 {
		got, err := s.GetServerSettings(ctx, false)
		if err != nil || !got.RequireInvite || got.UpdatedAt == nil || !got.UpdatedAt.Equal(storedTime) {
			t.Fatalf("snapshot changed: %+v, %v", got, err)
		}
		*got.UpdatedAt = time.Time{}
	}
}
