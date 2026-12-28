package api_test

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/wispway/wisp/server/internal/api"
	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

func TestAdminSyncGitHubReleaseAndInitialOAuthPassword(t *testing.T) {
	winSha := strings.Repeat("a", 64)
	andSha := strings.Repeat("b", 64)

	ghSrv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/repos/wispway/wisp/releases/latest":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"tag_name": "v2.8.0",
				"body":     "### Highlights\n- New features",
				"assets": []map[string]any{
					{
						"name":                 "Wisp-2.8.0-windows-x64-setup.exe",
						"browser_download_url": "https://" + r.Host + "/dl/Wisp-2.8.0-windows-x64-setup.exe",
						"size":                 52000000,
						"digest":               "sha256:" + winSha,
					},
					{
						"name":                 "Wisp-2.8.0-arm64-v8a.apk",
						"browser_download_url": "https://" + r.Host + "/dl/Wisp-2.8.0-arm64-v8a.apk",
						"size":                 28000000,
					},
					{
						"name":                 "SHA256SUMS.txt",
						"browser_download_url": "https://" + r.Host + "/dl/SHA256SUMS.txt",
						"size":                 256,
					},
				},
			})
		case "/dl/SHA256SUMS.txt":
			_, _ = w.Write([]byte(andSha + "  Wisp-2.8.0-arm64-v8a.apk\n"))
		default:
			http.NotFound(w, r)
		}
	}))
	defer ghSrv.Close()

	st := store.NewMemory()
	now := time.Date(2026, 12, 28, 12, 0, 0, 0, time.UTC)
	adminHash, _ := crypto.HashPassword("AdminPass123!")
	_, _ = st.EnsureBootstrapAdmin(context.Background(), model.User{
		ID:           "usr_admin",
		Email:        "admin@wisp.local",
		Username:     "admin",
		PasswordHash: adminHash,
		Role:         model.RoleAdmin,
		CreatedAt:    now,
		UpdatedAt:    now,
	})

	// Seed an OAuth user without an explicit password set
	randHash, _ := crypto.HashPassword("random_oauth_secret")
	oauthUser, err := st.RegisterUser(context.Background(), store.RegisterUserParams{
		User: model.User{
			ID:             "usr_oauth",
			Email:          "oauth@example.com",
			Username:       "oauth_u",
			PasswordHash:   randHash,
			PasswordSet:    false,
			OAuthProviders: []string{"google"},
			Role:           model.RoleUser,
			CreatedAt:      now,
			UpdatedAt:      now,
		},
		RequireInvite: false,
		DeferSession:  false,
		InitialDevice: model.Device{
			UserID:   "usr_oauth",
			DeviceID: "dev_oauth_1",
			Name:     "Pixel",
			Platform: "android",
		},
		RefreshToken: model.RefreshToken{
			ID:        "rt_1",
			UserID:    "usr_oauth",
			DeviceID:  "dev_oauth_1",
			FamilyID:  "fam_1",
			TokenHash: crypto.SHA256Hex("ref1"),
			ExpiresAt: now.Add(24 * time.Hour),
		},
		Now: now,
	})
	if err != nil {
		t.Fatalf("seed oauth user: %v", err)
	}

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
		NowFn:           func() time.Time { return now },
		AuthLimiter:     middleware.NewRateLimiter(1000, time.Minute, 1000),
		GeneralLimiter:  middleware.NewRateLimiter(1000, time.Minute, 1000),
		OAuthHTTPClient: ghSrv.Client(),
		GitHubAPIBase:   ghSrv.URL,
	})
	srv := httptest.NewServer(s.Handler())
	defer srv.Close()

	doJSON := func(method, path, tok string, body any) (int, map[string]any) {
		var rdr *strings.Reader
		if body != nil {
			b, _ := json.Marshal(body)
			rdr = strings.NewReader(string(b))
		} else {
			rdr = strings.NewReader("")
		}
		req, _ := http.NewRequest(method, srv.URL+path, rdr)
		req.Header.Set("Content-Type", "application/json")
		if tok != "" {
			req.Header.Set("Authorization", "Bearer "+tok)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatalf("%s %s: %v", method, path, err)
		}
		defer resp.Body.Close()
		var out map[string]any
		_ = json.NewDecoder(resp.Body).Decode(&out)
		return resp.StatusCode, out
	}

	// 1. Admin login & sync GitHub release
	code, loginResp := doJSON("POST", "/v1/auth/login", "", map[string]any{
		"email": "admin@wisp.local", "password": "AdminPass123!", "deviceId": "dev_a", "platform": "web",
	})
	if code != http.StatusOK {
		t.Fatalf("admin login got %d", code)
	}
	adminTok := loginResp["token"].(string)

	code, syncResp := doJSON("POST", "/admin/releases/sync-github", adminTok, map[string]any{})
	if code != http.StatusOK {
		t.Fatalf("sync github expected 200, got %d: %v", code, syncResp)
	}
	if syncResp["versionName"] != "2.8.0" {
		t.Fatalf("expected 2.8.0, got %v", syncResp["versionName"])
	}

	code, winRel := doJSON("GET", "/v1/releases/latest?platform=windows", "", nil)
	if code != http.StatusOK || winRel["versionName"] != "2.8.0" {
		t.Fatalf("windows release not synced: %d %v", code, winRel)
	}
	code, andRel := doJSON("GET", "/v1/releases/latest?platform=android", "", nil)
	if code != http.StatusOK || andRel["versionName"] != "2.8.0" {
		t.Fatalf("android release not synced: %d %v", code, andRel)
	}

	code, _ = doJSON("POST", "/v1/auth/login", "", map[string]any{"email": oauthUser.Email, "password": "random_oauth_secret", "platform": "web"})
	if code != http.StatusUnauthorized {
		t.Fatalf("unset placeholder password accepted: %d", code)
	}

	// 2. OAuth user with PasswordSet=false can set initial password without currentPassword
	oauthTok, _, err := crypto.SignAccessToken(cfg.JWTSecret, oauthUser.ID, "dev_oauth_1", oauthUser.Role, 0, now, cfg.AccessTTL)
	if err != nil {
		t.Fatalf("sign oauth token: %v", err)
	}
	code, meResp := doJSON("GET", "/v1/account/me", oauthTok, nil)
	if code != http.StatusOK || meResp["hasPassword"] != false {
		t.Fatalf("expected hasPassword=false, got %d %v", code, meResp)
	}

	code, setPwResp := doJSON("POST", "/v1/auth/change-password", oauthTok, map[string]any{
		"currentPassword": "",
		"newPassword":     "FirstPass123!",
	})
	if code != http.StatusOK || setPwResp["hasPassword"] != true {
		t.Fatalf("initial set password failed: %d %v", code, setPwResp)
	}

	// Subsequent change-password now enforces currentPassword!
	code, _ = doJSON("POST", "/v1/auth/change-password", oauthTok, map[string]any{
		"currentPassword": "",
		"newPassword":     "SecondPass123!",
	})
	if code != http.StatusBadRequest {
		t.Fatalf("expected 400 when currentPassword omitted after password is set, got %d", code)
	}
}
