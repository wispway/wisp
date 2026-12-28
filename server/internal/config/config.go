package config

import (
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// Config holds runtime configuration loaded from environment variables.
type Config struct {
	ListenAddr              string
	DatabaseURL             string
	JWTSecret               []byte
	AccessTTL               time.Duration
	RefreshTTL              time.Duration
	RequireInvite           bool
	MaxSnapshots            int
	MaxSyncBodyBytes        int64
	TrustProxy              bool
	PublicBaseURL           string
	SiteDir                 string
	CORSOrigins             []string
	BootstrapAdminEmail     string
	BootstrapAdminPassword  string
	BootstrapAdminUsername  string
	LogLevel                string
	OAuthGitHubClientID     string
	OAuthGitHubClientSecret string
	OAuthGoogleClientID     string
	OAuthGoogleClientSecret string
	OAuthGitHubAuthURL      string
	OAuthGitHubTokenURL     string
	OAuthGitHubUserURL      string
	OAuthGitHubEmailsURL    string
	OAuthGoogleAuthURL      string
	OAuthGoogleTokenURL     string
	OAuthGoogleUserURL      string
}

// EnabledOAuthProviders returns configured OAuth provider identifiers in deterministic order.
func (c Config) EnabledOAuthProviders() []string {
	out := make([]string, 0, 2)
	if c.OAuthGitHubClientID != "" && c.OAuthGitHubClientSecret != "" {
		out = append(out, "github")
	}
	if c.OAuthGoogleClientID != "" && c.OAuthGoogleClientSecret != "" {
		out = append(out, "google")
	}
	return out
}

// LoadFromEnv loads and validates server configuration from environment variables.
func LoadFromEnv() (Config, error) {
	cfg := Config{
		ListenAddr:              envString("WISP_LISTEN_ADDR", ":8080"),
		DatabaseURL:             strings.TrimSpace(os.Getenv("WISP_DATABASE_URL")),
		JWTSecret:               []byte(strings.TrimSpace(os.Getenv("WISP_JWT_SECRET"))),
		AccessTTL:               envDuration("WISP_ACCESS_TTL", 15*time.Minute),
		RefreshTTL:              envDuration("WISP_REFRESH_TTL", 30*24*time.Hour),
		RequireInvite:           envBool("WISP_REQUIRE_INVITE", true),
		MaxSnapshots:            envInt("WISP_MAX_SNAPSHOTS", 20),
		MaxSyncBodyBytes:        envInt64("WISP_MAX_SYNC_BODY_BYTES", 16*1024*1024),
		TrustProxy:              envBool("WISP_TRUST_PROXY", false),
		PublicBaseURL:           strings.TrimRight(strings.TrimSpace(os.Getenv("WISP_PUBLIC_BASE_URL")), "/"),
		SiteDir:                 strings.TrimSpace(os.Getenv("WISP_SITE_DIR")),
		CORSOrigins:             splitCSV(os.Getenv("WISP_CORS_ORIGINS")),
		BootstrapAdminEmail:     strings.ToLower(strings.TrimSpace(os.Getenv("WISP_BOOTSTRAP_ADMIN_EMAIL"))),
		BootstrapAdminPassword:  os.Getenv("WISP_BOOTSTRAP_ADMIN_PASSWORD"),
		BootstrapAdminUsername:  strings.TrimSpace(os.Getenv("WISP_BOOTSTRAP_ADMIN_USERNAME")),
		LogLevel:                strings.ToLower(envString("WISP_LOG_LEVEL", "info")),
		OAuthGitHubClientID:     strings.TrimSpace(os.Getenv("WISP_OAUTH_GITHUB_CLIENT_ID")),
		OAuthGitHubClientSecret: strings.TrimSpace(os.Getenv("WISP_OAUTH_GITHUB_CLIENT_SECRET")),
		OAuthGoogleClientID:     strings.TrimSpace(os.Getenv("WISP_OAUTH_GOOGLE_CLIENT_ID")),
		OAuthGoogleClientSecret: strings.TrimSpace(os.Getenv("WISP_OAUTH_GOOGLE_CLIENT_SECRET")),
		OAuthGitHubAuthURL:      envString("WISP_OAUTH_GITHUB_AUTH_URL", "https://github.com/login/oauth/authorize"),
		OAuthGitHubTokenURL:     envString("WISP_OAUTH_GITHUB_TOKEN_URL", "https://github.com/login/oauth/access_token"),
		OAuthGitHubUserURL:      envString("WISP_OAUTH_GITHUB_USER_URL", "https://api.github.com/user"),
		OAuthGitHubEmailsURL:    envString("WISP_OAUTH_GITHUB_EMAILS_URL", "https://api.github.com/user/emails"),
		OAuthGoogleAuthURL:      envString("WISP_OAUTH_GOOGLE_AUTH_URL", "https://accounts.google.com/o/oauth2/v2/auth"),
		OAuthGoogleTokenURL:     envString("WISP_OAUTH_GOOGLE_TOKEN_URL", "https://oauth2.googleapis.com/token"),
		OAuthGoogleUserURL:      envString("WISP_OAUTH_GOOGLE_USER_URL", "https://www.googleapis.com/oauth2/v2/userinfo"),
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

// Validate checks mandatory security invariants before startup.
func (c Config) Validate() error {
	if len(c.JWTSecret) < 32 {
		return errors.New("WISP_JWT_SECRET must be at least 32 bytes")
	}
	if c.AccessTTL < time.Minute || c.AccessTTL > 24*time.Hour {
		return fmt.Errorf("WISP_ACCESS_TTL out of range: %s", c.AccessTTL)
	}
	if c.RefreshTTL < time.Hour || c.RefreshTTL > 365*24*time.Hour {
		return fmt.Errorf("WISP_REFRESH_TTL out of range: %s", c.RefreshTTL)
	}
	if c.MaxSnapshots < 1 || c.MaxSnapshots > 200 {
		return fmt.Errorf("WISP_MAX_SNAPSHOTS out of range: %d", c.MaxSnapshots)
	}
	if c.MaxSyncBodyBytes < 64*1024 || c.MaxSyncBodyBytes > 32*1024*1024 {
		return fmt.Errorf("WISP_MAX_SYNC_BODY_BYTES out of range: %d", c.MaxSyncBodyBytes)
	}
	if c.BootstrapAdminEmail != "" && len(c.BootstrapAdminPassword) < 10 {
		return errors.New("WISP_BOOTSTRAP_ADMIN_PASSWORD must be at least 10 characters when WISP_BOOTSTRAP_ADMIN_EMAIL is set")
	}
	return nil
}

func envString(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

func envBool(key string, fallback bool) bool {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return fallback
	}
	b, err := strconv.ParseBool(v)
	if err != nil {
		return fallback
	}
	return b
}

func envInt(key string, fallback int) int {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return fallback
	}
	n, err := strconv.Atoi(v)
	if err != nil {
		return fallback
	}
	return n
}

func envInt64(key string, fallback int64) int64 {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return fallback
	}
	n, err := strconv.ParseInt(v, 10, 64)
	if err != nil {
		return fallback
	}
	return n
}

func envDuration(key string, fallback time.Duration) time.Duration {
	v := strings.TrimSpace(os.Getenv(key))
	if v == "" {
		return fallback
	}
	d, err := time.ParseDuration(v)
	if err != nil {
		return fallback
	}
	return d
}

func splitCSV(raw string) []string {
	if strings.TrimSpace(raw) == "" {
		return nil
	}
	parts := strings.Split(raw, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if t := strings.TrimSpace(p); t != "" {
			out = append(out, t)
		}
	}
	return out
}
