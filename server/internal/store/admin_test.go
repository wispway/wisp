package store

import (
	"context"
	"errors"
	"fmt"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/migrations"
)

func TestMemoryAdminUpdates(t *testing.T) {
	checkAdminUpdates(t, NewMemory())
}

func TestPostgresConcurrentUpgradeAndAdminUpdates(t *testing.T) {
	dsn := os.Getenv("WISP_TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("WISP_TEST_DATABASE_URL")
	}
	cfg, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
	defer cancel()
	schema := fmt.Sprintf("wisp_upgrade_%d", time.Now().UnixNano())
	cfg.ConnConfig.RuntimeParams["search_path"] = schema
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	if _, err := pool.Exec(ctx, `CREATE SCHEMA `+schema); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(context.Background(), `DROP SCHEMA `+schema+` CASCADE`)
	initial, err := migrations.FS.ReadFile("0001_initial_schema.sql")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, string(initial)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO users(id,email,username,password_hash) VALUES ('old','old@example.com','old','old');
		INSERT INTO devices(user_id, device_id, name, platform) VALUES ('old','phone','phone','android')`); err != nil {
		t.Fatal(err)
	}
	s := &PostgresStore{pool: pool}
	results := make(chan error, 4)
	for range cap(results) {
		go func() { results <- s.migrate(ctx) }()
	}
	for range cap(results) {
		if err := <-results; err != nil {
			t.Errorf("concurrent upgrade: %v", err)
		}
	}
	if u, err := s.GetUserByID(ctx, "old"); err != nil || u.AvatarURL != "" {
		t.Fatalf("legacy user: %v", err)
	}
	if d, err := s.GetDevice(ctx, "old", "phone"); err != nil || d.Generation != 0 {
		t.Fatalf("legacy device: %v", err)
	}
	checkAdminUpdates(t, s)
}

func checkAdminUpdates(t *testing.T, s Store) {
	t.Helper()
	ctx := t.Context()
	now := time.Now().UTC()
	u := model.User{ID: "a", Username: "alice", Email: "alice@example.com", PasswordHash: "first", Role: model.RoleUser}
	d := model.Device{UserID: u.ID, DeviceID: "d", Platform: "android", LastSeenAt: now}
	rt := model.RefreshToken{ID: "rt", UserID: u.ID, DeviceID: d.DeviceID, TokenHash: "rt", FamilyID: "family", ExpiresAt: now.Add(time.Hour), CreatedAt: now}
	if _, err := s.RegisterUser(ctx, RegisterUserParams{User: u, InitialDevice: d, RefreshToken: rt, Now: now}); err != nil {
		t.Fatal(err)
	}
	avatar := "https://lh3.googleusercontent.com/photo"
	if _, err := s.UpdateUser(ctx, u.ID, UserPatch{AvatarURL: &avatar}, now); err != nil {
		t.Fatal(err)
	}
	if got, err := s.FindUserByEmail(ctx, u.Email); err != nil || got.AvatarURL != avatar {
		t.Fatalf("avatar not persisted: %v", err)
	}
	if dev, err := s.GetDevice(ctx, u.ID, d.DeviceID); err != nil || dev.Revoked {
		t.Fatalf("avatar update revoked device: %v", err)
	}
	password := "second"
	if _, err := s.UpdateUser(ctx, u.ID, UserPatch{PasswordHash: &password}, now); err != nil {
		t.Fatal(err)
	}
	rt.ID, rt.TokenHash = "next", "next"
	if _, err := s.UpsertDeviceAndIssueRefresh(ctx, d, rt, u.PasswordHash); !errors.Is(err, ErrTokenInvalid) {
		t.Fatalf("stale login: %v", err)
	}
	if gen, err := s.UpsertDeviceAndIssueRefresh(ctx, d, rt, password); err != nil || gen != 1 {
		t.Fatalf("re-login generation %d: %v", gen, err)
	}
	rt.ID, rt.TokenHash = "rotated", "rotated"
	if user, dev, err := s.RotateRefreshToken(ctx, "next", rt, now); err != nil || dev.Generation != 1 || user.AvatarURL != avatar {
		t.Fatalf("rotation lost session metadata: %v", err)
	}
	log := model.AuditLog{ActorUserID: &u.ID, Action: "admin.user.update", TargetType: "user", TargetID: u.ID, CreatedAt: now}
	if err := s.AppendAuditLog(ctx, log); err != nil {
		t.Fatal(err)
	}
	for action, count := range map[string]int{"admin.user.": 1, "admin.user.update": 1, "admin.user": 0, "admin.%.": 0, "admin.use_.": 0} {
		logs, err := s.ListAuditLogs(ctx, AuditFilter{Action: action, Limit: 10})
		if err != nil || len(logs) != count || count == 1 && (logs[0].ActorUsername != u.Username || logs[0].TargetLabel != u.Username) {
			t.Errorf("filter %q: %v, %v", action, logs, err)
		}
	}

	ann := model.Announcement{ID: "notice", Title: "original", Body: "news", Level: "info", CreatedAt: now, UpdatedAt: now}
	first, err := s.UpsertAnnouncement(ctx, ann, nil)
	if err != nil {
		t.Fatal(err)
	}
	ann.Title = "edited"
	second, err := s.UpsertAnnouncement(ctx, ann, &first.UpdatedAt)
	if err != nil || !second.UpdatedAt.After(first.UpdatedAt) {
		t.Fatalf("edit: %v", err)
	}
	if _, err := s.UpsertAnnouncement(ctx, first, &first.UpdatedAt); !errors.Is(err, ErrRevisionConflict) {
		t.Fatalf("stale toggle: %v", err)
	}
	if err := s.DeleteAnnouncement(ctx, ann.ID, &first.UpdatedAt); !errors.Is(err, ErrRevisionConflict) {
		t.Fatalf("stale delete: %v", err)
	}
	if err := s.DeleteAnnouncement(ctx, ann.ID, &second.UpdatedAt); err != nil {
		t.Fatal(err)
	}
	if _, err := s.UpsertAnnouncement(ctx, second, &second.UpdatedAt); !errors.Is(err, ErrRevisionConflict) {
		t.Fatalf("resurrected deleted item: %v", err)
	}
}
