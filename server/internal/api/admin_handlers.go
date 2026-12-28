package api

import (
	"encoding/hex"
	"errors"
	"math"
	"net/http"
	"net/url"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

type createInvitesRequest struct {
	Count          int    `json:"count"`
	MaxUses        int    `json:"maxUses"`
	ExpiresInHours *int   `json:"expiresInHours"`
	Note           string `json:"note"`
}

type patchUserRequest struct {
	Disabled    *bool   `json:"disabled"`
	Role        *string `json:"role"`
	NewPassword *string `json:"newPassword"`
}

type upsertReleaseRequest struct {
	Platform     string               `json:"platform"`
	VersionName  string               `json:"versionName"`
	VersionCode  int                  `json:"versionCode"`
	ReleaseNotes string               `json:"releaseNotes"`
	Assets       []model.ReleaseAsset `json:"assets"`
	Published    *bool                `json:"published"`
}

type createPolicyBundleRequest struct {
	Version     string `json:"version"`
	SHA256      string `json:"sha256"`
	DownloadURL string `json:"downloadUrl"`
	Notes       string `json:"notes"`
	Published   *bool  `json:"published"`
}

type patchServerSettingsRequest struct {
	RequireInvite *bool `json:"requireInvite"`
}

type upsertAnnouncementRequest struct {
	ExpectedUpdatedAt *time.Time `json:"expectedUpdatedAt"`
	ID                string     `json:"id"`
	Title             string     `json:"title"`
	Body              string     `json:"body"`
	Level             string     `json:"level"`
	Active            *bool      `json:"active"`
}

func (s *Server) handleAdminStats(w http.ResponseWriter, r *http.Request) {
	stats, err := s.store.GetAdminStats(r.Context())
	if err != nil {
		s.logger.Error("admin stats failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载统计数据失败")
		return
	}
	writeJSON(w, http.StatusOK, stats)
}

func (s *Server) handleAdminGetSettings(w http.ResponseWriter, r *http.Request) {
	settings, err := s.store.GetServerSettings(r.Context(), s.cfg.RequireInvite)
	if err != nil {
		s.logger.Error("admin get settings failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载系统设置失败")
		return
	}
	settings.OAuthProviders = s.cfg.EnabledOAuthProviders()
	writeJSON(w, http.StatusOK, settings)
}

func (s *Server) handleAdminPatchSettings(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req patchServerSettingsRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	if req.RequireInvite == nil {
		writeError(w, http.StatusBadRequest, "缺少注册策略参数")
		return
	}
	updated, err := s.store.UpdateServerSettings(r.Context(), *req.RequireInvite, s.nowFn().UTC())
	if err != nil {
		s.logger.Error("admin update settings failed", "err", err)
		writeError(w, http.StatusInternalServerError, "更新系统设置失败")
		return
	}
	updated.OAuthProviders = s.cfg.EnabledOAuthProviders()
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.settings.update", "settings", "registration", map[string]any{
		"requireInvite": updated.RequireInvite,
	})
	writeJSON(w, http.StatusOK, updated)
}

func (s *Server) handlePublicAnnouncements(w http.ResponseWriter, r *http.Request) {
	items, err := s.store.ListAnnouncements(r.Context(), true)
	if err != nil {
		s.logger.Error("public list announcements failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载公告失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"announcements": items})
}

func (s *Server) handleAdminListAnnouncements(w http.ResponseWriter, r *http.Request) {
	items, err := s.store.ListAnnouncements(r.Context(), false)
	if err != nil {
		s.logger.Error("admin list announcements failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载公告失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"announcements": items})
}

func (s *Server) handleAdminUpsertAnnouncement(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req upsertAnnouncementRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	title := strings.TrimSpace(req.Title)
	body := strings.TrimSpace(req.Body)
	if title == "" || utf8.RuneCountInString(title) > 120 {
		writeError(w, http.StatusBadRequest, "公告标题需为 1 至 120 字")
		return
	}
	if body == "" || utf8.RuneCountInString(body) > 2000 {
		writeError(w, http.StatusBadRequest, "公告正文需为 1 至 2000 字")
		return
	}
	level := strings.ToLower(strings.TrimSpace(req.Level))
	if level == "" {
		level = "info"
	}
	if !model.ValidAnnouncementLevel(level) {
		writeError(w, http.StatusBadRequest, "无效公告级别")
		return
	}
	id := strings.TrimSpace(req.ID)
	if id == "" {
		var err error
		id, err = crypto.PrefixedID("ann")
		if err != nil {
			writeError(w, http.StatusInternalServerError, "无法生成公告标识")
			return
		}
	} else if len(id) > 64 {
		writeError(w, http.StatusBadRequest, "公告标识过长")
		return
	}
	active := true
	if req.Active != nil {
		active = *req.Active
	}
	now := s.nowFn().UTC()
	saved, err := s.store.UpsertAnnouncement(r.Context(), model.Announcement{
		ID:        id,
		Title:     title,
		Body:      body,
		Level:     level,
		Active:    active,
		CreatedAt: now,
		UpdatedAt: now,
	}, req.ExpectedUpdatedAt)
	if errors.Is(err, store.ErrRevisionConflict) {
		writeError(w, http.StatusConflict, "公告已变更或删除，请刷新后重试")
		return
	}
	if err != nil {
		s.logger.Error("admin upsert announcement failed", "err", err)
		writeError(w, http.StatusInternalServerError, "保存公告失败")
		return
	}
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.announcement.upsert", "announcement", saved.ID, map[string]any{
		"title":  saved.Title,
		"level":  saved.Level,
		"active": saved.Active,
	})
	writeJSON(w, http.StatusCreated, saved)
}

func (s *Server) handleAdminDeleteAnnouncement(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	id := strings.TrimSpace(r.PathValue("id"))
	if id == "" {
		writeError(w, http.StatusBadRequest, "缺少公告标识")
		return
	}
	var expected *time.Time
	if raw := r.URL.Query().Get("expectedUpdatedAt"); raw != "" {
		version, err := time.Parse(time.RFC3339Nano, raw)
		if err != nil {
			writeError(w, http.StatusBadRequest, "无效公告更新时间")
			return
		}
		expected = &version
	}
	if err := s.store.DeleteAnnouncement(r.Context(), id, expected); err != nil {
		if errors.Is(err, store.ErrRevisionConflict) {
			writeError(w, http.StatusConflict, "公告已变更或删除，请刷新后重试")
			return
		}
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "公告不存在")
			return
		}
		s.logger.Error("admin delete announcement failed", "err", err)
		writeError(w, http.StatusInternalServerError, "删除公告失败")
		return
	}
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.announcement.delete", "announcement", id, nil)
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) handleAdminListInvites(w http.ResponseWriter, r *http.Request) {
	limit := queryInt(r, "limit", 50, 1, 200)
	offset := queryInt(r, "offset", 0, 0, 100000)
	invites, err := s.store.ListInvites(r.Context(), limit, offset)
	if err != nil {
		s.logger.Error("list invites failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载邀请码失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"invites": invites})
}

func (s *Server) handleAdminCreateInvites(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req createInvitesRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	count := req.Count
	if count <= 0 {
		count = 1
	}
	if count > 50 {
		writeError(w, http.StatusBadRequest, "单次最多生成 50 个邀请码")
		return
	}
	maxUses := req.MaxUses
	if maxUses <= 0 {
		maxUses = 1
	}
	if maxUses > 10000 {
		writeError(w, http.StatusBadRequest, "最大使用次数超出范围")
		return
	}
	now := s.nowFn().UTC()
	var expiresAt *time.Time
	if req.ExpiresInHours != nil && *req.ExpiresInHours > 0 {
		if *req.ExpiresInHours > 24*365*5 {
			writeError(w, http.StatusBadRequest, "过期时间超出范围")
			return
		}
		t := now.Add(time.Duration(*req.ExpiresInHours) * time.Hour)
		expiresAt = &t
	}
	note := strings.TrimSpace(req.Note)
	if utf8.RuneCountInString(note) > 200 {
		note = string([]rune(note)[:200])
	}

	created := make([]model.InviteCode, 0, count)
	actorID := auth.User.ID
	for i := 0; i < count; i++ {
		code, err := crypto.GenerateInviteCode()
		if err != nil {
			writeError(w, http.StatusInternalServerError, "生成邀请码失败")
			return
		}
		inv, err := s.store.CreateInvite(r.Context(), model.InviteCode{
			Code:      code,
			CreatedBy: &actorID,
			MaxUses:   maxUses,
			ExpiresAt: expiresAt,
			Note:      note,
			CreatedAt: now,
		})
		if err != nil {
			s.logger.Error("create invite failed", "err", err)
			writeError(w, http.StatusInternalServerError, "保存邀请码失败")
			return
		}
		created = append(created, inv)
	}

	s.recordAudit(r, &actorID, auth.User.Role, "admin.invite.create", "invite", "", map[string]any{
		"count":   len(created),
		"maxUses": maxUses,
		"note":    note,
	})
	writeJSON(w, http.StatusCreated, map[string]any{"invites": created})
}

func (s *Server) handleAdminRevokeInvite(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	code := strings.ToUpper(strings.TrimSpace(r.PathValue("code")))
	if code == "" {
		writeError(w, http.StatusBadRequest, "缺少邀请码")
		return
	}
	if err := s.store.RevokeInvite(r.Context(), code); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "邀请码不存在")
			return
		}
		s.logger.Error("revoke invite failed", "err", err)
		writeError(w, http.StatusInternalServerError, "撤销邀请码失败")
		return
	}
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.invite.revoke", "invite", code, nil)
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) handleAdminListUsers(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	limit := queryInt(r, "limit", 50, 1, 200)
	offset := queryInt(r, "offset", 0, 0, 100000)
	users, err := s.store.ListUsers(r.Context(), q, limit, offset)
	if err != nil {
		s.logger.Error("list users failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载用户列表失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"users": users})
}

func (s *Server) handleAdminPatchUser(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	targetID := strings.TrimSpace(r.PathValue("userId"))
	if targetID == "" {
		writeError(w, http.StatusBadRequest, "缺少用户标识")
		return
	}
	var req patchUserRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}

	patch := store.UserPatch{
		Disabled: req.Disabled,
	}
	if req.Role != nil {
		role := strings.ToLower(strings.TrimSpace(*req.Role))
		if role != model.RoleUser && role != model.RoleAdmin {
			writeError(w, http.StatusBadRequest, "无效角色类型")
			return
		}
		if targetID == auth.User.ID && role != model.RoleAdmin {
			writeError(w, http.StatusBadRequest, "不能撤销当前管理员自己的权限")
			return
		}
		patch.Role = &role
	}
	if req.Disabled != nil && *req.Disabled && targetID == auth.User.ID {
		writeError(w, http.StatusBadRequest, "不能停用当前登录的管理员账号")
		return
	}
	if req.NewPassword != nil {
		pw := *req.NewPassword
		if len(pw) < 8 || len(pw) > 128 {
			writeError(w, http.StatusBadRequest, "新密码长度需为 8 至 128 位")
			return
		}
		h, err := crypto.HashPassword(pw)
		if err != nil {
			writeError(w, http.StatusBadRequest, "密码格式无效")
			return
		}
		patch.PasswordHash = &h
	}

	updated, err := s.store.UpdateUser(r.Context(), targetID, patch, s.nowFn().UTC())
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "用户不存在")
			return
		}
		s.logger.Error("admin patch user failed", "err", err)
		writeError(w, http.StatusInternalServerError, "更新用户失败")
		return
	}

	actorID := auth.User.ID
	auditDetail := map[string]any{
		"disabledChanged": req.Disabled != nil,
		"roleChanged":     req.Role != nil,
		"passwordReset":   req.NewPassword != nil,
	}
	if req.Disabled != nil {
		auditDetail["disabled"] = *req.Disabled
	}
	if patch.Role != nil {
		auditDetail["role"] = *patch.Role
	}
	s.recordAudit(r, &actorID, auth.User.Role, "admin.user.update", "user", targetID, auditDetail)
	writeJSON(w, http.StatusOK, updated)
}

func (s *Server) handleAdminListUserDevices(w http.ResponseWriter, r *http.Request) {
	targetID := strings.TrimSpace(r.PathValue("userId"))
	if targetID == "" {
		writeError(w, http.StatusBadRequest, "缺少用户标识")
		return
	}
	devices, err := s.store.ListDevices(r.Context(), targetID)
	if err != nil {
		s.logger.Error("admin list user devices failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载用户设备失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": devices})
}

func (s *Server) handleAdminRevokeUserDevice(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	targetUserID := strings.TrimSpace(r.PathValue("userId"))
	targetDeviceID := strings.TrimSpace(r.PathValue("deviceId"))
	if targetUserID == "" || targetDeviceID == "" {
		writeError(w, http.StatusBadRequest, "缺少参数")
		return
	}
	if err := s.store.RevokeDevice(r.Context(), targetUserID, targetDeviceID, nil, s.nowFn().UTC()); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "未找到该设备")
			return
		}
		s.logger.Error("admin revoke device failed", "err", err)
		writeError(w, http.StatusInternalServerError, "强制下线设备失败")
		return
	}
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.device.revoke", "device", targetDeviceID, map[string]any{
		"targetUserId": targetUserID,
	})
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) handleAdminListReleases(w http.ResponseWriter, r *http.Request) {
	platform := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("platform")))
	if platform != "" && !model.ValidReleasePlatform(platform) {
		writeError(w, http.StatusBadRequest, "不支持的发布平台")
		return
	}
	limit := queryInt(r, "limit", 30, 1, 100)
	items, err := s.store.ListReleases(r.Context(), platform, limit)
	if err != nil {
		s.logger.Error("admin list releases failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载发布列表失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"releases": items})
}

func (s *Server) handleAdminUpsertRelease(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req upsertReleaseRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	platform := strings.ToLower(strings.TrimSpace(req.Platform))
	if !model.ValidReleasePlatform(platform) {
		writeError(w, http.StatusBadRequest, "不支持的发布平台")
		return
	}
	versionName := strings.TrimSpace(req.VersionName)
	if versionName == "" || req.VersionCode <= 0 || req.VersionCode > math.MaxInt32 {
		writeError(w, http.StatusBadRequest, "请填写有效的版本号与版本代码")
		return
	}
	for i := range req.Assets {
		a := &req.Assets[i]
		a.DownloadURL = strings.TrimSpace(a.DownloadURL)
		a.SHA256 = strings.ToLower(strings.TrimSpace(a.SHA256))
		if strings.TrimSpace(a.Name) == "" || !isHTTPSURL(a.DownloadURL) || !validSHA256(a.SHA256) || a.SizeBytes < 0 {
			writeError(w, http.StatusBadRequest, "发布文件必须包含 HTTPS 下载地址和 64 位 SHA-256 校验值")
			return
		}
	}
	published := true
	if req.Published != nil {
		published = *req.Published
	}

	rel, err := s.store.UpsertRelease(r.Context(), model.AppRelease{
		Platform:     platform,
		VersionName:  versionName,
		VersionCode:  req.VersionCode,
		ReleaseNotes: strings.TrimSpace(req.ReleaseNotes),
		Assets:       req.Assets,
		Published:    published,
		CreatedAt:    s.nowFn().UTC(),
	})
	if err != nil {
		s.logger.Error("admin upsert release failed", "err", err)
		writeError(w, http.StatusInternalServerError, "保存发布记录失败")
		return
	}

	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.release.upsert", "release", platform+":"+versionName, map[string]any{
		"versionCode": req.VersionCode,
		"published":   published,
	})
	writeJSON(w, http.StatusCreated, rel)
}

func (s *Server) handleAdminCreatePolicyData(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req createPolicyBundleRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	version := strings.TrimSpace(req.Version)
	sha := strings.ToLower(strings.TrimSpace(req.SHA256))
	if version == "" || !validSHA256(sha) || !isHTTPSURL(req.DownloadURL) {
		writeError(w, http.StatusBadRequest, "策略数据包必须包含版本号、HTTPS 下载地址与 64 位 SHA-256")
		return
	}
	published := true
	if req.Published != nil {
		published = *req.Published
	}
	bundle, err := s.store.CreatePolicyBundle(r.Context(), model.PolicyBundle{
		Version:     version,
		SHA256:      sha,
		DownloadURL: strings.TrimSpace(req.DownloadURL),
		Notes:       strings.TrimSpace(req.Notes),
		Published:   published,
		CreatedAt:   s.nowFn().UTC(),
	})
	if err != nil {
		if errors.Is(err, store.ErrAlreadyExists) {
			writeError(w, http.StatusConflict, "该策略数据包版本已存在")
			return
		}
		s.logger.Error("admin create policy bundle failed", "err", err)
		writeError(w, http.StatusInternalServerError, "保存策略数据包失败")
		return
	}
	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.policy_data.create", "policy_bundle", version, nil)
	writeJSON(w, http.StatusCreated, bundle)
}

func (s *Server) handleAdminAuditLogs(w http.ResponseWriter, r *http.Request) {
	filter := store.AuditFilter{
		ActorUserID: strings.TrimSpace(r.URL.Query().Get("actorUserId")),
		Action:      strings.TrimSpace(r.URL.Query().Get("action")),
		Limit:       queryInt(r, "limit", 50, 1, 200),
		Offset:      queryInt(r, "offset", 0, 0, 100000),
	}
	logs, err := s.store.ListAuditLogs(r.Context(), filter)
	if err != nil {
		s.logger.Error("admin audit logs failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载审计日志失败")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"logs": logs})
}

func isHTTPSURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	return err == nil && strings.EqualFold(u.Scheme, "https") && u.Hostname() != "" && u.User == nil
}

func validSHA256(value string) bool {
	if len(value) != 64 {
		return false
	}
	_, err := hex.DecodeString(value)
	return err == nil
}
