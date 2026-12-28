package store

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"os"
	"testing"
	"time"

	"github.com/wispway/wisp/server/internal/model"
)

func TestPostgresFirstSync(t *testing.T) {
	dsn := os.Getenv("WISP_TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("WISP_TEST_DATABASE_URL")
	}
	ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
	defer cancel()
	s, err := NewPostgres(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	now := time.Now().UTC()
	id := fmt.Sprintf("test_%d", now.UnixNano())
	created, err := s.EnsureBootstrapAdmin(ctx, model.User{ID: id, Email: id + "@example.test", Username: id, CreatedAt: now})
	if err != nil || !created {
		t.Fatalf("create fixture: %v", err)
	}
	defer s.pool.Exec(context.Background(), `DELETE FROM users WHERE id=$1`, id)
	expected := int64(0)
	params := SaveSyncParams{
		UserID: id, DeviceID: "phone", SchemaVersion: 2, ExpectedRevision: &expected,
		PayloadJSON: []byte(`{"updatedAtMs":0,"windowsAppPolicies":[{"id":"app","updatedAtMs":9007199254740993,"value":"DIRECT"}]}`),
		VaultJSON:   []byte(`{"version":1}`), MaxSnapshots: 2, Now: now,
	}
	start := make(chan struct{})
	results := make(chan error, 12)
	for range cap(results) {
		go func() {
			<-start
			state, err := s.SaveSyncState(ctx, params)
			if (err == nil || errors.Is(err, ErrRevisionConflict)) && (state.Revision != 1 || len(state.VaultJSON) == 0) {
				err = fmt.Errorf("unexpected revision or missing vault: %d", state.Revision)
			}
			results <- err
		}()
	}
	close(start)
	writes := 0
	for range cap(results) {
		if err := <-results; err == nil {
			writes++
		} else if !errors.Is(err, ErrRevisionConflict) {
			t.Errorf("unexpected write result: %v", err)
		}
	}
	if writes != 1 {
		t.Fatalf("writes: %d", writes)
	}
	state, err := s.GetSyncState(ctx, id)
	if err != nil || !bytes.Contains(state.PayloadJSON, []byte("9007199254740993")) {
		t.Errorf("timestamp not preserved: %s %v", state.PayloadJSON, err)
	}
	params.ExpectedRevision = nil
	params.VaultJSON = nil
	if _, err := s.SaveSyncState(ctx, params); err != nil {
		t.Fatal(err)
	}
	restored, err := s.RollbackSyncState(ctx, id, 1, "phone", 2, now)
	if err != nil || restored.Revision != 3 || len(restored.VaultJSON) == 0 {
		t.Fatalf("rollback: %v %v", restored, err)
	}
	snaps, err := s.ListSyncSnapshots(ctx, id, 10)
	if err != nil || len(snaps) != 2 || snaps[0].Revision != 3 || snaps[1].Revision != 2 || !snaps[0].HasVault || snaps[1].HasVault {
		t.Fatalf("snapshots: %v %v", snaps, err)
	}
}

func TestMemorySyncResultsDoNotAliasHistory(t *testing.T) {
	s := NewMemory()
	params := SaveSyncParams{UserID: "u", PayloadJSON: []byte(`{"test":true}`), VaultJSON: []byte(`{"test":true}`), SchemaVersion: 2, Now: time.Now()}
	saved, err := s.SaveSyncState(t.Context(), params)
	if err != nil {
		t.Fatal(err)
	}
	got, _ := s.GetSyncState(t.Context(), "u")
	old := int64(0)
	params.ExpectedRevision = &old
	conflict, err := s.SaveSyncState(t.Context(), params)
	if !errors.Is(err, ErrRevisionConflict) {
		t.Fatal(err)
	}
	for _, st := range []model.SyncState{saved, got, conflict} {
		st.PayloadJSON[0] = 'X'
		st.VaultJSON[0] = 'X'
	}
	restored, err := s.RollbackSyncState(t.Context(), "u", 1, "dev", 2, time.Now())
	if err != nil || !bytes.Equal(restored.VaultJSON, params.VaultJSON) {
		t.Fatalf("corrupted history: %v", err)
	}
}

func TestStaleLogoutCannotRevokeReactivatedDevice(t *testing.T) {
	ctx := t.Context()
	s := NewMemory()
	now := time.Now()
	_, err := s.EnsureBootstrapAdmin(ctx, model.User{ID: "u", Email: "u@example.test", Username: "u", CreatedAt: now})
	if err != nil {
		t.Fatal(err)
	}
	d := model.Device{UserID: "u", DeviceID: "phone"}
	token := model.RefreshToken{UserID: "u", DeviceID: "phone", TokenHash: "old", ExpiresAt: now.Add(time.Hour)}
	g, err := s.UpsertDeviceAndIssueRefresh(ctx, d, token, "")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.RevokeDevice(ctx, "u", "phone", &g, now); err != nil {
		t.Fatal(err)
	}
	token.TokenHash = "new"
	if _, err := s.UpsertDeviceAndIssueRefresh(ctx, d, token, ""); err != nil {
		t.Fatal(err)
	}
	if err := s.RevokeDevice(ctx, "u", "phone", &g, now); !errors.Is(err, ErrNotFound) {
		t.Fatal(err)
	}
	if _, _, err := s.RotateRefreshToken(ctx, "new", model.RefreshToken{TokenHash: "next"}, now); err != nil {
		t.Fatal(err)
	}
}
