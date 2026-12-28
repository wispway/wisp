package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/wispway/wisp/server/internal/config"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
	"github.com/wispway/wisp/server/internal/web"
)

const (
	defaultJSONBodyLimit = 1 * 1024 * 1024 // 1 MiB for non-sync endpoints
)

// Server wires HTTP routes, middleware, rate limiting, and persistence.
type Server struct {
	cfg             config.Config
	store           store.Store
	logger          *slog.Logger
	nowFn           func() time.Time
	authLimiter     *middleware.RateLimiter
	generalLimiter  *middleware.RateLimiter
	oauth           *oauthMemStore
	oauthHTTPClient *http.Client
	githubAPIBase   string
}

// Options allows tests to override clock, rate limits, or outbound OAuth HTTP client.
type Options struct {
	NowFn           func() time.Time
	AuthLimiter     *middleware.RateLimiter
	GeneralLimiter  *middleware.RateLimiter
	OAuthHTTPClient *http.Client
	GitHubAPIBase   string
}

// NewServer constructs an API server ready to serve traffic.
func NewServer(cfg config.Config, st store.Store, logger *slog.Logger, opts ...Options) *Server {
	if logger == nil {
		logger = slog.New(slog.NewTextHandler(io.Discard, nil))
	}
	var opt Options
	if len(opts) > 0 {
		opt = opts[0]
	}
	if opt.NowFn == nil {
		opt.NowFn = time.Now
	}
	if opt.AuthLimiter == nil {
		// 15 auth attempts per minute per IP (burst 20)
		opt.AuthLimiter = middleware.NewRateLimiter(15, time.Minute, 20)
	}
	if opt.GeneralLimiter == nil {
		// 180 API requests per minute per IP (burst 60)
		opt.GeneralLimiter = middleware.NewRateLimiter(180, time.Minute, 60)
	}
	oauthClient := opt.OAuthHTTPClient
	if oauthClient == nil {
		oauthClient = &http.Client{Timeout: 15 * time.Second}
	}
	return &Server{
		cfg:             cfg,
		store:           st,
		logger:          logger,
		nowFn:           opt.NowFn,
		authLimiter:     opt.AuthLimiter,
		generalLimiter:  opt.GeneralLimiter,
		oauth:           newOAuthMemStore(),
		oauthHTTPClient: oauthClient,
		githubAPIBase:   opt.GitHubAPIBase,
	}
}

// Handler builds the full HTTP handler tree with security middleware.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	authMW := middleware.Authenticate(s.cfg.JWTSecret, s.store, s.nowFn)
	adminMW := func(h http.Handler) http.Handler {
		return authMW(middleware.RequireAdmin(h))
	}
	rateAuth := func(ns string, fn http.HandlerFunc) http.Handler {
		return s.authLimiter.LimitByIP(ns, fn)
	}
	rateGeneral := func(fn http.HandlerFunc) http.Handler {
		return s.generalLimiter.LimitByIP("api", fn)
	}
	authed := func(fn http.HandlerFunc) http.Handler {
		return s.generalLimiter.LimitByIP("api", authMW(fn))
	}
	adminOnly := func(fn http.HandlerFunc) http.Handler {
		return s.generalLimiter.LimitByIP("admin", adminMW(fn))
	}

	// Embedded Single-Container Web Admin Console & Optional Static Site Hosting
	webHandler := web.Handler()
	if siteHandler := buildStaticSiteHandler(s.cfg.SiteDir); siteHandler != nil {
		// In Go 1.22+ ServeMux, "GET /" automatically serves both GET and HEAD.
		mux.Handle("GET /", siteHandler)
	} else {
		mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
			http.Redirect(w, r, "/admin/", http.StatusFound)
		})
	}
	mux.HandleFunc("GET /admin", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/admin/", http.StatusFound)
	})
	mux.Handle("GET /admin/{$}", webHandler)
	mux.Handle("HEAD /admin/{$}", webHandler)
	mux.Handle("GET /admin/assets/{file}", webHandler)
	mux.Handle("HEAD /admin/assets/{file}", webHandler)

	// Health & Readiness
	mux.HandleFunc("GET /healthz", s.handleHealthz)
	mux.HandleFunc("GET /readyz", s.handleReadyz)

	// Authentication (public, strictly rate-limited)
	mux.Handle("GET /v1/auth/config", rateGeneral(s.handleAuthConfig))
	mux.Handle("GET /v1/auth/oauth/{provider}/start", rateAuth("oauth_start", s.handleOAuthStart))
	mux.Handle("GET /v1/auth/oauth/{provider}/callback", rateAuth("oauth_callback", s.handleOAuthCallback))
	mux.Handle("POST /v1/auth/oauth/exchange", rateAuth("oauth_exchange", s.handleOAuthExchange))
	mux.Handle("POST /v1/auth/register", rateAuth("auth_register", s.handleRegister))
	mux.Handle("POST /v1/auth/login", rateAuth("auth_login", s.handleLogin))
	mux.Handle("POST /v1/auth/refresh", rateAuth("auth_refresh", s.handleRefresh))
	mux.Handle("POST /v1/auth/logout", authed(s.handleLogout))
	mux.Handle("POST /v1/auth/change-password", authed(s.handleChangePassword))

	// Account & Device Management
	mux.Handle("GET /v1/account/me", authed(s.handleAccountMe))
	mux.Handle("GET /v1/account/devices", authed(s.handleListDevices))
	mux.Handle("DELETE /v1/account/devices/{deviceId}", authed(s.handleRevokeDevice))

	// Cloud Sync & Rolling Snapshots
	mux.Handle("GET /v1/sync/state", authed(s.handleGetSyncState))
	mux.Handle("PUT /v1/sync/state", authed(s.handlePutSyncState))
	mux.Handle("GET /v1/sync/snapshots", authed(s.handleListSyncSnapshots))
	mux.Handle("POST /v1/sync/snapshots/{revision}/rollback", authed(s.handleRollbackSyncSnapshot))

	// Public Distribution & Announcements Feeds
	mux.Handle("GET /v1/releases/latest", rateGeneral(s.handleLatestRelease))
	mux.Handle("GET /v1/policy-data/latest", rateGeneral(s.handleLatestPolicyData))
	mux.Handle("GET /v1/announcements", rateGeneral(s.handlePublicAnnouncements))

	// Admin Control Plane
	mux.Handle("GET /admin/stats", adminOnly(s.handleAdminStats))
	mux.Handle("GET /admin/settings", adminOnly(s.handleAdminGetSettings))
	mux.Handle("PATCH /admin/settings", adminOnly(s.handleAdminPatchSettings))
	mux.Handle("GET /admin/invites", adminOnly(s.handleAdminListInvites))
	mux.Handle("POST /admin/invites", adminOnly(s.handleAdminCreateInvites))
	mux.Handle("DELETE /admin/invites/{code}", adminOnly(s.handleAdminRevokeInvite))
	mux.Handle("GET /admin/users", adminOnly(s.handleAdminListUsers))
	mux.Handle("PATCH /admin/users/{userId}", adminOnly(s.handleAdminPatchUser))
	mux.Handle("GET /admin/users/{userId}/devices", adminOnly(s.handleAdminListUserDevices))
	mux.Handle("DELETE /admin/users/{userId}/devices/{deviceId}", adminOnly(s.handleAdminRevokeUserDevice))
	mux.Handle("GET /admin/releases", adminOnly(s.handleAdminListReleases))
	mux.Handle("POST /admin/releases", adminOnly(s.handleAdminUpsertRelease))
	mux.Handle("POST /admin/releases/sync-github", adminOnly(s.handleAdminSyncGitHubRelease))
	mux.Handle("POST /admin/policy-data", adminOnly(s.handleAdminCreatePolicyData))
	mux.Handle("GET /admin/announcements", adminOnly(s.handleAdminListAnnouncements))
	mux.Handle("POST /admin/announcements", adminOnly(s.handleAdminUpsertAnnouncement))
	mux.Handle("DELETE /admin/announcements/{id}", adminOnly(s.handleAdminDeleteAnnouncement))
	mux.Handle("GET /admin/audit-logs", adminOnly(s.handleAdminAuditLogs))

	return middleware.Base(s.logger, s.cfg.TrustProxy, s.cfg.CORSOrigins, mux)
}

func buildStaticSiteHandler(siteDir string) http.Handler {
	dir := strings.TrimSpace(siteDir)
	if dir == "" {
		return nil
	}
	absDir, err := filepath.Abs(dir)
	if err != nil {
		return nil
	}
	indexInfo, err := os.Stat(filepath.Join(absDir, "index.html"))
	if err != nil || indexInfo.IsDir() {
		return nil
	}
	fs := http.FileServer(http.Dir(absDir))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		clean := path.Clean("/" + r.URL.Path)
		if strings.HasPrefix(clean, "/v1/") || clean == "/v1" || strings.HasPrefix(clean, "/admin/") || clean == "/admin" {
			http.NotFound(w, r)
			return
		}
		if clean != "/" {
			rel := strings.TrimPrefix(clean, "/")
			target := filepath.Join(absDir, filepath.FromSlash(rel))
			info, statErr := os.Stat(target)
			if statErr != nil || info.IsDir() {
				http.NotFound(w, r)
				return
			}
		}
		w.Header().Set("Cache-Control", "public, max-age=300")
		fs.ServeHTTP(w, r)
	})
}

func (s *Server) handleHealthz(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"status":  "ok",
		"service": "wisp-server",
	})
}

func (s *Server) handleReadyz(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Second)
	defer cancel()
	if err := s.store.Ping(ctx); err != nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{
			"status": "unavailable",
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"status": "ready",
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"message": message})
}

func decodeJSON(w http.ResponseWriter, r *http.Request, maxBytes int64, dst any) error {
	if maxBytes <= 0 {
		maxBytes = defaultJSONBodyLimit
	}
	r.Body = http.MaxBytesReader(w, r.Body, maxBytes)
	dec := json.NewDecoder(r.Body)
	if err := dec.Decode(dst); err != nil {
		var maxErr *http.MaxBytesError
		if errors.As(err, &maxErr) {
			return errBodyTooLarge
		}
		return errInvalidJSON
	}
	// Reject trailing garbage after the first JSON value.
	var extra any
	if err := dec.Decode(&extra); err != io.EOF {
		return errInvalidJSON
	}
	return nil
}

var (
	errBodyTooLarge = errors.New("request body too large")
	errInvalidJSON  = errors.New("invalid JSON request body")
)

func handleDecodeErr(w http.ResponseWriter, err error) {
	if errors.Is(err, errBodyTooLarge) {
		writeError(w, http.StatusRequestEntityTooLarge, "请求体超出大小限制")
		return
	}
	writeError(w, http.StatusBadRequest, "请求格式无效")
}

func (s *Server) recordAudit(r *http.Request, actorUserID *string, actorRole, action, targetType, targetID string, detail any) {
	var rawDetail json.RawMessage
	if detail != nil {
		if b, err := json.Marshal(detail); err == nil {
			rawDetail = b
		}
	}
	if len(rawDetail) == 0 {
		rawDetail = json.RawMessage(`{}`)
	}
	_ = s.store.AppendAuditLog(r.Context(), model.AuditLog{
		ActorUserID: actorUserID,
		ActorRole:   actorRole,
		Action:      action,
		TargetType:  targetType,
		TargetID:    targetID,
		IPAddress:   middleware.ClientIPFromContext(r.Context()),
		Detail:      rawDetail,
		CreatedAt:   s.nowFn().UTC(),
	})
}

func queryInt(r *http.Request, key string, fallback, minVal, maxVal int) int {
	raw := strings.TrimSpace(r.URL.Query().Get(key))
	if raw == "" {
		return fallback
	}
	v, err := strconv.Atoi(raw)
	if err != nil {
		return fallback
	}
	if v < minVal {
		return minVal
	}
	if v > maxVal {
		return maxVal
	}
	return v
}
