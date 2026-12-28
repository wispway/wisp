package api_test

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/wispway/wisp/server/internal/api"
	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

type testHarness struct {
	t   *testing.T
	st  *store.MemoryStore
	srv *httptest.Server
	mu  sync.Mutex
	now time.Time
}

func newHarness(t *testing.T, requireInvite bool) *testHarness {
	t.Helper()
	st := store.NewMemory()
	h := &testHarness{
		t:   t,
		st:  st,
		now: time.Date(2026, 12, 27, 12, 0, 0, 0, time.UTC),
	}

	adminHash, err := crypto.HashPassword("AdminPass123!")
	if err != nil {
		t.Fatalf("hash admin password: %v", err)
	}
	_, err = st.EnsureBootstrapAdmin(context.Background(), model.User{
		ID:           "usr_admin_boot",
		Email:        "admin@wisp.local",
		Username:     "admin",
		PasswordHash: adminHash,
		Role:         model.RoleAdmin,
		CreatedAt:    h.now,
		UpdatedAt:    h.now,
	})
	if err != nil {
		t.Fatalf("bootstrap admin: %v", err)
	}

	cfg := config.Config{
		ListenAddr:       ":0",
		JWTSecret:        []byte("0123456789abcdef0123456789abcdef_wisp_test_secret"),
		AccessTTL:        15 * time.Minute,
		RefreshTTL:       30 * 24 * time.Hour,
		RequireInvite:    requireInvite,
		MaxSnapshots:     5,
		MaxSyncBodyBytes: 2 * 1024 * 1024,
	}
	s := api.NewServer(cfg, st, nil, api.Options{
		NowFn: func() time.Time {
			h.mu.Lock()
			defer h.mu.Unlock()
			return h.now
		},
		AuthLimiter:    middleware.NewRateLimiter(1000, time.Minute, 1000),
		GeneralLimiter: middleware.NewRateLimiter(1000, time.Minute, 1000),
	})
	h.srv = httptest.NewServer(s.Handler())
	t.Cleanup(h.srv.Close)
	return h
}

func (h *testHarness) advance(d time.Duration) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.now = h.now.Add(d)
}

func (h *testHarness) doJSON(method, path, token string, body any) (int, map[string]any) {
	h.t.Helper()
	var buf bytes.Buffer
	if body != nil {
		if err := json.NewEncoder(&buf).Encode(body); err != nil {
			h.t.Fatalf("encode request: %v", err)
		}
	}
	req, err := http.NewRequest(method, h.srv.URL+path, &buf)
	if err != nil {
		h.t.Fatalf("new request: %v", err)
	}
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		h.t.Fatalf("http %s %s: %v", method, path, err)
	}
	defer resp.Body.Close()

	var out map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func (h *testHarness) loginAdmin() string {
	code, resp := h.doJSON("POST", "/v1/auth/login", "", map[string]any{
		"email":      "admin@wisp.local",
		"password":   "AdminPass123!",
		"deviceId":   "dev_admin_1",
		"deviceName": "Admin Workstation",
		"platform":   "windows",
		"appVersion": "2.3.0",
	})
	if code != http.StatusOK {
		h.t.Fatalf("admin login expected 200, got %d: %v", code, resp)
	}
	return resp["token"].(string)
}

func TestInviteRegistrationAndAuthLifecycle(t *testing.T) {
	h := newHarness(t, true)

	// 1. Health checks
	code, _ := h.doJSON("GET", "/healthz", "", nil)
	if code != http.StatusOK {
		t.Fatalf("healthz got %d", code)
	}
	code, _ = h.doJSON("GET", "/readyz", "", nil)
	if code != http.StatusOK {
		t.Fatalf("readyz got %d", code)
	}

	// 2. Register without invite code -> 403
	code, _ = h.doJSON("POST", "/v1/auth/register", "", map[string]any{
		"email":    "alice@example.com",
		"password": "Password123!",
	})
	if code != http.StatusForbidden {
		t.Fatalf("register without invite expected 403, got %d", code)
	}

	// 3. Admin creates 1 single-use invite
	adminToken := h.loginAdmin()
	code, invResp := h.doJSON("POST", "/admin/invites", adminToken, map[string]any{
		"count":          1,
		"maxUses":        1,
		"expiresInHours": 24,
		"note":           "beta user",
	})
	if code != http.StatusCreated {
		t.Fatalf("create invite expected 201, got %d: %v", code, invResp)
	}
	invites := invResp["invites"].([]any)
	inviteCode := invites[0].(map[string]any)["code"].(string)

	// 4. Alice registers with valid invite code
	code, regResp := h.doJSON("POST", "/v1/auth/register", "", map[string]any{
		"email":      "Alice@Example.com",
		"username":   "alice_wisp",
		"password":   "Password123!",
		"inviteCode": inviteCode,
		"deviceId":   "dev_pixel_9",
		"deviceName": "Pixel 9",
		"platform":   "android",
		"appVersion": "2.3.0",
	})
	if code != http.StatusCreated {
		t.Fatalf("register expected 201, got %d: %v", code, regResp)
	}
	if regResp["email"] != "alice@example.com" {
		t.Fatalf("expected normalized email, got %v", regResp["email"])
	}
	access1 := regResp["token"].(string)
	refresh1 := regResp["refreshToken"].(string)

	// 5. Exhausted single-use invite rejected for Bob
	code, _ = h.doJSON("POST", "/v1/auth/register", "", map[string]any{
		"email":      "bob@example.com",
		"password":   "Password123!",
		"inviteCode": inviteCode,
	})
	if code != http.StatusForbidden {
		t.Fatalf("reusing exhausted invite expected 403, got %d", code)
	}

	// 6. Regular user blocked from /admin/*
	code, _ = h.doJSON("GET", "/admin/stats", access1, nil)
	if code != http.StatusForbidden {
		t.Fatalf("non-admin /admin/stats expected 403, got %d", code)
	}

	// 7. Access token expires after 16m, refresh rotates cleanly
	h.advance(16 * time.Minute)
	code, _ = h.doJSON("GET", "/v1/account/me", access1, nil)
	if code != http.StatusUnauthorized {
		t.Fatalf("expired access token expected 401, got %d", code)
	}
	code, refResp := h.doJSON("POST", "/v1/auth/refresh", "", map[string]any{
		"refreshToken": refresh1,
	})
	if code != http.StatusOK {
		t.Fatalf("refresh expected 200, got %d: %v", code, refResp)
	}
	access2 := refResp["token"].(string)
	refresh2 := refResp["refreshToken"].(string)
	if refresh2 == refresh1 {
		t.Fatalf("refresh token must rotate")
	}

	// 8. Replaying already-rotated refresh1 triggers family revocation -> invalidates refresh2 too!
	code, _ = h.doJSON("POST", "/v1/auth/refresh", "", map[string]any{
		"refreshToken": refresh1,
	})
	if code != http.StatusUnauthorized {
		t.Fatalf("replaying rotated refresh token expected 401, got %d", code)
	}
	code, _ = h.doJSON("POST", "/v1/auth/refresh", "", map[string]any{
		"refreshToken": refresh2,
	})
	if code != http.StatusUnauthorized {
		t.Fatalf("family revocation must invalidate refresh2, got %d", code)
	}

	// 9. Login from a second device, then change password from device 1 -> device 2 immediately revoked!
	code, loginDev2 := h.doJSON("POST", "/v1/auth/login", "", map[string]any{
		"email":      "alice@example.com",
		"password":   "Password123!",
		"deviceId":   "dev_win_11",
		"deviceName": "Windows 11 Desktop",
		"platform":   "windows",
	})
	if code != http.StatusOK {
		t.Fatalf("device 2 login expected 200, got %d", code)
	}
	accessDev2 := loginDev2["token"].(string)

	// Change password from device 1 (using valid access2)
	code, _ = h.doJSON("POST", "/v1/auth/change-password", access2, map[string]any{
		"currentPassword": "Password123!",
		"newPassword":     "NewStrongPass456!",
	})
	if code != http.StatusOK {
		t.Fatalf("change password expected 200, got %d", code)
	}

	// Device 2 access token is immediately rejected even before expiry!
	code, _ = h.doJSON("GET", "/v1/account/me", accessDev2, nil)
	if code != http.StatusUnauthorized {
		t.Fatalf("revoked device 2 expected 401, got %d", code)
	}
	// Device 1 still works!
	code, _ = h.doJSON("GET", "/v1/account/me", access2, nil)
	if code != http.StatusOK {
		t.Fatalf("current device 1 expected 200, got %d", code)
	}
}

func TestSyncOptimisticLockingSnapshotsAndVault(t *testing.T) {
	h := newHarness(t, false)

	code, reg := h.doJSON("POST", "/v1/auth/register", "", map[string]any{
		"email":      "sync@example.com",
		"password":   "Password123!",
		"deviceId":   "dev_android",
		"deviceName": "Phone",
		"platform":   "android",
	})
	if code != http.StatusCreated {
		t.Fatalf("register got %d: %v", code, reg)
	}
	token := reg["token"].(string)

	// 1. Initial GET returns schemaVersion 2, revision 0
	code, state0 := h.doJSON("GET", "/v1/sync/state", token, nil)
	if code != http.StatusOK {
		t.Fatalf("initial sync GET got %d", code)
	}
	if int(state0["revision"].(float64)) != 0 {
		t.Fatalf("expected revision 0, got %v", state0["revision"])
	}

	// 2. Reject invalid SyncPayload (explicit schemaVersion=0, schemaVersion=3, or mismatched inner key)
	code, _ = h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload": map[string]any{"schemaVersion": 0},
	})
	if code != http.StatusBadRequest {
		t.Fatalf("schemaVersion=0 expected 400, got %d", code)
	}
	code, _ = h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload": map[string]any{"schemaVersion": 3},
	})
	if code != http.StatusBadRequest {
		t.Fatalf("schemaVersion=3 expected 400, got %d", code)
	}
	code, _ = h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload": map[string]any{
			"schemaVersion": 2,
			"revision":      0,
			"globalRules": []map[string]any{
				{
					"id":             "rule-1",
					"updatedAtMs":    1000,
					"originDeviceId": "dev_android",
					"deleted":        false,
					"value":          map[string]any{"id": "wrong-id"},
				},
			},
		},
	})
	if code != http.StatusBadRequest {
		t.Fatalf("invalid inner key expected 400, got %d", code)
	}

	// 3. Valid PUT with SyncPayload v2 + E2EE EncryptedVaultBlob + expectedRevision=0
	validPayload := func(ruleValue string) map[string]any {
		return map[string]any{
			"schemaVersion": 2,
			"revision":      0,
			"updatedAtMs":   h.now.UnixMilli(),
			"globalRules": []map[string]any{
				{
					"id":             "rule-1",
					"updatedAtMs":    1700000000000,
					"originDeviceId": "dev_android",
					"deleted":        false,
					"value": map[string]any{
						"id":     "rule-1",
						"type":   "DOMAIN_SUFFIX",
						"value":  ruleValue,
						"target": "PROXY",
					},
				},
			},
			"servicePolicies": []map[string]any{
				{
					"id":             "openai",
					"updatedAtMs":    1700000000000,
					"originDeviceId": "dev_android",
					"deleted":        false,
					"value": map[string]any{
						"serviceId": "openai",
						"target":    "PROXY",
					},
				},
			},
		}
	}
	validVault := map[string]any{
		"version":       1,
		"kdf":           "PBKDF2WithHmacSHA256",
		"iterations":    120000,
		"saltB64":       "c2FsdA==",
		"ivB64":         "aXZ2dg==",
		"ciphertextB64": "Y2lwaGVy",
	}

	code, put1 := h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload":          validPayload("example.com"),
		"vault":            validVault,
		"expectedRevision": 0,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT rev 1 expected 200, got %d: %v", code, put1)
	}
	if int(put1["revision"].(float64)) != 1 {
		t.Fatalf("expected revision 1, got %v", put1["revision"])
	}

	// 4. Stale expectedRevision=0 triggers 409 Conflict with latest server state!
	code, conflict := h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload":          validPayload("stale.com"),
		"expectedRevision": 0,
	})
	if code != http.StatusConflict {
		t.Fatalf("stale expectedRevision expected 409, got %d: %v", code, conflict)
	}
	conflictState := conflict["state"].(map[string]any)
	if int(conflictState["revision"].(float64)) != 1 {
		t.Fatalf("409 state must carry current revision 1, got %v", conflictState["revision"])
	}

	// 5. Push rev 2 with expectedRevision=1
	code, put2 := h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload":          validPayload("updated.com"),
		"expectedRevision": 1,
	})
	if code != http.StatusOK || int(put2["revision"].(float64)) != 2 || put2["vault"] == nil {
		t.Fatalf("PUT rev 2 failed: %d %v", code, put2)
	}

	// 6. List snapshots and rollback to revision 1 -> creates revision 3 with "example.com"
	code, snapsResp := h.doJSON("GET", "/v1/sync/snapshots", token, nil)
	if code != http.StatusOK {
		t.Fatalf("list snapshots got %d", code)
	}
	snaps := snapsResp["snapshots"].([]any)
	if len(snaps) != 2 {
		t.Fatalf("expected 2 snapshots, got %d", len(snaps))
	}

	if snaps[0].(map[string]any)["hasVault"] != true {
		t.Error("missing vault flag")
	}

	code, rbResp := h.doJSON("POST", "/v1/sync/snapshots/1/rollback", token, nil)
	if code != http.StatusOK {
		t.Fatalf("rollback expected 200, got %d: %v", code, rbResp)
	}
	if int(rbResp["revision"].(float64)) != 3 {
		t.Fatalf("rollback expected monotonic revision 3, got %v", rbResp["revision"])
	}
	rbBytes, _ := json.Marshal(rbResp["state"])
	if !strings.Contains(string(rbBytes), "example.com") {
		t.Fatalf("rollback state should restore example.com, got %s", string(rbBytes))
	}
	code, cleared := h.doJSON("PUT", "/v1/sync/state", token, map[string]any{
		"payload": validPayload("updated.com"), "vault": nil, "expectedRevision": 3,
	})
	if code != http.StatusOK || cleared["vault"] != nil {
		t.Fatalf("explicit clear failed: %d", code)
	}
	code, restored := h.doJSON("POST", "/v1/sync/snapshots/2/rollback", token, nil)
	if code != http.StatusOK || restored["state"].(map[string]any)["vault"] == nil {
		t.Fatalf("vault rollback failed: %d", code)
	}
}

func TestAdminUserManagementReleasesAndAudit(t *testing.T) {
	h := newHarness(t, false)
	adminToken := h.loginAdmin()

	// Create normal user
	code, reg := h.doJSON("POST", "/v1/auth/register", "", map[string]any{
		"email":    "user1@example.com",
		"password": "Password123!",
		"deviceId": "dev_u1",
		"platform": "ios",
	})
	if code != http.StatusCreated {
		t.Fatalf("register user1: %d", code)
	}
	userID := reg["accountId"].(string)
	userToken := reg["token"].(string)

	// Admin disables user1 -> immediate 403 on user1's existing token
	disabled := true
	code, _ = h.doJSON("PATCH", "/admin/users/"+userID, adminToken, map[string]any{
		"disabled": disabled,
	})
	if code != http.StatusOK {
		t.Fatalf("disable user expected 200, got %d", code)
	}
	code, _ = h.doJSON("GET", "/v1/account/me", userToken, nil)
	if code != http.StatusForbidden {
		t.Fatalf("disabled user expected 403, got %d", code)
	}

	// Admin publishes Android release & Policy bundle
	sha := strings.Repeat("a", 64)
	code, _ = h.doJSON("POST", "/admin/releases", adminToken, map[string]any{
		"platform":     "android",
		"versionName":  "2.3.0",
		"versionCode":  45,
		"releaseNotes": "Cloud Sync release",
		"assets": []map[string]any{
			{
				"name":        "wisp-2.3.0-arm64.apk",
				"abi":         "arm64-v8a",
				"downloadUrl": "https://downloads.example.com/wisp-2.3.0.apk",
				"sha256":      sha,
				"sizeBytes":   15000000,
			},
		},
	})
	if code != http.StatusCreated {
		t.Fatalf("upsert release expected 201, got %d", code)
	}
	code, rel := h.doJSON("GET", "/v1/releases/latest?platform=android", "", nil)
	if code != http.StatusOK || rel["versionName"] != "2.3.0" {
		t.Fatalf("latest release unexpected: %d %v", code, rel)
	}

	code, _ = h.doJSON("POST", "/admin/policy-data", adminToken, map[string]any{
		"version":     "2026.12.27",
		"sha256":      sha,
		"downloadUrl": "https://downloads.example.com/policy-2026.12.27.zip",
		"notes":       "Updated geosite/geoip",
	})
	if code != http.StatusCreated {
		t.Fatalf("create policy bundle expected 201, got %d", code)
	}
	code, pb := h.doJSON("GET", "/v1/policy-data/latest", "", nil)
	if code != http.StatusOK || pb["version"] != "2026.12.27" {
		t.Fatalf("latest policy data unexpected: %d %v", code, pb)
	}

	// Audit logs recorded admin mutations with enriched actorUsername, targetLabel, and prefix filtering
	code, logsResp := h.doJSON("GET", "/admin/audit-logs?action=admin.user.", adminToken, nil)
	if code != http.StatusOK {
		t.Fatalf("audit logs got %d", code)
	}
	logs := logsResp["logs"].([]any)
	if len(logs) == 0 {
		t.Fatalf("expected admin.user.update audit log entry")
	}
	entry := logs[0].(map[string]any)
	if entry["actorUsername"] != "admin" {
		t.Fatalf("expected actorUsername=admin, got %v", entry["actorUsername"])
	}
	if entry["targetLabel"] != reg["username"] {
		t.Fatalf("expected targetLabel=%v, got %v", reg["username"], entry["targetLabel"])
	}
}

func TestRateLimiterBlocksBurst(t *testing.T) {
	st := store.NewMemory()
	cfg := config.Config{
		ListenAddr:       ":0",
		JWTSecret:        []byte("0123456789abcdef0123456789abcdef_wisp_test_secret"),
		AccessTTL:        15 * time.Minute,
		RefreshTTL:       24 * time.Hour,
		RequireInvite:    false,
		MaxSnapshots:     5,
		MaxSyncBodyBytes: 1024 * 1024,
	}
	s := api.NewServer(cfg, st, nil, api.Options{
		AuthLimiter: middleware.NewRateLimiter(2, time.Minute, 2),
	})
	srv := httptest.NewServer(s.Handler())
	defer srv.Close()

	var lastStatus int
	for i := 0; i < 4; i++ {
		resp, err := http.Post(srv.URL+"/v1/auth/login", "application/json", strings.NewReader(`{"email":"a@b.com","password":"wrong"}`))
		if err != nil {
			t.Fatalf("request %d: %v", i, err)
		}
		lastStatus = resp.StatusCode
		resp.Body.Close()
	}
	if lastStatus != http.StatusTooManyRequests {
		t.Fatalf("expected 429 Too Many Requests after burst, got %d", lastStatus)
	}
}

func TestDistributionMetadata(t *testing.T) {
	h := newHarness(t, false)
	token := h.loginAdmin()
	for _, item := range []struct{ url, sha string }{
		{"https://example.test/file", strings.Repeat("x", 64)},
		{"https://user@example.test/file", strings.Repeat("a", 64)},
		{"https://:443/file", strings.Repeat("a", 64)},
	} {
		asset := model.ReleaseAsset{Name: "app.apk", DownloadURL: item.url, SHA256: item.sha}
		code, _ := h.doJSON("POST", "/admin/releases", token, map[string]any{"platform": "android", "versionName": "1", "versionCode": 1, "assets": []model.ReleaseAsset{asset}})
		if code != http.StatusBadRequest {
			t.Errorf("invalid release returned %d", code)
		}
		code, _ = h.doJSON("POST", "/admin/policy-data", token, map[string]any{"version": "1", "downloadUrl": item.url, "sha256": item.sha})
		if code != http.StatusBadRequest {
			t.Errorf("invalid policy returned %d", code)
		}
	}
}
