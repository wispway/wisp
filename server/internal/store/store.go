package store

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"github.com/wispway/wisp/server/internal/model"
)

var (
	ErrNotFound         = errors.New("not found")
	ErrAlreadyExists    = errors.New("already exists")
	ErrInvalidInvite    = errors.New("invalid invite code")
	ErrTokenReused      = errors.New("refresh token reuse detected")
	ErrTokenInvalid     = errors.New("refresh token invalid or expired")
	ErrRevisionConflict = errors.New("sync revision conflict")
	ErrUserDisabled     = errors.New("user account disabled")
	ErrDeviceRevoked    = errors.New("device revoked")
)

type RegisterUserParams struct {
	User          model.User
	InviteCode    string
	RequireInvite bool // Fallback only until the first persisted policy update.
	DeferSession  bool // OAuth clients supply the real device at exchange time.
	InitialDevice model.Device
	RefreshToken  model.RefreshToken
	Now           time.Time
}

type SaveSyncParams struct {
	UserID           string
	DeviceID         string
	SchemaVersion    int
	ExpectedRevision *int64
	PayloadJSON      json.RawMessage
	VaultJSON        json.RawMessage
	PreserveVault    bool
	rollback         bool
	MaxSnapshots     int
	Now              time.Time
}

type UserPatch struct {
	Disabled         *bool
	Role             *string
	PasswordHash     *string
	AvatarURL        *string
	AddOAuthProvider *string
}

type AuditFilter struct {
	ActorUserID string
	Action      string
	Limit       int
	Offset      int
}

// Store defines the transactional persistence boundary implemented by PostgreSQL and MemoryStore.
type Store interface {
	Ping(ctx context.Context) error
	Close()

	// Auth & Users
	RegisterUser(ctx context.Context, params RegisterUserParams) (model.User, error)
	EnsureBootstrapAdmin(ctx context.Context, user model.User) (created bool, err error)
	FindUserByEmail(ctx context.Context, email string) (model.User, error)
	FindUserByEmailOrUsername(ctx context.Context, identifier string) (model.User, error)
	GetUserByID(ctx context.Context, userID string) (model.User, error)
	ChangePassword(ctx context.Context, userID, expectedPasswordHash, newPasswordHash, keepDeviceID string, generation int64, now time.Time) error

	// Devices & Refresh Tokens
	UpsertDeviceAndIssueRefresh(ctx context.Context, device model.Device, token model.RefreshToken, expectedPasswordHash string) (int64, error)
	GetDevice(ctx context.Context, userID, deviceID string) (model.Device, error)
	TouchDevice(ctx context.Context, userID, deviceID, ip string, now time.Time) error
	ListDevices(ctx context.Context, userID string) ([]model.Device, error)
	RevokeDevice(ctx context.Context, userID, deviceID string, expectedGeneration *int64, now time.Time) error
	RotateRefreshToken(ctx context.Context, oldTokenHash string, nextToken model.RefreshToken, now time.Time) (model.User, model.Device, error)

	// Cloud Sync & Snapshots
	GetSyncState(ctx context.Context, userID string) (model.SyncState, error)
	SaveSyncState(ctx context.Context, params SaveSyncParams) (model.SyncState, error)
	ListSyncSnapshots(ctx context.Context, userID string, limit int) ([]model.SyncSnapshot, error)
	RollbackSyncState(ctx context.Context, userID string, targetRevision int64, deviceID string, maxSnapshots int, now time.Time) (model.SyncState, error)

	// Distribution (Releases & Policy Data)
	LatestRelease(ctx context.Context, platform string) (model.AppRelease, error)
	ListReleases(ctx context.Context, platform string, limit int) ([]model.AppRelease, error)
	UpsertRelease(ctx context.Context, rel model.AppRelease) (model.AppRelease, error)
	// UpsertReleases publishes all platforms in one transaction.
	UpsertReleases(ctx context.Context, releases []model.AppRelease) ([]model.AppRelease, error)
	LatestPolicyBundle(ctx context.Context) (model.PolicyBundle, error)
	CreatePolicyBundle(ctx context.Context, bundle model.PolicyBundle) (model.PolicyBundle, error)

	// Invites & Admin
	CreateInvite(ctx context.Context, invite model.InviteCode) (model.InviteCode, error)
	ListInvites(ctx context.Context, limit, offset int) ([]model.InviteCode, error)
	RevokeInvite(ctx context.Context, code string) error
	ListUsers(ctx context.Context, query string, limit, offset int) ([]model.User, error)
	UpdateUser(ctx context.Context, userID string, patch UserPatch, now time.Time) (model.User, error)
	GetAdminStats(ctx context.Context) (model.AdminStats, error)
	GetServerSettings(ctx context.Context, defaultRequireInvite bool) (model.ServerSettings, error)
	UpdateServerSettings(ctx context.Context, requireInvite bool, now time.Time) (model.ServerSettings, error)

	// Announcements
	ListAnnouncements(ctx context.Context, activeOnly bool) ([]model.Announcement, error)
	UpsertAnnouncement(ctx context.Context, item model.Announcement, expected *time.Time) (model.Announcement, error)
	DeleteAnnouncement(ctx context.Context, id string, expected *time.Time) error

	// Audit Logs
	AppendAuditLog(ctx context.Context, entry model.AuditLog) error
	ListAuditLogs(ctx context.Context, filter AuditFilter) ([]model.AuditLog, error)
}
