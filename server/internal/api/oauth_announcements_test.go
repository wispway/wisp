package api_test

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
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

func pkceS256(verifier string) string {
	sum := sha256.Sum256([]byte(verifier))
	return base64.RawURLEncoding.EncodeToString(sum[:])
}

func TestOAuthEndToEndAndInviteEnforcement(t *testing.T) {
	// Mock GitHub OAuth endpoints
	mockEmail := "newuser@example.com"
	const avatar = "https://avatars.githubusercontent.com/u/123"
	mockGitHub := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/token":
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(map[string]string{"access_token": "gho_test_token"})
		case "/user":
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(map[string]string{"login": "octocat", "avatar_url": avatar, "email": "display@example.org"})
		case "/emails":
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode([]map[string]any{
				{"email": mockEmail, "primary": true, "verified": true},
			})
		default:
			http.NotFound(w, r)
		}
	}))
	defer mockGitHub.Close()

	st := store.NewMemory()
	now := time.Date(2026, 12, 28, 8, 0, 0, 0, time.UTC)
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

	cfg := config.Config{
		ListenAddr:              ":0",
		JWTSecret:               []byte("0123456789abcdef0123456789abcdef_wisp_test_secret"),
		AccessTTL:               15 * time.Minute,
		RefreshTTL:              30 * 24 * time.Hour,
		RequireInvite:           true,
		MaxSnapshots:            5,
		MaxSyncBodyBytes:        2 * 1024 * 1024,
		TrustProxy:              true,
		OAuthGitHubClientID:     "gh_cid",
		OAuthGitHubClientSecret: "gh_sec",
		OAuthGitHubAuthURL:      "https://github.com/login/oauth/authorize",
		OAuthGitHubTokenURL:     mockGitHub.URL + "/token",
		OAuthGitHubUserURL:      mockGitHub.URL + "/user",
		OAuthGitHubEmailsURL:    mockGitHub.URL + "/emails",
	}
	s := api.NewServer(cfg, st, nil, api.Options{
		NowFn:           func() time.Time { return now },
		AuthLimiter:     middleware.NewRateLimiter(1000, time.Minute, 1000),
		GeneralLimiter:  middleware.NewRateLimiter(1000, time.Minute, 1000),
		OAuthHTTPClient: mockGitHub.Client(),
	})
	ts := httptest.NewServer(s.Handler())
	defer ts.Close()

	noRedirect := &http.Client{
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}

	// 1. /v1/auth/config derives NPM X-Forwarded-Proto & X-Forwarded-Host
	reqCfg, _ := http.NewRequest(http.MethodGet, ts.URL+"/v1/auth/config", nil)
	reqCfg.Header.Set("X-Forwarded-Proto", "https")
	reqCfg.Header.Set("X-Forwarded-Host", "sync.wisp.test")
	respCfg, err := noRedirect.Do(reqCfg)
	if err != nil {
		t.Fatalf("auth config request: %v", err)
	}
	defer respCfg.Body.Close()
	var cfgBody struct {
		RequireInvite bool `json:"requireInvite"`
		Providers     []struct {
			ID      string `json:"id"`
			Label   string `json:"label"`
			AuthURL string `json:"authUrl"`
		} `json:"providers"`
	}
	_ = json.NewDecoder(respCfg.Body).Decode(&cfgBody)
	if !cfgBody.RequireInvite || len(cfgBody.Providers) != 1 || cfgBody.Providers[0].AuthURL != "https://sync.wisp.test/v1/auth/oauth/github/start" {
		t.Fatalf("unexpected auth config: %+v", cfgBody)
	}

	// 2. Reject disallowed redirect_uri
	verifier := "abcdefghijklmnopqrstuvwxyz0123456789_ABCDEFGHIJKLMNOPQRSTUVWXYZ"
	challenge := pkceS256(verifier)
	badStart, err := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/start?redirect_uri=" + url.QueryEscape("https://evil.example/cb") + "&code_challenge=" + challenge + "&code_challenge_method=S256")
	if err != nil {
		t.Fatalf("bad start: %v", err)
	}
	badStart.Body.Close()
	if badStart.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for evil redirect_uri, got %d", badStart.StatusCode)
	}

	// 3. With requireInvite=true, unknown user is rejected with invite_required
	clientRedirect := "http://127.0.0.1:41234/oauth/callback"
	startResp, err := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/start?redirect_uri=" + url.QueryEscape(clientRedirect) + "&code_challenge=" + challenge + "&code_challenge_method=S256")
	if err != nil {
		t.Fatalf("start oauth: %v", err)
	}
	startResp.Body.Close()
	if startResp.StatusCode != http.StatusFound {
		t.Fatalf("expected 302 from start, got %d", startResp.StatusCode)
	}
	loc, _ := url.Parse(startResp.Header.Get("Location"))
	state1 := loc.Query().Get("state")
	if state1 == "" {
		t.Fatalf("missing state in redirect: %s", loc)
	}
	cb1, err := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/callback?state=" + url.QueryEscape(state1) + "&code=gh_code_1")
	if err != nil {
		t.Fatalf("callback 1: %v", err)
	}
	cb1.Body.Close()
	cb1Loc, _ := url.Parse(cb1.Header.Get("Location"))
	if cb1Loc.Query().Get("error") != "invite_required" {
		t.Fatalf("expected invite_required when requireInvite=true, got %s", cb1Loc)
	}

	// 4. Open registration -> OAuth auto-provisions user and returns PKCE-bound exchange code
	_, _ = st.UpdateServerSettings(context.Background(), false, now)
	startResp2, _ := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/start?redirect_uri=" + url.QueryEscape("wisp://oauth/callback") + "&code_challenge=" + challenge + "&code_challenge_method=S256")
	startResp2.Body.Close()
	loc2, _ := url.Parse(startResp2.Header.Get("Location"))
	state2 := loc2.Query().Get("state")

	cb2, err := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/callback?state=" + url.QueryEscape(state2) + "&code=gh_code_2")
	if err != nil {
		t.Fatalf("callback 2: %v", err)
	}
	cb2.Body.Close()
	cb2Loc, _ := url.Parse(cb2.Header.Get("Location"))
	wispCode := cb2Loc.Query().Get("code")
	if cb2Loc.Scheme != "wisp" || cb2Loc.Host != "oauth" || wispCode == "" {
		t.Fatalf("unexpected callback redirect: %s", cb2Loc)
	}

	// 5. Wrong PKCE verifier fails AND consumes code (or verify valid verifier succeeds on fresh code)
	startResp3, _ := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/start?redirect_uri=" + url.QueryEscape("wisp://oauth/callback") + "&code_challenge=" + challenge + "&code_challenge_method=S256")
	startResp3.Body.Close()
	loc3, _ := url.Parse(startResp3.Header.Get("Location"))
	cb3, _ := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/callback?state=" + url.QueryEscape(loc3.Query().Get("state")) + "&code=gh_code_3")
	cb3.Body.Close()
	cb3Loc, _ := url.Parse(cb3.Header.Get("Location"))
	wispCode3 := cb3Loc.Query().Get("code")

	wrongExchBody, _ := json.Marshal(map[string]string{
		"code":         wispCode,
		"codeVerifier": "wrong_verifier_abcdefghijklmnopqrstuvwxyz0123456789_WRONG",
		"redirectUri":  "wisp://oauth/callback",
		"platform":     "android",
	})
	wrongResp, err := http.Post(ts.URL+"/v1/auth/oauth/exchange", "application/json", bytes.NewReader(wrongExchBody))
	if err != nil {
		t.Fatalf("wrong exchange: %v", err)
	}
	wrongResp.Body.Close()
	if wrongResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for wrong PKCE verifier, got %d", wrongResp.StatusCode)
	}

	// Valid exchange on wispCode3 returns token + refreshToken
	okExchBody, _ := json.Marshal(map[string]string{
		"code":         wispCode3,
		"codeVerifier": verifier,
		"redirectUri":  "wisp://oauth/callback",
		"deviceId":     "dev_oauth_1",
		"deviceName":   "Pixel 9",
		"platform":     "android",
	})
	okResp, err := http.Post(ts.URL+"/v1/auth/oauth/exchange", "application/json", bytes.NewReader(okExchBody))
	if err != nil {
		t.Fatalf("ok exchange: %v", err)
	}
	defer okResp.Body.Close()
	if okResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 from oauth exchange, got %d", okResp.StatusCode)
	}
	var authOut struct {
		AvatarURL    string `json:"avatarUrl"`
		Email        string `json:"email"`
		Token        string `json:"token"`
		RefreshToken string `json:"refreshToken"`
	}
	_ = json.NewDecoder(okResp.Body).Decode(&authOut)
	if authOut.AvatarURL != avatar || authOut.Email != mockEmail || authOut.Token == "" || authOut.RefreshToken == "" {
		t.Fatalf("unexpected oauth auth response: %+v", authOut)
	}

	// A rejected callback must not mutate a disabled account's photo.
	user, err := st.FindUserByEmail(t.Context(), mockEmail)
	if err != nil || user.AvatarURL != avatar {
		t.Fatalf("expected persisted avatar, got %q, %v", user.AvatarURL, err)
	}
	other := avatar + "?v=2"
	if _, err := st.UpdateUser(t.Context(), user.ID, store.UserPatch{AvatarURL: &other}, now); err != nil {
		t.Fatal(err)
	}
	disabled := true
	if _, err := st.UpdateUser(t.Context(), user.ID, store.UserPatch{Disabled: &disabled}, now); err != nil {
		t.Fatal(err)
	}
	start, err := noRedirect.Get(startResp3.Request.URL.String())
	if err != nil {
		t.Fatal(err)
	}
	start.Body.Close()
	redirect, _ := start.Location()
	cb, err := noRedirect.Get(ts.URL + "/v1/auth/oauth/github/callback?state=" + url.QueryEscape(redirect.Query().Get("state")) + "&code=gh_code_4")
	if err != nil {
		t.Fatal(err)
	}
	cb.Body.Close()
	denied, _ := cb.Location()
	user, err = st.FindUserByEmail(t.Context(), mockEmail)
	if err != nil || denied.Query().Get("error") != "account_disabled" || user.AvatarURL != other {
		t.Fatalf("unexpected disabled callback result: %v, %q, %v", denied, user.AvatarURL, err)
	}

	// Replaying wispCode3 must fail with 401
	replayResp, _ := http.Post(ts.URL+"/v1/auth/oauth/exchange", "application/json", bytes.NewReader(okExchBody))
	replayResp.Body.Close()
	if replayResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 on exchange code replay, got %d", replayResp.StatusCode)
	}
}

func TestAnnouncementsAndOptionalSiteDir(t *testing.T) {
	siteDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(siteDir, "index.html"), []byte("<!doctype html><html>Wisp Site</html>"), 0o600); err != nil {
		t.Fatalf("write index.html: %v", err)
	}

	st := store.NewMemory()
	now := time.Date(2026, 12, 28, 8, 0, 0, 0, time.UTC)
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
	cfg := config.Config{
		ListenAddr:          ":0",
		JWTSecret:           []byte("0123456789abcdef0123456789abcdef_wisp_test_secret"),
		AccessTTL:           15 * time.Minute,
		RefreshTTL:          30 * 24 * time.Hour,
		RequireInvite:       true,
		MaxSnapshots:        5,
		MaxSyncBodyBytes:    2 * 1024 * 1024,
		SiteDir:             siteDir,
		OAuthGoogleClientID: "g_id",
		OAuthGoogleClientSecret: "g_sec",
	}
	s := api.NewServer(cfg, st, nil, api.Options{
		NowFn:          func() time.Time { return now },
		AuthLimiter:    middleware.NewRateLimiter(1000, time.Minute, 1000),
		GeneralLimiter: middleware.NewRateLimiter(1000, time.Minute, 1000),
	})
	ts := httptest.NewServer(s.Handler())
	defer ts.Close()

	// Static site serves on /, while /admin/ still works
	rootResp, err := http.Get(ts.URL + "/")
	if err != nil {
		t.Fatalf("GET /: %v", err)
	}
	var rootBuf bytes.Buffer
	_, _ = rootBuf.ReadFrom(rootResp.Body)
	rootResp.Body.Close()
	if rootResp.StatusCode != http.StatusOK || !strings.Contains(rootBuf.String(), "Wisp Site") {
		t.Fatalf("expected static site index, got %d %q", rootResp.StatusCode, rootBuf.String())
	}

	adminResp, err := http.Get(ts.URL + "/admin/")
	if err != nil {
		t.Fatalf("GET /admin/: %v", err)
	}
	adminResp.Body.Close()
	if adminResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on /admin/, got %d", adminResp.StatusCode)
	}

	// Admin login
	loginReq, _ := json.Marshal(map[string]any{"email": "admin@wisp.local", "password": "AdminPass123!", "platform": "web"})
	loginResp, err := http.Post(ts.URL+"/v1/auth/login", "application/json", bytes.NewReader(loginReq))
	if err != nil {
		t.Fatalf("admin login: %v", err)
	}
	var loginOut struct {
		Token string `json:"token"`
	}
	_ = json.NewDecoder(loginResp.Body).Decode(&loginOut)
	loginResp.Body.Close()

	// GET /admin/settings includes oauthProviders
	setReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/admin/settings", nil)
	setReq.Header.Set("Authorization", "Bearer "+loginOut.Token)
	setResp, _ := http.DefaultClient.Do(setReq)
	var setOut struct {
		OAuthProviders []string `json:"oauthProviders"`
	}
	_ = json.NewDecoder(setResp.Body).Decode(&setOut)
	setResp.Body.Close()
	if len(setOut.OAuthProviders) != 1 || setOut.OAuthProviders[0] != "google" {
		t.Fatalf("expected oauthProviders=[google], got %+v", setOut.OAuthProviders)
	}

	// Create active + inactive announcements
	for _, item := range []map[string]any{
		{"id": "ann_active", "title": "维护通知", "body": "今晚升级", "level": "warn", "active": true},
		{"id": "ann_draft", "title": "草稿", "body": "未发布", "level": "info", "active": false},
	} {
		raw, _ := json.Marshal(item)
		req, _ := http.NewRequest(http.MethodPost, ts.URL+"/admin/announcements", bytes.NewReader(raw))
		req.Header.Set("Authorization", "Bearer "+loginOut.Token)
		req.Header.Set("Content-Type", "application/json")
		resp, err := http.DefaultClient.Do(req)
		if err != nil || resp.StatusCode != http.StatusCreated {
			t.Fatalf("create announcement failed: %v %v", err, resp)
		}
		resp.Body.Close()
	}

	// Public feed returns only active
	pubResp, _ := http.Get(ts.URL + "/v1/announcements")
	var pubOut struct {
		Announcements []model.Announcement `json:"announcements"`
	}
	_ = json.NewDecoder(pubResp.Body).Decode(&pubOut)
	pubResp.Body.Close()
	if len(pubOut.Announcements) != 1 || pubOut.Announcements[0].ID != "ann_active" {
		t.Fatalf("unexpected public announcements: %+v", pubOut.Announcements)
	}

	// Delete active announcement
	delReq, _ := http.NewRequest(http.MethodDelete, ts.URL+"/admin/announcements/ann_active", nil)
	delReq.Header.Set("Authorization", "Bearer "+loginOut.Token)
	delResp, _ := http.DefaultClient.Do(delReq)
	delResp.Body.Close()
	if delResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on delete announcement, got %d", delResp.StatusCode)
	}
}
