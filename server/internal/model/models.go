package model

import (
	"encoding/json"
	"errors"
	"math"
	"net/mail"
	"net/url"
	"sort"
	"strings"
	"time"
)

const (
	RoleUser  = "user"
	RoleAdmin = "admin"

	MaxSchemaVersion = 2
	MinVaultPBKDF2   = 100_000
)

var validPlatforms = map[string]bool{
	"android": true,
	"windows": true,
	"macos":   true,
	"ios":     true,
	"linux":   true,
	"web":     true,
}

var validReleasePlatforms = map[string]bool{
	"android": true,
	"windows": true,
	"macos":   true,
	"ios":     true,
}

type User struct {
	ID             string    `json:"accountId"`
	Email          string    `json:"email"`
	Username       string    `json:"username"`
	AvatarURL      string    `json:"avatarUrl,omitempty"`
	PasswordHash   string    `json:"-"`
	PasswordSet    bool      `json:"hasPassword"`
	OAuthProviders []string  `json:"oauthProviders,omitempty"`
	Role           string    `json:"role"`
	Disabled       bool      `json:"disabled"`
	InvitedByCode  *string   `json:"invitedByCode,omitempty"`
	CreatedAt      time.Time `json:"createdAt"`
	UpdatedAt      time.Time `json:"updatedAt"`
}

func DecodeOAuthProviders(raw string) []string {
	if strings.TrimSpace(raw) == "" {
		return nil
	}
	seen := make(map[string]bool)
	var out []string
	for _, part := range strings.Split(raw, ",") {
		p := strings.ToLower(strings.TrimSpace(part))
		if (p == "github" || p == "google") && !seen[p] {
			seen[p] = true
			out = append(out, p)
		}
	}
	sort.Strings(out)
	return out
}

func EncodeOAuthProviders(list []string) string {
	return strings.Join(DecodeOAuthProviders(strings.Join(list, ",")), ",")
}

func MergeOAuthProviders(existing []string, provider string) []string {
	return DecodeOAuthProviders(strings.Join(append(append([]string(nil), existing...), provider), ","))
}

type InviteCode struct {
	Code      string     `json:"code"`
	CreatedBy *string    `json:"createdBy,omitempty"`
	MaxUses   int        `json:"maxUses"`
	UsedCount int        `json:"usedCount"`
	ExpiresAt *time.Time `json:"expiresAt,omitempty"`
	Revoked   bool       `json:"revoked"`
	Note      string     `json:"note"`
	CreatedAt time.Time  `json:"createdAt"`
}

type Device struct {
	Generation int64     `json:"-"` // Access tokens from before device revocation must stay invalid after re-login.
	UserID     string    `json:"-"`
	DeviceID   string    `json:"deviceId"`
	Name       string    `json:"name"`
	Platform   string    `json:"platform"`
	AppVersion string    `json:"appVersion,omitempty"`
	LastIP     string    `json:"lastIp,omitempty"`
	LastSeenAt time.Time `json:"-"`
	LastSeenMs int64     `json:"lastSeenAtMs"`
	Revoked    bool      `json:"revoked,omitempty"`
	Current    bool      `json:"current"`
	CreatedAt  time.Time `json:"-"`
}

type RefreshToken struct {
	ID        string
	UserID    string
	DeviceID  string
	FamilyID  string
	TokenHash string
	ExpiresAt time.Time
	RotatedAt *time.Time
	RevokedAt *time.Time
	CreatedAt time.Time
}

type SyncState struct {
	UserID          string          `json:"-"`
	SchemaVersion   int             `json:"schemaVersion"`
	Revision        int64           `json:"revision"`
	PayloadJSON     json.RawMessage `json:"payload"`
	VaultJSON       json.RawMessage `json:"vault,omitempty"`
	UpdatedByDevice string          `json:"updatedByDevice,omitempty"`
	UpdatedAt       time.Time       `json:"-"`
	UpdatedAtMs     int64           `json:"updatedAtMs"`
}

type SyncSnapshot struct {
	ID            int64           `json:"id"`
	UserID        string          `json:"-"`
	Revision      int64           `json:"revision"`
	SchemaVersion int             `json:"schemaVersion"`
	PayloadJSON   json.RawMessage `json:"payload,omitempty"`
	VaultJSON     json.RawMessage `json:"vault,omitempty"`
	HasVault      bool            `json:"hasVault"`
	DeviceID      string          `json:"deviceId"`
	CreatedAt     time.Time       `json:"createdAt"`
	CreatedAtMs   int64           `json:"createdAtMs"`
}

type ReleaseAsset struct {
	Name        string `json:"name"`
	ABI         string `json:"abi,omitempty"`
	DownloadURL string `json:"downloadUrl"`
	SHA256      string `json:"sha256"`
	SizeBytes   int64  `json:"sizeBytes"`
}

type AppRelease struct {
	ID           int64          `json:"id"`
	Platform     string         `json:"platform"`
	VersionName  string         `json:"versionName"`
	VersionCode  int            `json:"versionCode"`
	ReleaseNotes string         `json:"releaseNotes"`
	Assets       []ReleaseAsset `json:"assets"`
	Published    bool           `json:"published"`
	CreatedAt    time.Time      `json:"createdAt"`
}

type PolicyBundle struct {
	ID          int64     `json:"id"`
	Version     string    `json:"version"`
	SHA256      string    `json:"sha256"`
	DownloadURL string    `json:"downloadUrl"`
	Notes       string    `json:"notes"`
	Published   bool      `json:"published"`
	CreatedAt   time.Time `json:"createdAt"`
}

type AuditLog struct {
	ID            int64           `json:"id"`
	ActorUserID   *string         `json:"actorUserId,omitempty"`
	ActorUsername string          `json:"actorUsername,omitempty"`
	ActorRole     string          `json:"actorRole,omitempty"`
	Action        string          `json:"action"`
	TargetType    string          `json:"targetType,omitempty"`
	TargetID      string          `json:"targetId,omitempty"`
	TargetLabel   string          `json:"targetLabel,omitempty"`
	IPAddress     string          `json:"ipAddress,omitempty"`
	Detail        json.RawMessage `json:"detail,omitempty"`
	CreatedAt     time.Time       `json:"createdAt"`
}

type AdminStats struct {
	TotalUsers        int `json:"totalUsers"`
	ActiveUsers       int `json:"activeUsers"`
	ActiveDevices     int `json:"activeDevices"`
	ActiveInviteCodes int `json:"activeInviteCodes"`
	SyncedAccounts    int `json:"syncedAccounts"`
}

type ServerSettings struct {
	RequireInvite  bool       `json:"requireInvite"`
	OAuthProviders []string   `json:"oauthProviders,omitempty"`
	UpdatedAt      *time.Time `json:"updatedAt,omitempty"`
}

type OAuthProviderInfo struct {
	ID      string `json:"id"`
	Label   string `json:"label"`
	AuthURL string `json:"authUrl"`
}

type Announcement struct {
	ID        string    `json:"id"`
	Title     string    `json:"title"`
	Body      string    `json:"body"`
	Level     string    `json:"level"`
	Active    bool      `json:"active"`
	CreatedAt time.Time `json:"createdAt"`
	UpdatedAt time.Time `json:"updatedAt"`
}

func ValidAnnouncementLevel(level string) bool {
	switch strings.ToLower(strings.TrimSpace(level)) {
	case "info", "warn", "critical":
		return true
	default:
		return false
	}
}

// NormalizeEmail validates and canonicalizes an email address.
func NormalizeEmail(raw string) (string, error) {
	trimmed := strings.ToLower(strings.TrimSpace(raw))
	if trimmed == "" || len(trimmed) > 254 {
		return "", errors.New("请输入有效邮箱地址")
	}
	parsed, err := mail.ParseAddress(trimmed)
	if err != nil || parsed.Address != trimmed || !strings.Contains(trimmed, "@") {
		return "", errors.New("请输入有效邮箱地址")
	}
	domain := trimmed[strings.LastIndex(trimmed, "@")+1:]
	if !strings.Contains(domain, ".") || strings.HasPrefix(domain, ".") || strings.HasSuffix(domain, ".") {
		return "", errors.New("请输入有效邮箱地址")
	}
	return trimmed, nil
}

// NormalizeUsername checks display username bounds and generates a safe default from email if empty.
func NormalizeUsername(raw, email string) (string, error) {
	u := strings.TrimSpace(raw)
	if u == "" && email != "" {
		local := email[:strings.Index(email, "@")]
		u = local
		if len(u) < 3 {
			u = u + "_wisp"
		}
		if len(u) > 32 {
			u = u[:32]
		}
	}
	if len(u) < 3 || len(u) > 32 {
		return "", errors.New("用户名需为 3 至 32 位字符")
	}
	if strings.ContainsAny(u, "\r\n\t ") {
		return "", errors.New("用户名不能包含空白字符")
	}
	return u, nil
}

// NormalizeAvatarURL keeps only safe HTTPS avatar URLs within reasonable bounds.
func NormalizeAvatarURL(raw string) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" || len(trimmed) > 512 || strings.ContainsAny(trimmed, " \r\n\t") {
		return ""
	}
	u, err := url.Parse(trimmed)
	if err != nil || !strings.EqualFold(u.Scheme, "https") || u.Hostname() == "" || u.User != nil {
		return ""
	}
	host := strings.ToLower(u.Hostname())
	if u.Port() != "" && u.Port() != "443" || strings.HasSuffix(u.Host, ":") {
		return ""
	}
	if host != "avatars.githubusercontent.com" && host != "googleusercontent.com" && !strings.HasSuffix(host, ".googleusercontent.com") {
		return ""
	}
	normalized := u.String()
	if len(normalized) > 512 {
		return ""
	}
	return normalized
}

// ValidPlatform checks whether platform is an accepted Wisp client platform.
func ValidPlatform(p string) bool {
	return validPlatforms[strings.ToLower(strings.TrimSpace(p))]
}

// ValidReleasePlatform checks whether platform is a valid distributable client target.
func ValidReleasePlatform(p string) bool {
	return validReleasePlatforms[strings.ToLower(strings.TrimSpace(p))]
}

// SyncPayloadHeader mirrors :core's SyncPayload v2 contract for strict server-side validation.
type syncRecordEnvelope struct {
	ID             string          `json:"id"`
	UpdatedAtMs    *int64          `json:"updatedAtMs"`
	OriginDeviceID string          `json:"originDeviceId"`
	Deleted        bool            `json:"deleted"`
	Value          json.RawMessage `json:"value"`
}

type syncPayloadEnvelope struct {
	SchemaVersion      *int                 `json:"schemaVersion"`
	Revision           int64                `json:"revision"`
	UpdatedAtMs        int64                `json:"updatedAtMs"`
	GlobalRules        []syncRecordEnvelope `json:"globalRules"`
	AdSettings         *syncRecordEnvelope  `json:"adSettings"`
	AndroidAppPolicies []syncRecordEnvelope `json:"androidAppPolicies"`
	WindowsAppPolicies []syncRecordEnvelope `json:"windowsAppPolicies"`
	Scenes             []syncRecordEnvelope `json:"scenes"`
	CustomGroups       []syncRecordEnvelope `json:"customGroups"`
	ServicePolicies    []syncRecordEnvelope `json:"servicePolicies"`
	ProxyChains        []syncRecordEnvelope `json:"proxyChains"`
	CustomRuleSets     []syncRecordEnvelope `json:"customRuleSets"`
	DnsMappings        []syncRecordEnvelope `json:"dnsMappings"`
	FavoriteNodes      []syncRecordEnvelope `json:"favoriteNodes"`
}

type encryptedVaultEnvelope struct {
	Version       *int    `json:"version"`
	Algorithm     *string `json:"algorithm"`
	KDF           *string `json:"kdf"`
	Iterations    *int    `json:"iterations"`
	SaltB64       string  `json:"saltB64"`
	IVB64         string  `json:"ivB64"`
	CiphertextB64 string  `json:"ciphertextB64"`
}

// DefaultEmptySyncPayload returns a canonical empty SyncPayload v2 JSON object.
func DefaultEmptySyncPayload() json.RawMessage {
	return json.RawMessage(`{"schemaVersion":2,"revision":0,"updatedAtMs":0}`)
}

// ValidateSyncPayload enforces the exact same structural invariants as :core's SyncPayload.isSupported().
func ValidateSyncPayload(raw json.RawMessage) (schemaVersion int, revision int64, err error) {
	if len(raw) == 0 {
		return 0, 0, errors.New("sync payload is required")
	}
	sv := MaxSchemaVersion
	empty := []syncRecordEnvelope{}
	p := &syncPayloadEnvelope{
		SchemaVersion: &sv, GlobalRules: empty, AndroidAppPolicies: empty, WindowsAppPolicies: empty,
		Scenes: empty, CustomGroups: empty, ServicePolicies: empty, ProxyChains: empty,
		CustomRuleSets: empty, DnsMappings: empty, FavoriteNodes: empty,
	}
	if err := json.Unmarshal(raw, &p); err != nil || p == nil {
		return 0, 0, errors.New("invalid sync payload JSON")
	}
	if p.SchemaVersion == nil || *p.SchemaVersion < 1 || *p.SchemaVersion > MaxSchemaVersion {
		return 0, 0, errors.New("unsupported sync schemaVersion")
	}
	if p.Revision < 0 || p.Revision >= math.MaxInt64 {
		return 0, 0, errors.New("invalid sync revision")
	}
	for _, list := range []struct {
		records []syncRecordEnvelope
		kind    string
	}{
		{p.GlobalRules, "rule"}, {p.AndroidAppPolicies, "app"}, {p.WindowsAppPolicies, "app"},
		{p.Scenes, "scene"}, {p.CustomGroups, "group"}, {p.ServicePolicies, "service"}, {p.ProxyChains, "chain"},
		{p.CustomRuleSets, "ruleset"}, {p.DnsMappings, "dns"}, {p.FavoriteNodes, "favorite"},
	} {
		if list.records == nil {
			return 0, 0, errors.New("sync records must be an array")
		}
		for _, rec := range list.records {
			if err := validateRecord(rec, list.kind); err != nil {
				return 0, 0, err
			}
		}
	}
	if p.AdSettings != nil {
		if err := validateRecord(*p.AdSettings, "ads"); err != nil {
			return 0, 0, err
		}
	}
	return *p.SchemaVersion, p.Revision, nil
}

func validateRecord(rec syncRecordEnvelope, kind string) error {
	if strings.TrimSpace(rec.ID) == "" || rec.UpdatedAtMs == nil {
		return errors.New("sync record requires id and updatedAtMs")
	}
	if kind == "favorite" && !validFavoriteKey(rec.ID) {
		return errors.New("invalid favorite node key")
	}
	if kind == "dns" && !validMappingName(rec.ID) {
		return errors.New("invalid DNS mapping host")
	}
	if len(rec.Value) == 0 || string(rec.Value) == "null" {
		if rec.Deleted {
			return nil
		}
		return errors.New("non-deleted sync record must carry a value")
	}
	if kind == "favorite" {
		if string(rec.Value) != "true" && string(rec.Value) != "false" {
			return errors.New("favorite node value must be boolean")
		}
		return nil
	}
	if kind == "dns" && !rec.Deleted {
		var upstream string
		if json.Unmarshal(rec.Value, &upstream) != nil || !validSyncEndpoint(upstream, true) {
			return errors.New("invalid DNS upstream")
		}
		return nil
	}
	if kind == "app" || kind == "dns" {
		if rec.Value[0] != '"' {
			return errors.New("sync record value must be a string")
		}
		return nil
	}
	var obj map[string]json.RawMessage
	if err := json.Unmarshal(rec.Value, &obj); err != nil {
		return errors.New("sync record value must be an object")
	}
	if kind == "ads" {
		return nil
	}
	key := "id"
	if kind == "service" {
		key = "serviceId"
	}
	var id string
	if json.Unmarshal(obj[key], &id) != nil || id != rec.ID {
		return errors.New("sync record inner key does not match record id")
	}
	var fields []string
	switch kind {
	case "rule":
		fields = []string{"type", "value", "target"}
	case "scene":
		fields = []string{"name", "trigger"}
	case "group", "chain":
		fields = []string{"name"}
	case "ruleset":
		fields = []string{"name", "url"}
		if !rec.Deleted && !validRuleSet(rec, obj) {
			return errors.New("invalid custom rule set")
		}
	}
	for _, field := range fields {
		if raw := obj[field]; len(raw) == 0 || raw[0] != '"' {
			return errors.New("invalid sync record field: " + field)
		}
	}
	if kind == "chain" {
		for _, field := range []string{"front", "exit"} {
			if raw := obj[field]; len(raw) == 0 || raw[0] != '{' {
				return errors.New("invalid proxy chain hop")
			}
		}
	}
	return nil
}

// ValidateEncryptedVault verifies that an optional E2EE vault blob carries valid zero-knowledge crypto headers.
// Missing fields default to Wisp :core's EncryptedVaultBlob v1 defaults (when omitted by kotlinx.serialization).
func ValidateEncryptedVault(raw json.RawMessage) error {
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "" || trimmed == "null" {
		return nil
	}
	version, algorithm, kdf, iterations := 1, "AES-256-GCM", "PBKDF2WithHmacSHA256", 120_000
	v := encryptedVaultEnvelope{Version: &version, Algorithm: &algorithm, KDF: &kdf, Iterations: &iterations}
	if err := json.Unmarshal(raw, &v); err != nil {
		return errors.New("invalid encrypted vault JSON")
	}
	if v.Version == nil || v.Algorithm == nil || v.KDF == nil || v.Iterations == nil ||
		*v.Version != 1 || *v.Algorithm != "AES-256-GCM" || *v.KDF != "PBKDF2WithHmacSHA256" || *v.Iterations < MinVaultPBKDF2 || *v.Iterations > 1_000_000 {
		return errors.New("unsupported vault encryption parameters")
	}
	if strings.TrimSpace(v.SaltB64) == "" || strings.TrimSpace(v.IVB64) == "" || strings.TrimSpace(v.CiphertextB64) == "" {
		return errors.New("incomplete encrypted vault payload")
	}
	return nil
}
