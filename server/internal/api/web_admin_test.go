package api_test

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestWebAdminConsoleServedWithStrictHeadersAndNoAPICollision(t *testing.T) {
	h := newHarness(t, true)
	handler := h.srv.Config.Handler

	// Root redirects cleanly to /admin/
	req := httptest.NewRequest(http.MethodGet, "/", nil)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusFound || rec.Header().Get("Location") != "/admin/" {
		t.Fatalf("expected 302 -> /admin/, got %d loc=%q", rec.Code, rec.Header().Get("Location"))
	}

	// /admin redirects cleanly to /admin/
	req = httptest.NewRequest(http.MethodGet, "/admin", nil)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusFound || rec.Header().Get("Location") != "/admin/" {
		t.Fatalf("expected /admin -> /admin/, got %d loc=%q", rec.Code, rec.Header().Get("Location"))
	}

	// /admin/ serves index.html with strict CSP (no unsafe-inline)
	req = httptest.NewRequest(http.MethodGet, "/admin/", nil)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("expected 200 for /admin/, got %d", rec.Code)
	}
	if ct := rec.Header().Get("Content-Type"); !strings.HasPrefix(ct, "text/html") {
		t.Fatalf("unexpected content-type: %q", ct)
	}
	csp := rec.Header().Get("Content-Security-Policy")
	if !strings.Contains(csp, "script-src 'self'") || strings.Contains(csp, "unsafe-inline") {
		t.Fatalf("expected strict CSP without unsafe-inline, got %q", csp)
	}
	if !strings.Contains(rec.Body.String(), "Wisp 管理后台") {
		t.Fatalf("expected Wisp admin HTML content")
	}

	// Static assets serve with proper MIME types
	for _, tc := range []struct {
		path string
		mime string
	}{
		{"/admin/assets/styles.css", "text/css"},
		{"/admin/assets/app.js", "application/javascript"},
		{"/admin/assets/logo.svg", "image/svg+xml"},
	} {
		req = httptest.NewRequest(http.MethodGet, tc.path, nil)
		rec = httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK || !strings.HasPrefix(rec.Header().Get("Content-Type"), tc.mime) {
			t.Fatalf("asset %s failed: code=%d ct=%q", tc.path, rec.Code, rec.Header().Get("Content-Type"))
		}
	}

	// Unknown / traversal paths return 404
	for _, bad := range []string{"/admin/assets/missing.js", "/admin/assets/..%2Fembed.go", "/admin/nonexistent"} {
		req = httptest.NewRequest(http.MethodGet, bad, nil)
		rec = httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		if rec.Code != http.StatusNotFound {
			t.Fatalf("expected 404 for %s, got %d", bad, rec.Code)
		}
	}

	// Admin JSON API routes still enforce authentication and are never shadowed
	req = httptest.NewRequest(http.MethodGet, "/admin/stats", nil)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 on /admin/stats without token, got %d", rec.Code)
	}
}

func TestWebAdminMethodAndHeaderContract(t *testing.T) {
	h := newHarness(t, true)
	for _, path := range []string{"/admin/", "/admin/assets/styles.css", "/admin/assets/app.js", "/admin/assets/logo.svg"} {
		rec := httptest.NewRecorder()
		h.srv.Config.Handler.ServeHTTP(rec, httptest.NewRequest(http.MethodHead, path, nil))
		if rec.Code != http.StatusOK || rec.Body.Len() != 0 || rec.Header().Get("Cache-Control") != "no-store" || rec.Header().Get("X-Content-Type-Options") != "nosniff" {
			t.Errorf("HEAD %s: status=%d, body=%d, headers=%v", path, rec.Code, rec.Body.Len(), rec.Header())
		}
		for _, directive := range []string{"script-src 'self'", "style-src 'self'", "frame-ancestors 'none'", "base-uri 'none'", "form-action 'self'"} {
			if !strings.Contains(rec.Header().Get("Content-Security-Policy"), directive) {
				t.Errorf("HEAD %s: missing %s", path, directive)
			}
		}
		rec = httptest.NewRecorder()
		h.srv.Config.Handler.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, path, nil))
		if rec.Code != http.StatusMethodNotAllowed {
			t.Errorf("POST %s: got %d", path, rec.Code)
		}
	}
}

func TestConsoleLoginDoesNotCreateUnusedDeviceForNormalUser(t *testing.T) {
	h := newHarness(t, false)
	body := map[string]any{"email": "member@example.com", "password": "example-password", "deviceId": "phone"}
	code, user := h.doJSON("POST", "/v1/auth/register", "", body)
	if code != http.StatusCreated {
		t.Fatal(code, user["message"])
	}
	body["deviceId"], body["platform"], body["adminOnly"] = "console", "web", true
	code, resp := h.doJSON("POST", "/v1/auth/login", "", body)
	if code != http.StatusForbidden || resp["token"] != nil {
		t.Fatalf("console login: %d", code)
	}
	devices, err := h.st.ListDevices(t.Context(), user["accountId"].(string))
	if err != nil || len(devices) != 1 || devices[0].DeviceID != "phone" {
		t.Fatalf("devices after console login: %v, %v", devices, err)
	}
	delete(body, "adminOnly")
	if code, _ := h.doJSON("POST", "/v1/auth/login", "", body); code != http.StatusOK {
		t.Fatalf("regular login: %d", code)
	}
	body["adminOnly"], body["email"], body["password"] = true, "admin@wisp.local", "AdminPass123!"
	if code, _ := h.doJSON("POST", "/v1/auth/login", "", body); code != http.StatusOK {
		t.Fatalf("admin login: %d", code)
	}
}

func TestWebAdminInputBounds(t *testing.T) {
	h := newHarness(t, true)
	token := h.loginAdmin()
	note := strings.Repeat("测", 200)
	code, resp := h.doJSON("POST", "/admin/invites", token, map[string]any{"note": note + "试"})
	if code != http.StatusCreated || resp["invites"].([]any)[0].(map[string]any)["note"] != note {
		t.Fatalf("incorrect UTF-8 invite note: %d %v", code, resp)
	}
	code, _ = h.doJSON("POST", "/admin/releases", token, map[string]any{
		"platform": "windows", "versionName": "2.3.0", "versionCode": int64(1) << 31,
	})
	if code != http.StatusBadRequest {
		t.Fatalf("version code outside PostgreSQL INTEGER range: %d", code)
	}
}

func TestDynamicRegistrationPolicyEndToEnd(t *testing.T) {
	h := newHarness(t, true)
	token := h.loginAdmin()

	// Public config starts with invite required (from cfg default)
	code, cfgResp := h.doJSON("GET", "/v1/auth/config", "", nil)
	if code != http.StatusOK || cfgResp["requireInvite"] != true {
		t.Fatalf("expected requireInvite=true initially, got %d %v", code, cfgResp)
	}

	// Register without invite fails while requireInvite=true
	regBody := map[string]any{
		"username": "alice",
		"email":    "alice@example.com",
		"password": "Password123!",
	}
	if code, _ := h.doJSON("POST", "/v1/auth/register", "", regBody); code != http.StatusForbidden {
		t.Fatalf("expected 403 when invite required, got %d", code)
	}

	// Admin switches to open registration
	code, patched := h.doJSON("PATCH", "/admin/settings", token, map[string]any{"requireInvite": false})
	if code != http.StatusOK || patched["requireInvite"] != false {
		t.Fatalf("expected requireInvite=false after patch, got %d %v", code, patched)
	}

	// Public config immediately reflects open registration
	code, cfgResp = h.doJSON("GET", "/v1/auth/config", "", nil)
	if code != http.StatusOK || cfgResp["requireInvite"] != false {
		t.Fatalf("expected public requireInvite=false, got %d %v", code, cfgResp)
	}

	// Registration now succeeds without invite code
	if code, resp := h.doJSON("POST", "/v1/auth/register", "", regBody); code != http.StatusCreated {
		t.Fatalf("expected 201 after opening registration, got %d %v", code, resp)
	}

	// Admin switches back to invite-only; subsequent open registration is rejected
	code, patched = h.doJSON("PATCH", "/admin/settings", token, map[string]any{"requireInvite": true})
	if code != http.StatusOK || patched["requireInvite"] != true {
		t.Fatalf("expected requireInvite=true after re-enabling, got %d %v", code, patched)
	}
	regBody2 := map[string]any{
		"username": "bob_user",
		"email":    "bob@example.com",
		"password": "Password123!",
	}
	if code, _ := h.doJSON("POST", "/v1/auth/register", "", regBody2); code != http.StatusForbidden {
		t.Fatalf("expected 403 after re-enabling invite requirement, got %d", code)
	}
}

func TestAdminResetRevokesAccessAcrossDeviceRelogin(t *testing.T) {
	h := newHarness(t, false)
	admin := h.loginAdmin()
	login := map[string]any{"email": "member@example.com", "password": "original-password", "deviceId": "phone"}
	code, reg := h.doJSON("POST", "/v1/auth/register", "", login)
	if code != http.StatusCreated {
		t.Fatal(code)
	}
	path := "/admin/users/" + reg["accountId"].(string)
	old := reg["token"].(string)
	login["password"] = "replacement-password"
	if code, _ := h.doJSON("PATCH", path, admin, map[string]any{"newPassword": login["password"]}); code != http.StatusOK {
		t.Fatal(code)
	}
	checkRevoked := func() {
		t.Helper()
		if code, _ := h.doJSON("GET", "/v1/account/me", old, nil); code != http.StatusUnauthorized {
			t.Fatalf("revoked access returned %d", code)
		}
	}
	checkRevoked()
	code, next := h.doJSON("POST", "/v1/auth/login", "", login)
	if code != http.StatusOK {
		t.Fatal(code)
	}
	checkRevoked()
	if code, _ := h.doJSON("GET", "/v1/account/me", next["token"].(string), nil); code != http.StatusOK {
		t.Fatal(code)
	}
	code, refreshed := h.doJSON("POST", "/v1/auth/refresh", "", map[string]any{"refreshToken": next["refreshToken"]})
	if code != http.StatusOK {
		t.Fatal(code)
	}
	old = refreshed["token"].(string)
	if code, _ := h.doJSON("GET", "/v1/account/me", old, nil); code != http.StatusOK {
		t.Fatal(code)
	}
	for _, disabled := range []bool{true, false} {
		if code, _ := h.doJSON("PATCH", path, admin, map[string]any{"disabled": disabled}); code != http.StatusOK {
			t.Fatal(code)
		}
	}
	checkRevoked()
}
