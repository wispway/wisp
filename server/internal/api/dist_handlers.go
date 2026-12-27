package api

import (
	"errors"
	"net/http"
	"strings"

	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

func (s *Server) handleLatestRelease(w http.ResponseWriter, r *http.Request) {
	platform := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("platform")))
	if platform == "" {
		platform = "android"
	}
	if !model.ValidReleasePlatform(platform) {
		writeError(w, http.StatusBadRequest, "不支持的发布平台")
		return
	}
	rel, err := s.store.LatestRelease(r.Context(), platform)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "暂无已发布版本")
			return
		}
		s.logger.Error("latest release failed", "err", err)
		writeError(w, http.StatusInternalServerError, "查询版本信息失败")
		return
	}
	writeJSON(w, http.StatusOK, rel)
}

func (s *Server) handleLatestPolicyData(w http.ResponseWriter, r *http.Request) {
	bundle, err := s.store.LatestPolicyBundle(r.Context())
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "暂无已发布策略数据包")
			return
		}
		s.logger.Error("latest policy bundle failed", "err", err)
		writeError(w, http.StatusInternalServerError, "查询策略数据包失败")
		return
	}
	writeJSON(w, http.StatusOK, bundle)
}
