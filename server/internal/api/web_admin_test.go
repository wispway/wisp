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
