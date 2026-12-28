package store

import (
	"bytes"
	"context"
	"encoding/json"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/wispway/wisp/server/internal/model"
)

// MemoryStore is a concurrency-safe in-memory Store implementation used for fast unit/integration tests.
type MemoryStore struct {
	mu            sync.Mutex
	users         map[string]model.User
	invites       map[string]model.InviteCode
	devices       map[string]map[string]model.Device // userID -> deviceID -> Device
	refreshTokens map[string]model.RefreshToken      // tokenHash -> RefreshToken
	syncStates    map[string]model.SyncState
	snapshots     map[string][]model.SyncSnapshot
	releases      []model.AppRelease
	bundles       []model.PolicyBundle
	announcements map[string]model.Announcement
	auditLogs     []model.AuditLog
	settings      *model.ServerSettings
	nextSeq       int64
}

func NewMemory() *MemoryStore {
	return &MemoryStore{
		users:         make(map[string]model.User),
		invites:       make(map[string]model.InviteCode),
		devices:       make(map[string]map[string]model.Device),
		refreshTokens: make(map[string]model.RefreshToken),
		syncStates:    make(map[string]model.SyncState),
		snapshots:     make(map[string][]model.SyncSnapshot),
		announcements: make(map[string]model.Announcement),
	}
}

func (m *MemoryStore) Ping(context.Context) error { return nil }
func (m *MemoryStore) Close()                     {}

func (m *MemoryStore) RegisterUser(_ context.Context, params RegisterUserParams) (model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()

	code := strings.ToUpper(strings.TrimSpace(params.InviteCode))
	requireInvite := params.RequireInvite
	if m.settings != nil {
		requireInvite = m.settings.RequireInvite
	}
	if code == "" && requireInvite {
		return model.User{}, ErrInvalidInvite
	}

	for _, existing := range m.users {
		if existing.Email == params.User.Email || strings.EqualFold(existing.Username, params.User.Username) {
			return model.User{}, ErrAlreadyExists
		}
	}

	var usedCode *string
	if code != "" {
		inv, ok := m.invites[code]
		if !ok || inv.Revoked || inv.UsedCount >= inv.MaxUses || (inv.ExpiresAt != nil && !params.Now.Before(*inv.ExpiresAt)) {
			return model.User{}, ErrInvalidInvite
		}
		inv.UsedCount++
		m.invites[code] = inv
		usedCode = &code
	}

	u := params.User
	u.InvitedByCode = usedCode
	u.CreatedAt = params.Now
	u.UpdatedAt = params.Now
	m.users[u.ID] = u

	if params.DeferSession {
		return u, nil
	}
	d := params.InitialDevice
	d.UserID = u.ID
	d.LastSeenAt = params.Now
	d.LastSeenMs = params.Now.UnixMilli()
	d.CreatedAt = params.Now
	d.Revoked = false
	if m.devices[u.ID] == nil {
		m.devices[u.ID] = make(map[string]model.Device)
	}
	m.devices[u.ID][d.DeviceID] = d

	rt := params.RefreshToken
	rt.UserID = u.ID
	rt.DeviceID = d.DeviceID
	rt.CreatedAt = params.Now
	m.refreshTokens[rt.TokenHash] = rt

	return u, nil
}

func (m *MemoryStore) EnsureBootstrapAdmin(_ context.Context, user model.User) (bool, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, u := range m.users {
		if u.Email == user.Email {
			return false, nil
		}
	}
	user.Role = model.RoleAdmin
	user.PasswordSet = true
	m.users[user.ID] = user
	return true, nil
}

func (m *MemoryStore) FindUserByEmail(_ context.Context, email string) (model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, u := range m.users {
		if u.Email == email {
			return u, nil
		}
	}
	return model.User{}, ErrNotFound
}

func (m *MemoryStore) FindUserByEmailOrUsername(_ context.Context, identifier string) (model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	lower := strings.ToLower(strings.TrimSpace(identifier))
	for _, u := range m.users {
		if u.Email == lower || strings.EqualFold(u.Username, lower) {
			return u, nil
		}
	}
	return model.User{}, ErrNotFound
}

func (m *MemoryStore) GetUserByID(_ context.Context, userID string) (model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	u, ok := m.users[userID]
	if !ok {
		return model.User{}, ErrNotFound
	}
	return u, nil
}

func (m *MemoryStore) ChangePassword(_ context.Context, userID, expectedPasswordHash, newPasswordHash, keepDeviceID string, generation int64, now time.Time) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	u, ok := m.users[userID]
	if !ok {
		return ErrNotFound
	}
	if u.Disabled || u.PasswordHash != expectedPasswordHash {
		return ErrRevisionConflict
	}
	if keepDeviceID != "" {
		d, ok := m.devices[userID][keepDeviceID]
		if !ok || d.Revoked || d.Generation != generation {
			return ErrTokenInvalid
		}
	}
	u.PasswordHash = newPasswordHash
	u.PasswordSet = true
	u.UpdatedAt = now
	m.users[userID] = u
	for did, d := range m.devices[userID] {
		if keepDeviceID == "" || did != keepDeviceID {
			d.Revoked = true
			m.devices[userID][did] = d
		}
	}
	for hash, rt := range m.refreshTokens {
		if rt.UserID == userID && (keepDeviceID == "" || rt.DeviceID != keepDeviceID) && rt.RevokedAt == nil {
			t := now
			rt.RevokedAt = &t
			m.refreshTokens[hash] = rt
		}
	}
	return nil
}

func (m *MemoryStore) UpsertDeviceAndIssueRefresh(_ context.Context, device model.Device, token model.RefreshToken, expectedPasswordHash string) (int64, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	user, ok := m.users[device.UserID]
	if !ok || user.Disabled || user.PasswordHash != expectedPasswordHash {
		return 0, ErrTokenInvalid
	}
	previous := m.devices[device.UserID][device.DeviceID]
	device.Generation = previous.Generation
	if previous.Revoked {
		device.Generation++
	}
	if m.devices[device.UserID] == nil {
		m.devices[device.UserID] = make(map[string]model.Device)
	}
	device.Revoked = false
	device.LastSeenMs = device.LastSeenAt.UnixMilli()
	m.devices[device.UserID][device.DeviceID] = device
	m.refreshTokens[token.TokenHash] = token
	return device.Generation, nil
}

func (m *MemoryStore) GetDevice(_ context.Context, userID, deviceID string) (model.Device, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	d, ok := m.devices[userID][deviceID]
	if !ok {
		return model.Device{}, ErrNotFound
	}
	return d, nil
}

func (m *MemoryStore) TouchDevice(_ context.Context, userID, deviceID, ip string, now time.Time) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	d, ok := m.devices[userID][deviceID]
	if !ok {
		return nil
	}
	d.LastSeenAt = now
	d.LastSeenMs = now.UnixMilli()
	if ip != "" {
		d.LastIP = ip
	}
	m.devices[userID][deviceID] = d
	return nil
}

func (m *MemoryStore) ListDevices(_ context.Context, userID string) ([]model.Device, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]model.Device, 0)
	for _, d := range m.devices[userID] {
		if !d.Revoked {
			out = append(out, d)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].LastSeenAt.After(out[j].LastSeenAt) })
	return out, nil
}

func (m *MemoryStore) RevokeDevice(_ context.Context, userID, deviceID string, expectedGeneration *int64, now time.Time) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	d, ok := m.devices[userID][deviceID]
	if !ok {
		return ErrNotFound
	}
	if expectedGeneration != nil && d.Generation != *expectedGeneration {
		return ErrNotFound
	}
	d.Revoked = true
	m.devices[userID][deviceID] = d
	for hash, rt := range m.refreshTokens {
		if rt.UserID == userID && rt.DeviceID == deviceID && rt.RevokedAt == nil {
			t := now
			rt.RevokedAt = &t
			m.refreshTokens[hash] = rt
		}
	}
	return nil
}

func (m *MemoryStore) RotateRefreshToken(_ context.Context, oldTokenHash string, nextToken model.RefreshToken, now time.Time) (model.User, model.Device, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	cur, ok := m.refreshTokens[oldTokenHash]
	if !ok {
		return model.User{}, model.Device{}, ErrTokenInvalid
	}
	if cur.RotatedAt != nil || cur.RevokedAt != nil {
		for hash, rt := range m.refreshTokens {
			if rt.FamilyID == cur.FamilyID && rt.RevokedAt == nil {
				t := now
				rt.RevokedAt = &t
				m.refreshTokens[hash] = rt
			}
		}
		return model.User{}, model.Device{}, ErrTokenReused
	}
	if !now.Before(cur.ExpiresAt) {
		return model.User{}, model.Device{}, ErrTokenInvalid
	}
	u, ok := m.users[cur.UserID]
	if !ok {
		return model.User{}, model.Device{}, ErrNotFound
	}
	if u.Disabled {
		return model.User{}, model.Device{}, ErrUserDisabled
	}
	d, ok := m.devices[cur.UserID][cur.DeviceID]
	if !ok || d.Revoked {
		return model.User{}, model.Device{}, ErrDeviceRevoked
	}
	rot := now
	cur.RotatedAt = &rot
	m.refreshTokens[oldTokenHash] = cur

	nextToken.UserID = cur.UserID
	nextToken.DeviceID = cur.DeviceID
	nextToken.FamilyID = cur.FamilyID
	nextToken.CreatedAt = now
	m.refreshTokens[nextToken.TokenHash] = nextToken

	d.LastSeenAt = now
	d.LastSeenMs = now.UnixMilli()
	m.devices[cur.UserID][cur.DeviceID] = d
	return u, d, nil
}

// Stored bytes are shared with history. Never publish mutable aliases outside the lock.
func cloneSyncState(st model.SyncState) model.SyncState {
	st.PayloadJSON = bytes.Clone(st.PayloadJSON)
	st.VaultJSON = bytes.Clone(st.VaultJSON)
	return st
}

func (m *MemoryStore) GetSyncState(_ context.Context, userID string) (model.SyncState, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	st, ok := m.syncStates[userID]
	if !ok {
		return model.SyncState{
			UserID:        userID,
			SchemaVersion: model.MaxSchemaVersion,
			Revision:      0,
			PayloadJSON:   model.DefaultEmptySyncPayload(),
		}, nil
	}
	return cloneSyncState(st), nil
}

func (m *MemoryStore) SaveSyncState(_ context.Context, params SaveSyncParams) (model.SyncState, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	cur, ok := m.syncStates[params.UserID]
	if !ok {
		cur = model.SyncState{
			UserID:        params.UserID,
			SchemaVersion: model.MaxSchemaVersion,
			Revision:      0,
			PayloadJSON:   model.DefaultEmptySyncPayload(),
		}
	}
	if params.ExpectedRevision != nil && *params.ExpectedRevision != cur.Revision {
		return cloneSyncState(cur), ErrRevisionConflict
	}
	if params.PreserveVault {
		params.VaultJSON = cur.VaultJSON
	}
	nextRev := cur.Revision + 1
	updatedPayload, err := setPayloadRevisionAndTimestamp(params.PayloadJSON, params.SchemaVersion, nextRev, params.Now.UnixMilli())
	if err != nil {
		return model.SyncState{}, err
	}
	var vaultCopy json.RawMessage
	if len(params.VaultJSON) > 0 && strings.TrimSpace(string(params.VaultJSON)) != "null" {
		vaultCopy = append(json.RawMessage(nil), params.VaultJSON...)
	}
	next := model.SyncState{
		UserID:          params.UserID,
		SchemaVersion:   params.SchemaVersion,
		Revision:        nextRev,
		PayloadJSON:     updatedPayload,
		VaultJSON:       vaultCopy,
		UpdatedByDevice: params.DeviceID,
		UpdatedAt:       params.Now,
		UpdatedAtMs:     params.Now.UnixMilli(),
	}
	m.syncStates[params.UserID] = next
	m.nextSeq++
	snaps := append([]model.SyncSnapshot{{
		ID:            m.nextSeq,
		UserID:        params.UserID,
		Revision:      nextRev,
		SchemaVersion: params.SchemaVersion,
		PayloadJSON:   updatedPayload,
		VaultJSON:     vaultCopy,
		HasVault:      len(vaultCopy) > 0,
		DeviceID:      params.DeviceID,
		CreatedAt:     params.Now,
		CreatedAtMs:   params.Now.UnixMilli(),
	}}, m.snapshots[params.UserID]...)
	if params.MaxSnapshots > 0 && len(snaps) > params.MaxSnapshots {
		snaps = snaps[:params.MaxSnapshots]
	}
	m.snapshots[params.UserID] = snaps
	return cloneSyncState(next), nil
}

func (m *MemoryStore) ListSyncSnapshots(_ context.Context, userID string, limit int) ([]model.SyncSnapshot, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	snaps := m.snapshots[userID]
	if limit <= 0 || limit > len(snaps) {
		limit = len(snaps)
	}
	out := make([]model.SyncSnapshot, limit)
	for i := 0; i < limit; i++ {
		s := snaps[i]
		s.PayloadJSON = nil
		s.VaultJSON = nil
		out[i] = s
	}
	return out, nil
}

func (m *MemoryStore) RollbackSyncState(ctx context.Context, userID string, targetRevision int64, deviceID string, maxSnapshots int, now time.Time) (model.SyncState, error) {
	m.mu.Lock()
	var found *model.SyncSnapshot
	for _, s := range m.snapshots[userID] {
		if s.Revision == targetRevision {
			cp := s
			found = &cp
			break
		}
	}
	m.mu.Unlock()
	if found == nil {
		return model.SyncState{}, ErrNotFound
	}
	return m.SaveSyncState(ctx, SaveSyncParams{
		UserID:        userID,
		DeviceID:      deviceID,
		SchemaVersion: found.SchemaVersion,
		PayloadJSON:   found.PayloadJSON,
		VaultJSON:     found.VaultJSON,
		MaxSnapshots:  maxSnapshots,
		Now:           now,
	})
}

func (m *MemoryStore) LatestRelease(_ context.Context, platform string) (model.AppRelease, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	var best *model.AppRelease
	for _, r := range m.releases {
		if r.Platform != platform || !r.Published {
			continue
		}
		if best == nil || r.VersionCode > best.VersionCode || (r.VersionCode == best.VersionCode && r.ID > best.ID) {
			cp := r
			best = &cp
		}
	}
	if best == nil {
		return model.AppRelease{}, ErrNotFound
	}
	return *best, nil
}

func (m *MemoryStore) ListReleases(_ context.Context, platform string, limit int) ([]model.AppRelease, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]model.AppRelease, 0)
	for _, r := range m.releases {
		if platform == "" || r.Platform == platform {
			out = append(out, r)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].VersionCode > out[j].VersionCode })
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out, nil
}

func (m *MemoryStore) UpsertRelease(_ context.Context, rel model.AppRelease) (model.AppRelease, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.upsertReleaseLocked(rel), nil
}

func (m *MemoryStore) UpsertReleases(ctx context.Context, releases []model.AppRelease) ([]model.AppRelease, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	saved := make([]model.AppRelease, 0, len(releases))
	for _, rel := range releases {
		saved = append(saved, m.upsertReleaseLocked(rel))
	}
	return saved, nil
}

func (m *MemoryStore) upsertReleaseLocked(rel model.AppRelease) model.AppRelease {
	for i, r := range m.releases {
		if r.Platform == rel.Platform && r.VersionName == rel.VersionName {
			rel.ID = r.ID
			rel.CreatedAt = r.CreatedAt
			m.releases[i] = rel
			return rel
		}
	}
	m.nextSeq++
	rel.ID = m.nextSeq
	m.releases = append(m.releases, rel)
	return rel
}

func (m *MemoryStore) LatestPolicyBundle(_ context.Context) (model.PolicyBundle, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	var best *model.PolicyBundle
	for _, b := range m.bundles {
		if !b.Published {
			continue
		}
		if best == nil || b.ID > best.ID {
			cp := b
			best = &cp
		}
	}
	if best == nil {
		return model.PolicyBundle{}, ErrNotFound
	}
	return *best, nil
}

func (m *MemoryStore) CreatePolicyBundle(_ context.Context, bundle model.PolicyBundle) (model.PolicyBundle, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, b := range m.bundles {
		if b.Version == bundle.Version {
			return model.PolicyBundle{}, ErrAlreadyExists
		}
	}
	m.nextSeq++
	bundle.ID = m.nextSeq
	m.bundles = append(m.bundles, bundle)
	return bundle, nil
}

func (m *MemoryStore) CreateInvite(_ context.Context, invite model.InviteCode) (model.InviteCode, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if _, exists := m.invites[invite.Code]; exists {
		return model.InviteCode{}, ErrAlreadyExists
	}
	m.invites[invite.Code] = invite
	return invite, nil
}

func (m *MemoryStore) ListInvites(_ context.Context, limit, offset int) ([]model.InviteCode, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]model.InviteCode, 0, len(m.invites))
	for _, inv := range m.invites {
		out = append(out, inv)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt.After(out[j].CreatedAt) })
	return slicePage(out, limit, offset), nil
}

func (m *MemoryStore) RevokeInvite(_ context.Context, code string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	key := strings.ToUpper(strings.TrimSpace(code))
	inv, ok := m.invites[key]
	if !ok {
		return ErrNotFound
	}
	inv.Revoked = true
	m.invites[key] = inv
	return nil
}

func (m *MemoryStore) ListUsers(_ context.Context, query string, limit, offset int) ([]model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	q := strings.ToLower(strings.TrimSpace(query))
	out := make([]model.User, 0, len(m.users))
	for _, u := range m.users {
		if q == "" || strings.Contains(u.Email, q) || strings.Contains(strings.ToLower(u.Username), q) {
			out = append(out, u)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt.After(out[j].CreatedAt) })
	return slicePage(out, limit, offset), nil
}

func (m *MemoryStore) UpdateUser(_ context.Context, userID string, patch UserPatch, now time.Time) (model.User, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	u, ok := m.users[userID]
	if !ok {
		return model.User{}, ErrNotFound
	}
	revoke := false
	if patch.Disabled != nil {
		u.Disabled = *patch.Disabled
		if u.Disabled {
			revoke = true
		}
	}
	if patch.Role != nil && (*patch.Role == model.RoleUser || *patch.Role == model.RoleAdmin) {
		u.Role = *patch.Role
	}
	if patch.PasswordHash != nil {
		u.PasswordHash = *patch.PasswordHash
		u.PasswordSet = true
		revoke = true
	}
	if patch.AvatarURL != nil && !u.Disabled {
		u.AvatarURL = *patch.AvatarURL
	}
	if patch.AddOAuthProvider != nil && !u.Disabled {
		u.OAuthProviders = model.MergeOAuthProviders(u.OAuthProviders, *patch.AddOAuthProvider)
	}
	u.UpdatedAt = now
	m.users[userID] = u
	if revoke {
		for id, device := range m.devices[userID] {
			device.Revoked = true
			m.devices[userID][id] = device
		}
		for hash, rt := range m.refreshTokens {
			if rt.UserID == userID && rt.RevokedAt == nil {
				t := now
				rt.RevokedAt = &t
				m.refreshTokens[hash] = rt
			}
		}
	}
	return u, nil
}

func (m *MemoryStore) GetAdminStats(_ context.Context) (model.AdminStats, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := time.Now()
	var st model.AdminStats
	st.TotalUsers = len(m.users)
	for _, u := range m.users {
		if !u.Disabled {
			st.ActiveUsers++
		}
	}
	for _, dm := range m.devices {
		for _, d := range dm {
			if !d.Revoked {
				st.ActiveDevices++
			}
		}
	}
	for _, inv := range m.invites {
		if !inv.Revoked && inv.UsedCount < inv.MaxUses && (inv.ExpiresAt == nil || now.Before(*inv.ExpiresAt)) {
			st.ActiveInviteCodes++
		}
	}
	for _, ss := range m.syncStates {
		if ss.Revision > 0 {
			st.SyncedAccounts++
		}
	}
	return st, nil
}

func (m *MemoryStore) GetServerSettings(_ context.Context, defaultRequireInvite bool) (model.ServerSettings, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.settings == nil {
		return model.ServerSettings{RequireInvite: defaultRequireInvite}, nil
	}
	return m.settingsSnapshot(), nil
}

// Called with mu held. Do not expose the store's mutable timestamp to callers.
func (m *MemoryStore) settingsSnapshot() model.ServerSettings {
	snapshot := *m.settings
	t := *snapshot.UpdatedAt
	snapshot.UpdatedAt = &t
	return snapshot
}

func (m *MemoryStore) UpdateServerSettings(_ context.Context, requireInvite bool, now time.Time) (model.ServerSettings, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	t := now.UTC()
	next := model.ServerSettings{
		RequireInvite: requireInvite,
		UpdatedAt:     &t,
	}
	m.settings = &next
	return m.settingsSnapshot(), nil
}

func (m *MemoryStore) ListAnnouncements(_ context.Context, activeOnly bool) ([]model.Announcement, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]model.Announcement, 0, len(m.announcements))
	for _, a := range m.announcements {
		if activeOnly && !a.Active {
			continue
		}
		out = append(out, a)
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].UpdatedAt.Equal(out[j].UpdatedAt) {
			return out[i].ID > out[j].ID
		}
		return out[i].UpdatedAt.After(out[j].UpdatedAt)
	})
	if activeOnly && len(out) > 100 {
		out = out[:100]
	}
	return out, nil
}

func (m *MemoryStore) UpsertAnnouncement(_ context.Context, item model.Announcement, expected *time.Time) (model.Announcement, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	existing, ok := m.announcements[item.ID]
	if expected != nil && (!ok || !existing.UpdatedAt.Equal(*expected)) {
		return model.Announcement{}, ErrRevisionConflict
	}
	if ok {
		item.CreatedAt = existing.CreatedAt
		if !item.UpdatedAt.After(existing.UpdatedAt) {
			item.UpdatedAt = existing.UpdatedAt.Add(time.Microsecond)
		}
	}
	m.announcements[item.ID] = item
	return item, nil
}

func (m *MemoryStore) DeleteAnnouncement(_ context.Context, id string, expected *time.Time) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	item, ok := m.announcements[id]
	if expected != nil && (!ok || !item.UpdatedAt.Equal(*expected)) {
		return ErrRevisionConflict
	}
	if !ok {
		return ErrNotFound
	}
	delete(m.announcements, id)
	return nil
}

func (m *MemoryStore) AppendAuditLog(_ context.Context, entry model.AuditLog) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.nextSeq++
	entry.ID = m.nextSeq
	m.auditLogs = append(m.auditLogs, entry)
	return nil
}

func (m *MemoryStore) ListAuditLogs(_ context.Context, filter AuditFilter) ([]model.AuditLog, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]model.AuditLog, 0)
	for i := len(m.auditLogs) - 1; i >= 0; i-- {
		l := m.auditLogs[i]
		if filter.ActorUserID != "" && (l.ActorUserID == nil || *l.ActorUserID != filter.ActorUserID) {
			continue
		}
		if filter.Action != "" {
			if strings.HasSuffix(filter.Action, ".") {
				if !strings.HasPrefix(l.Action, filter.Action) {
					continue
				}
			} else if l.Action != filter.Action {
				continue
			}
		}
		if l.ActorUserID != nil {
			if u, ok := m.users[*l.ActorUserID]; ok {
				l.ActorUsername = u.Username
			}
		}
		if l.TargetType == "user" && l.TargetID != "" {
			if u, ok := m.users[l.TargetID]; ok {
				l.TargetLabel = u.Username
			}
		} else if l.TargetType == "announcement" && l.TargetID != "" {
			if a, ok := m.announcements[l.TargetID]; ok {
				l.TargetLabel = a.Title
			}
		}
		out = append(out, l)
	}
	return slicePage(out, filter.Limit, filter.Offset), nil
}

func slicePage[T any](items []T, limit, offset int) []T {
	if offset < 0 {
		offset = 0
	}
	if offset >= len(items) {
		return []T{}
	}
	if limit <= 0 || offset+limit > len(items) {
		return items[offset:]
	}
	return items[offset : offset+limit]
}
