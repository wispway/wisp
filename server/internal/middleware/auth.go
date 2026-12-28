package middleware

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

// AuthContext carries verified user and device identity attached to authenticated requests.
type AuthContext struct {
	User             model.User
	DeviceID         string
	DeviceGeneration int64
	TokenID          string
}

// AuthFromContext extracts the verified AuthContext if present.
func AuthFromContext(ctx context.Context) (AuthContext, bool) {
	v, ok := ctx.Value(ctxKeyAuth).(AuthContext)
	return v, ok
}

// Authenticate validates the Bearer Access JWT and verifies live user + device status against the store.
func Authenticate(secret []byte, st store.Store, nowFn func() time.Time) func(http.Handler) http.Handler {
	if nowFn == nil {
		nowFn = time.Now
	}
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			rawAuth := strings.TrimSpace(r.Header.Get("Authorization"))
			if len(rawAuth) < 8 || !strings.EqualFold(rawAuth[:7], "Bearer ") {
				writeJSONError(w, http.StatusUnauthorized, "缺少有效登录凭证")
				return
			}
			token := strings.TrimSpace(rawAuth[7:])
			now := nowFn().UTC()

			claims, err := crypto.ParseAccessToken(secret, token, now)
			if err != nil {
				if errors.Is(err, crypto.ErrExpiredToken) {
					writeJSONError(w, http.StatusUnauthorized, "登录凭证已过期，请刷新会话")
					return
				}
				writeJSONError(w, http.StatusUnauthorized, "无效登录凭证")
				return
			}

			user, err := st.GetUserByID(r.Context(), claims.Subject)
			if err != nil {
				writeJSONError(w, http.StatusUnauthorized, "账号不存在或已失效")
				return
			}
			if user.Disabled {
				writeJSONError(w, http.StatusForbidden, "账号已被停用")
				return
			}

			dev, err := st.GetDevice(r.Context(), user.ID, claims.DeviceID)
			if err != nil || dev.Revoked || dev.Generation != claims.Generation {
				writeJSONError(w, http.StatusUnauthorized, "当前设备登录态已失效，请重新登录")
				return
			}

			// Opportunistically update device last_seen_at if older than 60s.
			if now.Sub(dev.LastSeenAt) > time.Minute {
				_ = st.TouchDevice(r.Context(), user.ID, dev.DeviceID, ClientIPFromContext(r.Context()), now)
			}

			ctx := context.WithValue(r.Context(), ctxKeyAuth, AuthContext{
				User:             user,
				DeviceID:         dev.DeviceID,
				DeviceGeneration: dev.Generation,
				TokenID:          claims.TokenID,
			})
			next.ServeHTTP(w, r.WithContext(ctx))
		})
	}
}

// RequireAdmin ensures the authenticated principal holds the admin role.
func RequireAdmin(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth, ok := AuthFromContext(r.Context())
		if !ok {
			writeJSONError(w, http.StatusUnauthorized, "需要登录")
			return
		}
		if auth.User.Role != model.RoleAdmin {
			writeJSONError(w, http.StatusForbidden, "仅管理员可访问此接口")
			return
		}
		next.ServeHTTP(w, r)
	})
}
