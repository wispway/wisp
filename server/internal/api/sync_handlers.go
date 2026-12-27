package api

import (
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

type syncStateResponse struct {
	Payload     json.RawMessage `json:"payload"`
	Vault       json.RawMessage `json:"vault,omitempty"`
	Revision    int64           `json:"revision"`
	UpdatedAtMs int64           `json:"updatedAtMs"`
}

type putSyncStateRequest struct {
	Payload          json.RawMessage `json:"payload"`
	Vault            json.RawMessage `json:"vault"`
	ExpectedRevision *int64          `json:"expectedRevision"`
}

type snapshotSummary struct {
	ID            int64  `json:"id"`
	Revision      int64  `json:"revision"`
	SchemaVersion int    `json:"schemaVersion"`
	DeviceID      string `json:"deviceId"`
	CreatedAtMs   int64  `json:"createdAtMs"`
	HasVault      bool   `json:"hasVault"`
}

func (s *Server) handleGetSyncState(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	state, err := s.store.GetSyncState(r.Context(), auth.User.ID)
	if err != nil {
		s.logger.Error("get sync state failed", "err", err)
		writeError(w, http.StatusInternalServerError, "读取云端配置失败")
		return
	}
	writeJSON(w, http.StatusOK, buildSyncResponse(state))
}

func (s *Server) handlePutSyncState(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req putSyncStateRequest
	if err := decodeJSON(w, r, s.cfg.MaxSyncBodyBytes, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}

	schemaVersion, _, err := model.ValidateSyncPayload(req.Payload)
	if err != nil {
		writeError(w, http.StatusBadRequest, "同步数据结构无效: "+err.Error())
		return
	}
	if err := model.ValidateEncryptedVault(req.Vault); err != nil {
		writeError(w, http.StatusBadRequest, "加密保险库数据无效: "+err.Error())
		return
	}

	now := s.nowFn().UTC()
	saved, err := s.store.SaveSyncState(r.Context(), store.SaveSyncParams{
		UserID:           auth.User.ID,
		DeviceID:         auth.DeviceID,
		SchemaVersion:    schemaVersion,
		ExpectedRevision: req.ExpectedRevision,
		PayloadJSON:      req.Payload,
		VaultJSON:        req.Vault,
		MaxSnapshots:     s.cfg.MaxSnapshots,
		Now:              now,
	})
	if err != nil {
		if errors.Is(err, store.ErrRevisionConflict) {
			writeJSON(w, http.StatusConflict, map[string]any{
				"message": "远端配置已有更新，请合并后重试",
				"state":   buildSyncResponse(saved),
			})
			return
		}
		s.logger.Error("save sync state failed", "err", err)
		writeError(w, http.StatusInternalServerError, "保存云端配置失败")
		return
	}

	writeJSON(w, http.StatusOK, buildSyncResponse(saved))
}

func (s *Server) handleListSyncSnapshots(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	limit := queryInt(r, "limit", 20, 1, 50)
	snaps, err := s.store.ListSyncSnapshots(r.Context(), auth.User.ID, limit)
	if err != nil {
		s.logger.Error("list sync snapshots failed", "err", err)
		writeError(w, http.StatusInternalServerError, "读取历史快照失败")
		return
	}
	items := make([]snapshotSummary, 0, len(snaps))
	for _, sn := range snaps {
		items = append(items, snapshotSummary{
			ID:            sn.ID,
			Revision:      sn.Revision,
			SchemaVersion: sn.SchemaVersion,
			DeviceID:      sn.DeviceID,
			CreatedAtMs:   sn.CreatedAtMs,
			HasVault:      len(sn.VaultJSON) > 0 && string(sn.VaultJSON) != "null",
		})
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"snapshots": items,
	})
}

func (s *Server) handleRollbackSyncSnapshot(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	targetRev, err := strconv.ParseInt(r.PathValue("revision"), 10, 64)
	if err != nil || targetRev <= 0 {
		writeError(w, http.StatusBadRequest, "无效快照版本号")
		return
	}

	saved, err := s.store.RollbackSyncState(r.Context(), auth.User.ID, targetRev, auth.DeviceID, s.cfg.MaxSnapshots, s.nowFn().UTC())
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "未找到对应历史快照")
			return
		}
		s.logger.Error("rollback sync snapshot failed", "err", err)
		writeError(w, http.StatusInternalServerError, "回滚快照失败")
		return
	}

	uid := auth.User.ID
	s.recordAudit(r, &uid, auth.User.Role, "sync.rollback", "sync_state", auth.User.ID, map[string]any{
		"targetRevision": targetRev,
		"newRevision":    saved.Revision,
		"deviceId":       auth.DeviceID,
	})

	resp := buildSyncResponse(saved)
	writeJSON(w, http.StatusOK, map[string]any{
		"revision":    resp.Revision,
		"updatedAtMs": resp.UpdatedAtMs,
		"state":       resp,
	})
}

func buildSyncResponse(state model.SyncState) syncStateResponse {
	patched := patchPayloadMetadata(state.PayloadJSON, state.Revision, state.UpdatedAtMs)
	var vault json.RawMessage
	if len(state.VaultJSON) > 0 && string(state.VaultJSON) != "null" {
		vault = state.VaultJSON
	}
	return syncStateResponse{
		Payload:     patched,
		Vault:       vault,
		Revision:    state.Revision,
		UpdatedAtMs: state.UpdatedAtMs,
	}
}

// patchPayloadMetadata aligns payload.revision and payload.updatedAtMs with the server-authoritative values.
func patchPayloadMetadata(raw json.RawMessage, revision, updatedAtMs int64) json.RawMessage {
	if len(raw) == 0 {
		raw = model.DefaultEmptySyncPayload()
	}
	var obj map[string]any
	if err := json.Unmarshal(raw, &obj); err != nil {
		return raw
	}
	obj["revision"] = revision
	if updatedAtMs > 0 {
		obj["updatedAtMs"] = updatedAtMs
	}
	out, err := json.Marshal(obj)
	if err != nil {
		return raw
	}
	return out
}
