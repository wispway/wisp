package api

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

func TestOAuthS256Contract(t *testing.T) {
	const verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
	const challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
	if !isValidPKCEChallenge(challenge) || !verifyPKCES256(verifier, challenge) {
		t.Fatal("RFC 7636 example rejected")
	}
	for _, bad := range []string{challenge + "A", challenge + "=", challenge[:42] + "B"} {
		if isValidPKCEChallenge(bad) {
			t.Errorf("accepted malformed challenge %s", bad)
		}
	}
	for _, suffix := range []string{"~.", "!", " "} {
		v := verifier + suffix
		sum := sha256.Sum256([]byte(v))
		if verifyPKCES256(v, base64.RawURLEncoding.EncodeToString(sum[:])) != (suffix == "~.") {
			t.Errorf("wrong verifier handling for %q", suffix)
		}
	}
	for _, suffix := range []string{"?", "#"} {
		if isAllowedClientRedirectURI("wisp://oauth/callback" + suffix) {
			t.Error("accepted callback delimiter")
		}
	}
}

type failedProviderStore struct{ store.Store }

func (s failedProviderStore) UpdateUser(context.Context, string, store.UserPatch, time.Time) (model.User, error) {
	return model.User{}, store.ErrRevisionConflict
}

func TestOAuthClientStateAndStableCallbackURL(t *testing.T) {
	ctx := context.Background()
	st := store.NewMemory()
	const email = "member@example.org"
	_, err := st.RegisterUser(ctx, store.RegisterUserParams{User: model.User{ID: "u", Email: email, Username: "member"}, DeferSession: true, Now: time.Now()})
	if err != nil {
		t.Fatal(err)
	}
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/token":
			if r.FormValue("redirect_uri") != "https://sync.example.org/v1/auth/oauth/google/callback" {
				t.Error("token request changed redirect URI")
			}
			writeJSON(w, 200, map[string]string{"access_token": "mock"})
		case "/user":
			writeJSON(w, 200, map[string]any{"email": email, "verified_email": true})
		default:
			http.NotFound(w, r)
		}
	}))
	defer upstream.Close()
	srv := NewServer(config.Config{TrustProxy: true, OAuthGoogleClientID: "client", OAuthGoogleClientSecret: "test", OAuthGoogleAuthURL: "https://example.org/start", OAuthGoogleTokenURL: upstream.URL + "/token", OAuthGoogleUserURL: upstream.URL + "/user"}, st, nil)
	handler := srv.Handler()
	for _, result := range []string{"code=unsaved", "code=abc", "error=access_denied"} {
		if result == "code=unsaved" {
			srv.store = failedProviderStore{st}
		} else {
			srv.store = st
		}
		req := httptest.NewRequest("GET", "/v1/auth/oauth/google/start?redirect_uri=wisp%3A%2F%2Foauth%2Fcallback&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256&client_state=mobile", nil)
		req.Header.Set("X-Forwarded-Host", "sync.example.org")
		req.Header.Set("X-Forwarded-Proto", "https")
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, req)
		location, err := url.Parse(w.Header().Get("Location"))
		if err != nil || location.Query().Get("state") == "" {
			t.Fatalf("invalid start response %v", w)
		}
		req = httptest.NewRequest("GET", "/v1/auth/oauth/google/callback?state="+url.QueryEscape(location.Query().Get("state"))+"&"+result, nil)
		w = httptest.NewRecorder()
		handler.ServeHTTP(w, req)
		location, err = url.Parse(w.Header().Get("Location"))
		if result == "code=unsaved" {
			if err != nil || location.Query().Get("code") != "" || location.Query().Get("error") != "server_error" {
				t.Fatalf("login despite failed provider persistence: %v", location)
			}
			continue
		}
		if err != nil || location.Query().Get("client_state") != "mobile" || location.Query().Get(strings.Split(result, "=")[0]) == "" {
			t.Fatalf("invalid callback %v", location)
		}
	}
	user, err := st.GetUserByID(ctx, "u")
	if err != nil || strings.Join(user.OAuthProviders, ",") != "google" {
		t.Fatalf("provider not persisted: %v", err)
	}
}
