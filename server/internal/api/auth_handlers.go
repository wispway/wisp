package api

import (
	"errors"
	"net/http"
	"strings"

	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

type registerRequest struct {
	Email      string `json:"email"`
	Password   string `json:"password"`
	Username   string `json:"username"`
	InviteCode string `json:"inviteCode"`
	DeviceID   string `json:"deviceId"`
	DeviceName string `json:"deviceName"`
	Platform   string `json:"platform"`
	AppVersion string `json:"appVersion"`
}

type loginRequest struct {
	AdminOnly  bool   `json:"adminOnly"`
	Email      string `json:"email"`
	Username   string `json:"username"`
	Password   string `json:"password"`
	DeviceID   string `json:"deviceId"`
	DeviceName string `json:"deviceName"`
	Platform   string `json:"platform"`
	AppVersion string `json:"appVersion"`
}

type refreshRequest struct {
	RefreshToken string `json:"refreshToken"`
}

type changePasswordRequest struct {
	CurrentPassword string `json:"currentPassword"`
	NewPassword     string `json:"newPassword"`
}

type authResponse struct {
	AccountID      string         `json:"accountId"`
	Username       string         `json:"username"`
	Email          string         `json:"email"`
	AvatarURL      string         `json:"avatarUrl,omitempty"`
	HasPassword    bool           `json:"hasPassword"`
	OAuthProviders []string       `json:"oauthProviders,omitempty"`
	Role           string         `json:"role"`
	Token          string         `json:"token"`
	RefreshToken   string         `json:"refreshToken"`
	ExpiresAtMs    int64          `json:"expiresAtMs"`
	CreatedAtMs    int64          `json:"createdAtMs"`
	Devices        []model.Device `json:"devices,omitempty"`
}

func (s *Server) handleAuthConfig(w http.ResponseWriter, r *http.Request) {
	settings, err := s.store.GetServerSettings(r.Context(), s.cfg.RequireInvite)
	if err != nil {
		s.logger.Error("load auth config failed", "err", err)
		writeError(w, http.StatusInternalServerError, "无法读取注册策略")
		return
	}
	providers := s.configuredOAuthProviders(r)
	if providers == nil {
		providers = []model.OAuthProviderInfo{}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"requireInvite": settings.RequireInvite,
		"providers":     providers,
	})
}

func (s *Server) handleRegister(w http.ResponseWriter, r *http.Request) {
	var req registerRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}

	email, err := model.NormalizeEmail(req.Email)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	username, err := model.NormalizeUsername(req.Username, email)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	if len(req.Password) < 8 || len(req.Password) > 128 {
		writeError(w, http.StatusBadRequest, "密码长度需为 8 至 128 位")
		return
	}

	settings, err := s.store.GetServerSettings(r.Context(), s.cfg.RequireInvite)
	if err != nil {
		s.logger.Error("load registration settings failed", "err", err)
		writeError(w, http.StatusInternalServerError, "无法读取注册策略，请稍后重试")
		return
	}

	inviteCode := strings.ToUpper(strings.TrimSpace(req.InviteCode))
	if settings.RequireInvite && inviteCode == "" {
		writeError(w, http.StatusForbidden, "当前服务器仅支持邀请码注册，请输入邀请码")
		return
	}

	devID, devName, platform, appVer, err := normalizeDeviceInput(req.DeviceID, req.DeviceName, req.Platform, req.AppVersion)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}

	pwHash, err := crypto.HashPassword(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, "密码格式无效")
		return
	}
	userID, err := crypto.PrefixedID("usr")
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成账号标识")
		return
	}
	rawRefresh, err := crypto.RandomToken()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成会话凭证")
		return
	}
	rtID, _ := crypto.PrefixedID("rt")
	famID, _ := crypto.PrefixedID("fam")

	now := s.nowFn().UTC()
	var invPtr *string
	if inviteCode != "" {
		invPtr = &inviteCode
	}

	user := model.User{
		ID:            userID,
		Email:         email,
		Username:      username,
		PasswordHash:  pwHash,
		PasswordSet:   true,
		Role:          model.RoleUser,
		Disabled:      false,
		InvitedByCode: invPtr,
		CreatedAt:     now,
		UpdatedAt:     now,
	}
	device := model.Device{
		UserID:     userID,
		DeviceID:   devID,
		Name:       devName,
		Platform:   platform,
		AppVersion: appVer,
		LastIP:     middleware.ClientIPFromContext(r.Context()),
		LastSeenAt: now,
		LastSeenMs: now.UnixMilli(),
		CreatedAt:  now,
	}
	rt := model.RefreshToken{
		ID:        rtID,
		UserID:    userID,
		DeviceID:  devID,
		FamilyID:  famID,
		TokenHash: crypto.SHA256Hex(rawRefresh),
		ExpiresAt: now.Add(s.cfg.RefreshTTL),
		CreatedAt: now,
	}

	created, err := s.store.RegisterUser(r.Context(), store.RegisterUserParams{
		User:          user,
		InviteCode:    inviteCode,
		RequireInvite: s.cfg.RequireInvite,
		InitialDevice: device,
		RefreshToken:  rt,
		Now:           now,
	})
	if err != nil {
		switch {
		case errors.Is(err, store.ErrInvalidInvite):
			writeError(w, http.StatusForbidden, "邀请码无效、已过期或已用尽")
		case errors.Is(err, store.ErrAlreadyExists):
			writeError(w, http.StatusConflict, "该邮箱或用户名已被注册")
		default:
			s.logger.Error("register failed", "err", err)
			writeError(w, http.StatusInternalServerError, "注册失败，请稍后重试")
		}
		return
	}

	accessToken, exp, err := crypto.SignAccessToken(s.cfg.JWTSecret, created.ID, devID, created.Role, 0, now, s.cfg.AccessTTL)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法签发访问凭证")
		return
	}

	devices, _ := s.store.ListDevices(r.Context(), created.ID)
	markCurrentDevice(devices, devID)

	uid := created.ID
	s.recordAudit(r, &uid, created.Role, "auth.register", "user", created.ID, map[string]any{
		"deviceId":   devID,
		"platform":   platform,
		"inviteUsed": inviteCode != "",
	})

	writeJSON(w, http.StatusCreated, authResponse{
		AccountID:      created.ID,
		Username:       created.Username,
		Email:          created.Email,
		AvatarURL:      created.AvatarURL,
		HasPassword:    created.PasswordSet,
		OAuthProviders: created.OAuthProviders,
		Role:           created.Role,
		Token:          accessToken,
		RefreshToken:   rawRefresh,
		ExpiresAtMs:    exp.UnixMilli(),
		CreatedAtMs:    created.CreatedAt.UnixMilli(),
		Devices:        devices,
	})
}

func (s *Server) handleLogin(w http.ResponseWriter, r *http.Request) {
	var req loginRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}

	identifier := strings.TrimSpace(req.Email)
	if identifier == "" {
		identifier = strings.TrimSpace(req.Username)
	}
	if identifier == "" || req.Password == "" {
		writeError(w, http.StatusBadRequest, "请输入邮箱与密码")
		return
	}

	devID, devName, platform, appVer, err := normalizeDeviceInput(req.DeviceID, req.DeviceName, req.Platform, req.AppVersion)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}

	user, err := s.store.FindUserByEmailOrUsername(r.Context(), identifier)
	if err != nil {
		// Mitigate user-enumeration timing side channel.
		_ = crypto.VerifyPassword(req.Password, crypto.DummyHash)
		s.recordAudit(r, nil, "", "auth.login_failed", "identifier", "", map[string]any{"reason": "not_found"})
		writeError(w, http.StatusUnauthorized, "邮箱或密码错误")
		return
	}

	if !crypto.VerifyPassword(req.Password, user.PasswordHash) || !user.PasswordSet {
		uid := user.ID
		s.recordAudit(r, &uid, user.Role, "auth.login_failed", "user", user.ID, map[string]any{"reason": "bad_password"})
		writeError(w, http.StatusUnauthorized, "邮箱或密码错误")
		return
	}

	if user.Disabled {
		uid := user.ID
		s.recordAudit(r, &uid, user.Role, "auth.login_failed", "user", user.ID, map[string]any{"reason": "disabled"})
		writeError(w, http.StatusForbidden, "账号已被停用")
		return
	}

	// The console must not issue a device and session it cannot use.
	if req.AdminOnly && user.Role != model.RoleAdmin {
		writeError(w, http.StatusForbidden, "该账号没有管理员权限")
		return
	}

	now := s.nowFn().UTC()
	rawRefresh, err := crypto.RandomToken()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成会话凭证")
		return
	}
	rtID, _ := crypto.PrefixedID("rt")
	famID, _ := crypto.PrefixedID("fam")

	device := model.Device{
		UserID:     user.ID,
		DeviceID:   devID,
		Name:       devName,
		Platform:   platform,
		AppVersion: appVer,
		LastIP:     middleware.ClientIPFromContext(r.Context()),
		LastSeenAt: now,
		LastSeenMs: now.UnixMilli(),
		CreatedAt:  now,
	}
	rt := model.RefreshToken{
		ID:        rtID,
		UserID:    user.ID,
		DeviceID:  devID,
		FamilyID:  famID,
		TokenHash: crypto.SHA256Hex(rawRefresh),
		ExpiresAt: now.Add(s.cfg.RefreshTTL),
		CreatedAt: now,
	}
	generation, err := s.store.UpsertDeviceAndIssueRefresh(r.Context(), device, rt, user.PasswordHash)
	if errors.Is(err, store.ErrTokenInvalid) {
		writeError(w, http.StatusUnauthorized, "账号状态已变更，请重新登录")
		return
	}
	if err != nil {
		s.logger.Error("login upsert device failed", "err", err)
		writeError(w, http.StatusInternalServerError, "登录失败，请稍后重试")
		return
	}

	accessToken, exp, err := crypto.SignAccessToken(s.cfg.JWTSecret, user.ID, devID, user.Role, generation, now, s.cfg.AccessTTL)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法签发访问凭证")
		return
	}

	devices, _ := s.store.ListDevices(r.Context(), user.ID)
	markCurrentDevice(devices, devID)

	uid := user.ID
	s.recordAudit(r, &uid, user.Role, "auth.login", "device", devID, map[string]any{
		"platform": platform,
	})

	writeJSON(w, http.StatusOK, authResponse{
		AccountID:      user.ID,
		Username:       user.Username,
		Email:          user.Email,
		AvatarURL:      user.AvatarURL,
		HasPassword:    user.PasswordSet,
		OAuthProviders: user.OAuthProviders,
		Role:           user.Role,
		Token:          accessToken,
		RefreshToken:   rawRefresh,
		ExpiresAtMs:    exp.UnixMilli(),
		CreatedAtMs:    user.CreatedAt.UnixMilli(),
		Devices:        devices,
	})
}

func (s *Server) handleRefresh(w http.ResponseWriter, r *http.Request) {
	var req refreshRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	rawOld := strings.TrimSpace(req.RefreshToken)
	if rawOld == "" {
		writeError(w, http.StatusBadRequest, "缺少刷新凭证")
		return
	}

	now := s.nowFn().UTC()
	rawNext, err := crypto.RandomToken()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法签发新凭证")
		return
	}
	nextID, _ := crypto.PrefixedID("rt")
	nextToken := model.RefreshToken{
		ID:        nextID,
		TokenHash: crypto.SHA256Hex(rawNext),
		ExpiresAt: now.Add(s.cfg.RefreshTTL),
		CreatedAt: now,
	}

	user, dev, err := s.store.RotateRefreshToken(r.Context(), crypto.SHA256Hex(rawOld), nextToken, now)
	if err != nil {
		switch {
		case errors.Is(err, store.ErrTokenReused):
			s.recordAudit(r, nil, "", "auth.refresh_reuse_detected", "refresh_token", "", nil)
			writeError(w, http.StatusUnauthorized, "检测到会话凭证异常复用，请重新登录")
		case errors.Is(err, store.ErrUserDisabled):
			writeError(w, http.StatusForbidden, "账号已被停用")
		case errors.Is(err, store.ErrTokenInvalid), errors.Is(err, store.ErrDeviceRevoked):
			writeError(w, http.StatusUnauthorized, "登录会话已失效，请重新登录")
		default:
			s.logger.Error("refresh token failed", "err", err)
			writeError(w, http.StatusInternalServerError, "刷新会话失败")
		}
		return
	}

	accessToken, exp, err := crypto.SignAccessToken(s.cfg.JWTSecret, user.ID, dev.DeviceID, user.Role, dev.Generation, now, s.cfg.AccessTTL)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法签发访问凭证")
		return
	}

	writeJSON(w, http.StatusOK, authResponse{
		AccountID:      user.ID,
		Username:       user.Username,
		Email:          user.Email,
		AvatarURL:      user.AvatarURL,
		HasPassword:    user.PasswordSet,
		OAuthProviders: user.OAuthProviders,
		Role:           user.Role,
		Token:          accessToken,
		RefreshToken:   rawNext,
		ExpiresAtMs:    exp.UnixMilli(),
		CreatedAtMs:    user.CreatedAt.UnixMilli(),
	})
}

func (s *Server) handleLogout(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	now := s.nowFn().UTC()

	if err := s.store.RevokeDevice(r.Context(), auth.User.ID, auth.DeviceID, &auth.DeviceGeneration, now); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
			return
		}
		s.logger.Error("logout failed", "err", err)
		writeError(w, http.StatusInternalServerError, "移除设备失败")
		return
	}
	uid := auth.User.ID
	s.recordAudit(r, &uid, auth.User.Role, "auth.logout", "device", auth.DeviceID, nil)

	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) handleChangePassword(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req changePasswordRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	if len(req.NewPassword) < 8 || len(req.NewPassword) > 128 {
		writeError(w, http.StatusBadRequest, "新密码长度需为 8 至 128 位")
		return
	}
	if auth.User.PasswordSet {
		if req.CurrentPassword == "" {
			writeError(w, http.StatusBadRequest, "请输入当前密码")
			return
		}
		if req.CurrentPassword == req.NewPassword {
			writeError(w, http.StatusBadRequest, "新密码不能与当前密码相同")
			return
		}
		if !crypto.VerifyPassword(req.CurrentPassword, auth.User.PasswordHash) {
			writeError(w, http.StatusUnauthorized, "当前密码不正确")
			return
		}
	}

	newHash, err := crypto.HashPassword(req.NewPassword)
	if err != nil {
		writeError(w, http.StatusBadRequest, "新密码格式无效")
		return
	}

	now := s.nowFn().UTC()
	if err := s.store.ChangePassword(r.Context(), auth.User.ID, auth.User.PasswordHash, newHash, auth.DeviceID, auth.DeviceGeneration, now); err != nil {
		if errors.Is(err, store.ErrTokenInvalid) {
			writeError(w, http.StatusUnauthorized, "当前设备登录态已失效，请重新登录")
			return
		}
		if errors.Is(err, store.ErrRevisionConflict) {
			writeError(w, http.StatusConflict, "密码状态已变更，请刷新账号信息后重试")
			return
		}
		s.logger.Error("change password failed", "err", err)
		writeError(w, http.StatusInternalServerError, "修改密码失败")
		return
	}

	uid := auth.User.ID
	s.recordAudit(r, &uid, auth.User.Role, "auth.change_password", "user", auth.User.ID, map[string]any{
		"keptDeviceId": auth.DeviceID,
		"initialSet":   !auth.User.PasswordSet,
	})

	msg := "密码已更新，其余设备已退出登录"
	if !auth.User.PasswordSet {
		msg = "登录密码已设置"
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"hasPassword": true,
		"message":     msg,
	})
}

func normalizeDeviceInput(deviceID, deviceName, platform, appVersion string) (string, string, string, string, error) {
	devID := strings.TrimSpace(deviceID)
	if devID == "" {
		var err error
		devID, err = crypto.PrefixedID("dev")
		if err != nil {
			return "", "", "", "", err
		}
	}
	if len(devID) > 128 {
		return "", "", "", "", errors.New("设备标识过长")
	}

	devName := strings.TrimSpace(deviceName)
	if devName == "" {
		devName = "Wisp Device"
	}
	if len(devName) > 128 {
		devName = devName[:128]
	}

	plat := strings.ToLower(strings.TrimSpace(platform))
	if plat == "" {
		plat = "android"
	}
	if !model.ValidPlatform(plat) {
		return "", "", "", "", errors.New("不支持的客户端平台")
	}

	ver := strings.TrimSpace(appVersion)
	if len(ver) > 32 {
		ver = ver[:32]
	}
	return devID, devName, plat, ver, nil
}

func markCurrentDevice(devices []model.Device, currentID string) {
	for i := range devices {
		devices[i].Current = devices[i].DeviceID == currentID
		if devices[i].LastSeenMs == 0 && !devices[i].LastSeenAt.IsZero() {
			devices[i].LastSeenMs = devices[i].LastSeenAt.UnixMilli()
		}
	}
}
