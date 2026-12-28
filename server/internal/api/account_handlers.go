package api

import (
	"errors"
	"net/http"
	"strings"

	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/store"
)

func (s *Server) handleAccountMe(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	devices, _ := s.store.ListDevices(r.Context(), auth.User.ID)
	syncState, _ := s.store.GetSyncState(r.Context(), auth.User.ID)

	writeJSON(w, http.StatusOK, map[string]any{
		"accountId":      auth.User.ID,
		"email":          auth.User.Email,
		"username":       auth.User.Username,
		"avatarUrl":      auth.User.AvatarURL,
		"hasPassword":    auth.User.PasswordSet,
		"oauthProviders": auth.User.OAuthProviders,
		"role":           auth.User.Role,
		"createdAtMs":    auth.User.CreatedAt.UnixMilli(),
		"deviceCount":    len(devices),
		"syncRevision":   syncState.Revision,
	})
}

func (s *Server) handleListDevices(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	devices, err := s.store.ListDevices(r.Context(), auth.User.ID)
	if err != nil {
		s.logger.Error("list devices failed", "err", err)
		writeError(w, http.StatusInternalServerError, "加载设备列表失败")
		return
	}
	markCurrentDevice(devices, auth.DeviceID)
	writeJSON(w, http.StatusOK, map[string]any{
		"devices": devices,
	})
}

func (s *Server) handleRevokeDevice(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	targetID := strings.TrimSpace(r.PathValue("deviceId"))
	if targetID == "" {
		writeError(w, http.StatusBadRequest, "缺少设备标识")
		return
	}

	if err := s.store.RevokeDevice(r.Context(), auth.User.ID, targetID, nil, s.nowFn().UTC()); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "未找到该设备")
			return
		}
		s.logger.Error("revoke device failed", "err", err)
		writeError(w, http.StatusInternalServerError, "移除设备失败")
		return
	}

	uid := auth.User.ID
	s.recordAudit(r, &uid, auth.User.Role, "device.revoke", "device", targetID, nil)
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}
