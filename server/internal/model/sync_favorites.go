package model

import (
	"encoding/json"
	"math"
	"sort"
)

// PrepareSyncFavorites runs under the same lock as the revision check in both stores.
func PrepareSyncFavorites(next map[string]json.RawMessage, current json.RawMessage, rollback bool, device string, now int64) error {
	const field = "favoriteNodes"
	if !rollback && next[field] != nil {
		return nil
	}
	var old struct {
		Favorites json.RawMessage `json:"favoriteNodes"`
	}
	if err := json.Unmarshal(current, &old); err != nil {
		return err
	}
	if old.Favorites == nil {
		return nil
	}
	if !rollback {
		// Clients predating favorites omit this field when re-encoding a v2 payload.
		next[field] = old.Favorites
		return nil
	}

	// Restoring the old timestamps alone lets the next offline client undo the
	// rollback. Publish the snapshot as new writes, including explicit removals.
	var before, restored []syncRecordEnvelope
	if err := json.Unmarshal(old.Favorites, &before); err != nil {
		return err
	}
	if raw := next[field]; raw != nil {
		if err := json.Unmarshal(raw, &restored); err != nil {
			return err
		}
	}
	// Keep the newest timestamp per ID. Ties remain ties so the clients' normal
	// deterministic delete/device/value ordering still applies to duplicate IDs.
	latest := make(map[string]int64)
	for _, rec := range restored {
		if err := validateRecord(rec, "favorite"); err != nil {
			return err
		}
		latest[rec.ID] = max(latest[rec.ID], *rec.UpdatedAtMs)
	}
	stamps := make(map[string]int64)
	for _, rec := range before {
		if err := validateRecord(rec, "favorite"); err != nil {
			return err
		}
		stamp := max(*rec.UpdatedAtMs, latest[rec.ID])
		stamps[rec.ID] = max(stamps[rec.ID], now, min(stamp, int64(math.MaxInt64-1))+1)
	}
	out := make([]syncRecordEnvelope, 0, len(restored))
	for _, rec := range restored {
		if *rec.UpdatedAtMs == latest[rec.ID] {
			stamp := max(now, stamps[rec.ID], *rec.UpdatedAtMs)
			rec.UpdatedAtMs = &stamp
			out = append(out, rec)
		}
	}
	for id, stamp := range stamps {
		if _, exists := latest[id]; !exists {
			out = append(out, syncRecordEnvelope{ID: id, UpdatedAtMs: &stamp, OriginDeviceID: device, Deleted: true})
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	raw, err := json.Marshal(out)
	if err == nil {
		next[field] = raw
	}
	return err
}
