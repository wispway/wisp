package model

import (
	"encoding/json"
	"errors"
	"math"
	"net/mail"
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
	ID            string    `json:"accountId"`
	Email         string    `json:"email"`
	Username      string    `json:"username"`
	PasswordHash  string    `json:"-"`
	Role          string    `json:"role"`
	Disabled      bool      `json:"disabled"`
	InvitedByCode *string   `json:"invitedByCode,omitempty"`
	CreatedAt     time.Time `json:"createdAt"`
	UpdatedAt     time.Time `json:"updatedAt"`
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
	ID          int64           `json:"id"`
	ActorUserID *string         `json:"actorUserId,omitempty"`
	ActorRole   string          `json:"actorRole,omitempty"`
	Action      string          `json:"action"`
	TargetType  string          `json:"targetType,omitempty"`
	TargetID    string          `json:"targetId,omitempty"`
	IPAddress   string          `json:"ipAddress,omitempty"`
	Detail      json.RawMessage `json:"detail,omitempty"`
	CreatedAt   time.Time       `json:"createdAt"`
}

type AdminStats struct {
	TotalUsers        int `json:"totalUsers"`
	ActiveUsers       int `json:"activeUsers"`
	ActiveDevices     int `json:"activeDevices"`
	ActiveInviteCodes int `json:"activeInviteCodes"`
	SyncedAccounts    int `json:"syncedAccounts"`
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
	UpdatedAtMs    int64           `json:"updatedAtMs"`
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
}

type encryptedVaultEnvelope struct {
	Version       int    `json:"version"`
	KDF           string `json:"kdf"`
	Iterations    int    `json:"iterations"`
	SaltB64       string `json:"saltB64"`
	IVB64         string `json:"ivB64"`
	CiphertextB64 string `json:"ciphertextB64"`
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
	var p syncPayloadEnvelope
	if err := json.Unmarshal(raw, &p); err != nil {
		return 0, 0, errors.New("invalid sync payload JSON")
	}
	sv := MaxSchemaVersion
	if p.SchemaVersion != nil {
		sv = *p.SchemaVersion
	}
	if sv < 1 || sv > MaxSchemaVersion {
		return 0, 0, errors.New("unsupported sync schemaVersion")
	}
	if p.Revision < 0 || p.Revision >= math.MaxInt64 {
		return 0, 0, errors.New("invalid sync revision")
	}
	validateList := func(items []syncRecordEnvelope, innerKey string) error {
		for _, rec := range items {
			if err := validateRecord(rec, innerKey); err != nil {
				return err
			}
		}
		return nil
	}
	if err := validateList(p.GlobalRules, "id"); err != nil {
		return 0, 0, err
	}
	if p.AdSettings != nil {
		if err := validateRecord(*p.AdSettings, ""); err != nil {
			return 0, 0, err
		}
	}
	if err := validateList(p.AndroidAppPolicies, ""); err != nil {
		return 0, 0, err
	}
	if err := validateList(p.WindowsAppPolicies, ""); err != nil {
		return 0, 0, err
	}
	if err := validateList(p.Scenes, "id"); err != nil {
		return 0, 0, err
	}
	if err := validateList(p.CustomGroups, "id"); err != nil {
		return 0, 0, err
	}
	if err := validateList(p.ServicePolicies, "serviceId"); err != nil {
		return 0, 0, err
	}
	if err := validateList(p.ProxyChains, "id"); err != nil {
		return 0, 0, err
	}
	return sv, p.Revision, nil
}

func validateRecord(rec syncRecordEnvelope, innerKey string) error {
	if strings.TrimSpace(rec.ID) == "" {
		return errors.New("sync record id cannot be blank")
	}
	if rec.Deleted {
		return nil
	}
	trimmed := strings.TrimSpace(string(rec.Value))
	if trimmed == "" || trimmed == "null" {
		return errors.New("non-deleted sync record must carry a value")
	}
	if innerKey != "" {
		var obj map[string]json.RawMessage
		if err := json.Unmarshal(rec.Value, &obj); err != nil {
			return errors.New("sync record value must be an object")
		}
		var idVal string
		if rawKey, ok := obj[innerKey]; !ok || json.Unmarshal(rawKey, &idVal) != nil || idVal != rec.ID {
			return errors.New("sync record inner key does not match record id")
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
	var v encryptedVaultEnvelope
	if err := json.Unmarshal(raw, &v); err != nil {
		return errors.New("invalid encrypted vault JSON")
	}
	if v.Version == 0 {
		v.Version = 1
	}
	if strings.TrimSpace(v.KDF) == "" {
		v.KDF = "PBKDF2WithHmacSHA256"
	}
	if v.Iterations == 0 {
		v.Iterations = 120_000
	}
	if v.Version != 1 || v.KDF != "PBKDF2WithHmacSHA256" || v.Iterations < MinVaultPBKDF2 {
		return errors.New("unsupported vault encryption parameters")
	}
	if strings.TrimSpace(v.SaltB64) == "" || strings.TrimSpace(v.IVB64) == "" || strings.TrimSpace(v.CiphertextB64) == "" {
		return errors.New("incomplete encrypted vault payload")
	}
	return nil
}
