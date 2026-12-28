package api

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/store"
)

func TestGitHubReleaseOriginsAndRedirects(t *testing.T) {
	s := &Server{}
	for _, raw := range []string{"http://github.com/file", "https://github.com@localhost/", "https://github.com:8443/", "https://github.com.example.org/", "https://127.0.0.1/"} {
		if s.githubAssetURL(raw) {
			t.Errorf("accepted %q", raw)
		}
	}
	for _, raw := range []string{"https://github.com/a/b/releases/download/v1/test.apk", "https://release-assets.githubusercontent.com/github-production-release-asset/file?sig=test"} {
		if !s.githubAssetURL(raw) {
			t.Errorf("rejected %q", raw)
		}
	}
	other := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { t.Error("followed a cross-origin redirect") }))
	defer other.Close()
	origin := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, other.URL, 302) }))
	defer origin.Close()
	s = NewServer(config.Config{}, store.NewMemory(), nil, Options{GitHubAPIBase: origin.URL, OAuthHTTPClient: origin.Client()})
	if _, err := s.fetchGitHubRelease(t.Context(), origin.URL); err == nil {
		t.Fatal("expected redirect error")
	}
	s.fetchGitHubChecksums(t.Context(), []githubReleaseAsset{{Name: "SHA256SUMS.txt", BrowserDownloadURL: origin.URL}})
	if s.oauthHTTPClient.CheckRedirect != nil {
		t.Error("modified shared OAuth client")
	}
}

func TestGitHubSyncChecksUnknownLengthBodiesAndPathComponents(t *testing.T) {
	s := NewServer(config.Config{}, store.NewMemory(), nil)
	for _, body := range []string{`{"repo":"./wisp"}`, `{"repo":"wisp/."}`, `{"tag":"."}`, `{} {}`} {
		r := httptest.NewRequest("POST", "/", strings.NewReader(body))
		r.ContentLength = -1
		w := httptest.NewRecorder()
		s.handleAdminSyncGitHubRelease(w, r)
		if w.Code != 400 {
			t.Errorf("body %s got %d", body, w.Code)
		}
	}
}

func TestReleaseVersionCodes(t *testing.T) {
	for _, v := range []string{"1.2.3.bad", "1.2.3.4", "1.100.0", "1.0.100", "1.2.3-", "1.2.3+bad tag", "1.2.3-a..b"} {
		if semverToVersionCode(v) != 0 {
			t.Errorf("accepted ambiguous or invalid version %s", v)
		}
	}
	if semverToVersionCode("2.8.0-rc.1+test") != 20800 {
		t.Error("valid version rejected")
	}
}

func TestGitHubIncompleteChecksumsDoNotPublishPartialFeed(t *testing.T) {
	st := store.NewMemory()
	origin := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		base := "https://" + r.Host
		if r.URL.Path == "/sums" {
			http.Error(w, "try later", http.StatusServiceUnavailable)
			return
		}
		writeJSON(w, 200, githubReleasePayload{TagName: "v2.8.0", Assets: []githubReleaseAsset{
			{Name: "wisp-windows-x64-setup.exe", BrowserDownloadURL: base + "/app.exe", Size: 123, Digest: "sha256:" + strings.Repeat("a", 64)},
			{Name: "wisp-x86.apk", BrowserDownloadURL: base + "/app.apk", Size: 123},
			{Name: "SHA256SUMS.txt", BrowserDownloadURL: base + "/sums"},
		}})
	}))
	defer origin.Close()
	s := NewServer(config.Config{}, st, nil, Options{GitHubAPIBase: origin.URL, OAuthHTTPClient: origin.Client()})
	w := httptest.NewRecorder()
	s.handleAdminSyncGitHubRelease(w, httptest.NewRequest("POST", "/", nil))
	if w.Code != 502 {
		t.Fatalf("unexpected status %d", w.Code)
	}
	if rows, err := st.ListReleases(t.Context(), "", 10); err != nil || len(rows) != 0 {
		t.Fatalf("partial release: %v %v", rows, err)
	}
}

func TestChecksumFilenamesAndAndroidABIs(t *testing.T) {
	sha := strings.Repeat("b", 64)
	origin := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(sha + "  Wisp x86.apk\n" + sha + " *one/app.apk\n" + strings.Repeat("c", 64) + "  two/app.apk\n"))
	}))
	defer origin.Close()
	s := NewServer(config.Config{}, store.NewMemory(), nil, Options{GitHubAPIBase: origin.URL, OAuthHTTPClient: origin.Client()})
	sums := s.fetchGitHubChecksums(t.Context(), []githubReleaseAsset{{Name: "SHA256SUMS", BrowserDownloadURL: origin.URL}})
	if sums["Wisp x86.apk"] != sha || sums["app.apk"] != "" || sums["Wisp"] != "" {
		t.Fatalf("incorrect checksum matching: %v", sums)
	}
	for name, want := range map[string]string{"wisp-x86.apk": "x86", "wisp-x86_64.apk": "x86_64", "wisp-arm64.apk": "arm64-v8a", "wisp-riscv64.apk": "", "wisp.apk": "universal"} {
		if got := inferAndroidABI(name); got != want {
			t.Errorf("%s: got %q want %q", name, got, want)
		}
	}
}
