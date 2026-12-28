package api

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/wispway/wisp/server/internal/crypto"
	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
	"github.com/wispway/wisp/server/internal/store"
)

const (
	oauthStateTTL        = 10 * time.Minute
	oauthExchangeCodeTTL = 2 * time.Minute
	maxPendingOAuthItems = 4096
	maxOAuthRespBytes    = 512 * 1024
)

type oauthStateEntry struct {
	ClientState   string
	CallbackURL   string
	Provider      string
	RedirectURI   string
	CodeChallenge string
	ExpiresAt     time.Time
}

type oauthExchangeEntry struct {
	UserID        string
	Provider      string
	RedirectURI   string
	CodeChallenge string
	ExpiresAt     time.Time
}

type oauthMemStore struct {
	mu     sync.Mutex
	states map[string]oauthStateEntry
	codes  map[string]oauthExchangeEntry
}

func newOAuthMemStore() *oauthMemStore {
	return &oauthMemStore{
		states: make(map[string]oauthStateEntry),
		codes:  make(map[string]oauthExchangeEntry),
	}
}

func (o *oauthMemStore) putState(key string, entry oauthStateEntry, now time.Time) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	for k, v := range o.states {
		if !now.Before(v.ExpiresAt) {
			delete(o.states, k)
		}
	}
	if len(o.states) >= maxPendingOAuthItems {
		return false
	}
	o.states[key] = entry
	return true
}

func (o *oauthMemStore) consumeState(key string, now time.Time) (oauthStateEntry, bool) {
	o.mu.Lock()
	defer o.mu.Unlock()
	entry, ok := o.states[key]
	if !ok {
		return oauthStateEntry{}, false
	}
	delete(o.states, key)
	if !now.Before(entry.ExpiresAt) {
		return oauthStateEntry{}, false
	}
	return entry, true
}

func (o *oauthMemStore) putCode(key string, entry oauthExchangeEntry, now time.Time) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	for k, v := range o.codes {
		if !now.Before(v.ExpiresAt) {
			delete(o.codes, k)
		}
	}
	if len(o.codes) >= maxPendingOAuthItems {
		return false
	}
	o.codes[key] = entry
	return true
}

func (o *oauthMemStore) consumeCode(key string, now time.Time) (oauthExchangeEntry, bool) {
	o.mu.Lock()
	defer o.mu.Unlock()
	entry, ok := o.codes[key]
	if !ok {
		return oauthExchangeEntry{}, false
	}
	delete(o.codes, key)
	if !now.Before(entry.ExpiresAt) {
		return oauthExchangeEntry{}, false
	}
	return entry, true
}

type oauthExchangeRequest struct {
	Code         string `json:"code"`
	CodeVerifier string `json:"codeVerifier"`
	RedirectURI  string `json:"redirectUri"`
	DeviceID     string `json:"deviceId"`
	DeviceName   string `json:"deviceName"`
	Platform     string `json:"platform"`
	AppVersion   string `json:"appVersion"`
}

func (s *Server) publicBaseURL(r *http.Request) string {
	if s.cfg.PublicBaseURL != "" {
		return strings.TrimRight(s.cfg.PublicBaseURL, "/")
	}
	scheme := "http"
	if r.TLS != nil {
		scheme = "https"
	}
	host := strings.TrimSpace(r.Host)
	if s.cfg.TrustProxy {
		if fp := strings.TrimSpace(strings.Split(r.Header.Get("X-Forwarded-Proto"), ",")[0]); fp != "" {
			lower := strings.ToLower(fp)
			if lower == "https" || lower == "http" {
				scheme = lower
			}
		}
		if fh := strings.TrimSpace(strings.Split(r.Header.Get("X-Forwarded-Host"), ",")[0]); fh != "" && !strings.ContainsAny(fh, " \r\n\t/@") {
			host = fh
		}
	}
	if host == "" {
		return ""
	}
	return scheme + "://" + host
}

func (s *Server) configuredOAuthProviders(r *http.Request) []model.OAuthProviderInfo {
	enabled := s.cfg.EnabledOAuthProviders()
	if len(enabled) == 0 {
		return nil
	}
	base := s.publicBaseURL(r)
	if base == "" {
		return nil
	}
	out := make([]model.OAuthProviderInfo, 0, len(enabled))
	for _, id := range enabled {
		label := "GitHub"
		if id == "google" {
			label = "Google"
		}
		out = append(out, model.OAuthProviderInfo{
			ID:      id,
			Label:   label,
			AuthURL: base + "/v1/auth/oauth/" + id + "/start",
		})
	}
	return out
}

func isAllowedClientRedirectURI(raw string) bool {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" || len(trimmed) > 256 {
		return false
	}
	u, err := url.Parse(trimmed)
	if err != nil || u.User != nil || strings.ContainsAny(trimmed, "?#") {
		return false
	}
	switch strings.ToLower(u.Scheme) {
	case "wisp":
		return strings.EqualFold(u.Host, "oauth") && u.Path == "/callback"
	case "http":
		host := strings.ToLower(u.Hostname())
		if host != "127.0.0.1" && host != "localhost" {
			return false
		}
		portStr := u.Port()
		if portStr == "" {
			return false
		}
		port, err := strconv.Atoi(portStr)
		if err != nil || port < 1 || port > 65535 {
			return false
		}
		return u.Path == "/oauth/callback"
	default:
		return false
	}
}

func isValidPKCEChallenge(challenge string) bool {
	if len(challenge) != base64.RawURLEncoding.EncodedLen(sha256.Size) {
		return false
	}
	decoded, err := base64.RawURLEncoding.Strict().DecodeString(challenge)
	return err == nil && len(decoded) == sha256.Size
}

func verifyPKCES256(verifier, expectedChallenge string) bool {
	if len(verifier) < 43 || len(verifier) > 128 {
		return false
	}
	for _, c := range verifier {
		if !(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || strings.ContainsRune("-._~", c)) {
			return false
		}
	}
	sum := sha256.Sum256([]byte(verifier))
	computed := base64.RawURLEncoding.EncodeToString(sum[:])
	return subtle.ConstantTimeCompare([]byte(computed), []byte(expectedChallenge)) == 1
}

func (s *Server) providerEnabled(provider string) bool {
	switch provider {
	case "github":
		return s.cfg.OAuthGitHubClientID != "" && s.cfg.OAuthGitHubClientSecret != ""
	case "google":
		return s.cfg.OAuthGoogleClientID != "" && s.cfg.OAuthGoogleClientSecret != ""
	default:
		return false
	}
}

func (s *Server) handleOAuthStart(w http.ResponseWriter, r *http.Request) {
	provider := strings.ToLower(strings.TrimSpace(r.PathValue("provider")))
	if !s.providerEnabled(provider) {
		writeError(w, http.StatusNotFound, "该第三方登录方式未启用")
		return
	}
	redirectURI := strings.TrimSpace(r.URL.Query().Get("redirect_uri"))
	if !isAllowedClientRedirectURI(redirectURI) {
		writeError(w, http.StatusBadRequest, "无效的客户端回调地址")
		return
	}
	clientState := r.URL.Query().Get("client_state")
	challenge := r.URL.Query().Get("code_challenge")
	method := strings.TrimSpace(r.URL.Query().Get("code_challenge_method"))
	if len(clientState) > 128 || !isValidPKCEChallenge(challenge) || method != "S256" {
		writeError(w, http.StatusBadRequest, "缺少有效的 PKCE 参数")
		return
	}
	base := s.publicBaseURL(r)
	if base == "" {
		writeError(w, http.StatusInternalServerError, "服务器未配置公开访问地址")
		return
	}
	state, err := crypto.RandomToken()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法初始化授权状态")
		return
	}
	now := s.nowFn().UTC()
	callbackURL := base + "/v1/auth/oauth/" + provider + "/callback"
	if !s.oauth.putState(state, oauthStateEntry{
		ClientState:   clientState,
		CallbackURL:   callbackURL,
		Provider:      provider,
		RedirectURI:   redirectURI,
		CodeChallenge: challenge,
		ExpiresAt:     now.Add(oauthStateTTL),
	}, now) {
		writeError(w, http.StatusTooManyRequests, "当前登录请求过多，请稍后重试")
		return
	}

	var authEndpoint string
	q := url.Values{}
	q.Set("state", state)
	q.Set("redirect_uri", callbackURL)
	switch provider {
	case "github":
		authEndpoint = s.cfg.OAuthGitHubAuthURL
		q.Set("client_id", s.cfg.OAuthGitHubClientID)
		q.Set("scope", "read:user user:email")
	case "google":
		authEndpoint = s.cfg.OAuthGoogleAuthURL
		q.Set("client_id", s.cfg.OAuthGoogleClientID)
		q.Set("response_type", "code")
		q.Set("scope", "openid email profile")
		q.Set("prompt", "select_account")
	}

	target := authEndpoint + "?" + q.Encode()
	http.Redirect(w, r, target, http.StatusFound)
}

func (s *Server) handleOAuthCallback(w http.ResponseWriter, r *http.Request) {
	provider := strings.ToLower(strings.TrimSpace(r.PathValue("provider")))
	stateParam := strings.TrimSpace(r.URL.Query().Get("state"))
	now := s.nowFn().UTC()
	entry, ok := s.oauth.consumeState(stateParam, now)
	if !ok || entry.Provider != provider {
		writeError(w, http.StatusBadRequest, "登录授权已过期或无效，请返回客户端重试")
		return
	}
	if errCode := strings.TrimSpace(r.URL.Query().Get("error")); errCode != "" {
		entry.redirectError(w, r, "oauth_denied")
		return
	}
	upstreamCode := strings.TrimSpace(r.URL.Query().Get("code"))
	if upstreamCode == "" {
		entry.redirectError(w, r, "missing_code")
		return
	}
	identity, err := s.fetchOAuthIdentity(r.Context(), provider, upstreamCode, entry.CallbackURL)
	if err != nil {
		s.logger.Warn("oauth identity fetch failed", "provider", provider, "err", err)
		entry.redirectError(w, r, "provider_error")
		return
	}
	email, err := model.NormalizeEmail(identity.Email)
	if err != nil {
		entry.redirectError(w, r, "email_unavailable")
		return
	}

	avatarURL := model.NormalizeAvatarURL(identity.AvatarURL)
	user, err := s.store.FindUserByEmail(r.Context(), email)
	if err != nil {
		if !errors.Is(err, store.ErrNotFound) {
			entry.redirectError(w, r, "server_error")
			return
		}
		settings, sErr := s.store.GetServerSettings(r.Context(), s.cfg.RequireInvite)
		if sErr != nil {
			entry.redirectError(w, r, "server_error")
			return
		}
		if settings.RequireInvite {
			entry.redirectError(w, r, "invite_required")
			return
		}
		created, cErr := s.createOAuthUser(r.Context(), email, identity.Username, avatarURL, provider, now)
		if errors.Is(cErr, store.ErrInvalidInvite) {
			entry.redirectError(w, r, "invite_required")
			return
		}
		if cErr != nil {
			s.logger.Error("oauth auto-register failed", "provider", provider, "err", cErr)
			entry.redirectError(w, r, "register_failed")
			return
		}
		user = created
	}
	if !user.Disabled {
		var patch store.UserPatch
		needPatch := false
		if avatarURL != "" && user.AvatarURL != avatarURL {
			patch.AvatarURL = &avatarURL
			needPatch = true
		}
		hasProv := false
		for _, p := range user.OAuthProviders {
			if p == provider {
				hasProv = true
				break
			}
		}
		if !hasProv {
			p := provider
			patch.AddOAuthProvider = &p
			needPatch = true
		}
		if needPatch {
			if updated, uErr := s.store.UpdateUser(r.Context(), user.ID, patch, now); uErr == nil {
				user = updated
			} else if patch.AddOAuthProvider != nil {
				// Avatar refresh is best effort, but do not issue a login code
				// claiming a successful link that did not persist.
				entry.redirectError(w, r, "server_error")
				return
			}
		}
	}
	if user.Disabled {
		entry.redirectError(w, r, "account_disabled")
		return
	}

	wispCode, err := crypto.RandomToken()
	if err != nil {
		entry.redirectError(w, r, "server_error")
		return
	}
	now = s.nowFn().UTC()
	if !s.oauth.putCode(wispCode, oauthExchangeEntry{
		UserID:        user.ID,
		Provider:      provider,
		RedirectURI:   entry.RedirectURI,
		CodeChallenge: entry.CodeChallenge,
		ExpiresAt:     now.Add(oauthExchangeCodeTTL),
	}, now) {
		entry.redirectError(w, r, "server_busy")
		return
	}

	q := url.Values{}
	q.Set("code", wispCode)
	q.Set("provider", provider)
	entry.redirect(w, r, q)
}

func (s *Server) handleOAuthExchange(w http.ResponseWriter, r *http.Request) {
	var req oauthExchangeRequest
	if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
		handleDecodeErr(w, err)
		return
	}
	code := strings.TrimSpace(req.Code)
	if code == "" || strings.TrimSpace(req.CodeVerifier) == "" || strings.TrimSpace(req.RedirectURI) == "" {
		writeError(w, http.StatusBadRequest, "缺少授权交换参数")
		return
	}
	now := s.nowFn().UTC()
	entry, ok := s.oauth.consumeCode(code, now)
	if !ok {
		writeError(w, http.StatusUnauthorized, "登录授权码无效或已过期，请重新登录")
		return
	}
	if req.RedirectURI != entry.RedirectURI || !verifyPKCES256(req.CodeVerifier, entry.CodeChallenge) {
		writeError(w, http.StatusUnauthorized, "授权校验失败，请重新登录")
		return
	}

	devID, devName, platform, appVer, err := normalizeDeviceInput(req.DeviceID, req.DeviceName, req.Platform, req.AppVersion)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}

	user, err := s.store.GetUserByID(r.Context(), entry.UserID)
	if err != nil {
		writeError(w, http.StatusUnauthorized, "账号不存在")
		return
	}
	if user.Disabled {
		writeError(w, http.StatusForbidden, "账号已被停用")
		return
	}

	rawRefresh, err := crypto.RandomToken()
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成会话凭证")
		return
	}
	rtID, err := crypto.PrefixedID("rt")
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成会话凭证")
		return
	}
	famID, err := crypto.PrefixedID("fam")
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法生成会话凭证")
		return
	}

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
		s.logger.Error("oauth exchange upsert device failed", "err", err)
		writeError(w, http.StatusInternalServerError, "登录失败，请稍后重试")
		return
	}

	accessToken, exp, err := crypto.SignAccessToken(s.cfg.JWTSecret, user.ID, devID, user.Role, generation, now, s.cfg.AccessTTL)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "无法签发访问凭证")
		return
	}

	devices, err := s.store.ListDevices(r.Context(), user.ID)
	if err != nil {
		devices = []model.Device{device}
	}
	markCurrentDevice(devices, devID)

	uid := user.ID
	s.recordAudit(r, &uid, user.Role, "auth.oauth_login", "device", devID, map[string]any{
		"provider": entry.Provider,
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

type oauthIdentity struct {
	Email     string
	Username  string
	AvatarURL string
}

func (s *Server) fetchOAuthIdentity(ctx context.Context, provider, code, callbackURL string) (oauthIdentity, error) {
	switch provider {
	case "github":
		return s.fetchGitHubIdentity(ctx, code, callbackURL)
	case "google":
		return s.fetchGoogleIdentity(ctx, code, callbackURL)
	default:
		return oauthIdentity{}, errors.New("unsupported provider")
	}
}

func (s *Server) fetchGitHubIdentity(ctx context.Context, code, callbackURL string) (oauthIdentity, error) {
	form := url.Values{}
	form.Set("client_id", s.cfg.OAuthGitHubClientID)
	form.Set("client_secret", s.cfg.OAuthGitHubClientSecret)
	form.Set("code", code)
	form.Set("redirect_uri", callbackURL)

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, s.cfg.OAuthGitHubTokenURL, strings.NewReader(form.Encode()))
	if err != nil {
		return oauthIdentity{}, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")

	var tokenResp struct {
		AccessToken string `json:"access_token"`
		Error       string `json:"error"`
	}
	if err := s.doOAuthJSON(req, &tokenResp); err != nil {
		return oauthIdentity{}, err
	}
	if tokenResp.AccessToken == "" {
		return oauthIdentity{}, errors.New("github access token missing")
	}

	userReq, err := http.NewRequestWithContext(ctx, http.MethodGet, s.cfg.OAuthGitHubUserURL, nil)
	if err != nil {
		return oauthIdentity{}, err
	}
	userReq.Header.Set("Accept", "application/vnd.github+json")
	userReq.Header.Set("Authorization", "Bearer "+tokenResp.AccessToken)
	userReq.Header.Set("User-Agent", "Wisp-Server")

	var ghUser struct {
		Login     string `json:"login"`
		AvatarURL string `json:"avatar_url"`
	}
	if err := s.doOAuthJSON(userReq, &ghUser); err != nil {
		return oauthIdentity{}, err
	}
	// /user only reports a display address. Use the verified primary address
	// consistently whether the profile is public or private.
	email := ""
	emReq, err := http.NewRequestWithContext(ctx, http.MethodGet, s.cfg.OAuthGitHubEmailsURL, nil)
	if err != nil {
		return oauthIdentity{}, err
	}
	emReq.Header.Set("Accept", "application/vnd.github+json")
	emReq.Header.Set("Authorization", "Bearer "+tokenResp.AccessToken)
	emReq.Header.Set("User-Agent", "Wisp-Server")
	var emails []struct {
		Email    string `json:"email"`
		Primary  bool   `json:"primary"`
		Verified bool   `json:"verified"`
	}
	if err := s.doOAuthJSON(emReq, &emails); err != nil {
		return oauthIdentity{}, err
	}
	for _, item := range emails {
		if item.Verified && item.Primary {
			email = item.Email
			break
		}
	}
	if email == "" {
		for _, item := range emails {
			if item.Verified {
				email = item.Email
				break
			}
		}
	}
	if email == "" {
		return oauthIdentity{}, errors.New("github verified email not found")
	}
	return oauthIdentity{Email: email, Username: ghUser.Login, AvatarURL: ghUser.AvatarURL}, nil
}

func (s *Server) fetchGoogleIdentity(ctx context.Context, code, callbackURL string) (oauthIdentity, error) {
	form := url.Values{}
	form.Set("client_id", s.cfg.OAuthGoogleClientID)
	form.Set("client_secret", s.cfg.OAuthGoogleClientSecret)
	form.Set("code", code)
	form.Set("redirect_uri", callbackURL)
	form.Set("grant_type", "authorization_code")

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, s.cfg.OAuthGoogleTokenURL, strings.NewReader(form.Encode()))
	if err != nil {
		return oauthIdentity{}, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")

	var tokenResp struct {
		AccessToken string `json:"access_token"`
	}
	if err := s.doOAuthJSON(req, &tokenResp); err != nil {
		return oauthIdentity{}, err
	}
	if tokenResp.AccessToken == "" {
		return oauthIdentity{}, errors.New("google access token missing")
	}

	userReq, err := http.NewRequestWithContext(ctx, http.MethodGet, s.cfg.OAuthGoogleUserURL, nil)
	if err != nil {
		return oauthIdentity{}, err
	}
	userReq.Header.Set("Accept", "application/json")
	userReq.Header.Set("Authorization", "Bearer "+tokenResp.AccessToken)

	var gUser struct {
		Email         string `json:"email"`
		VerifiedEmail bool   `json:"verified_email"`
		Name          string `json:"name"`
		Picture       string `json:"picture"`
	}
	if err := s.doOAuthJSON(userReq, &gUser); err != nil {
		return oauthIdentity{}, err
	}
	if !gUser.VerifiedEmail || strings.TrimSpace(gUser.Email) == "" {
		return oauthIdentity{}, errors.New("google verified email not found")
	}
	username := strings.ReplaceAll(strings.TrimSpace(gUser.Name), " ", "_")
	return oauthIdentity{Email: gUser.Email, Username: username, AvatarURL: gUser.Picture}, nil
}

func (s *Server) doOAuthJSON(req *http.Request, dst any) error {
	resp, err := s.oauthHTTPClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return errors.New("upstream oauth status " + strconv.Itoa(resp.StatusCode))
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxOAuthRespBytes+1))
	if err != nil {
		return err
	}
	if len(body) > maxOAuthRespBytes {
		return errors.New("upstream oauth response too large")
	}
	return json.Unmarshal(body, dst)
}

func (s *Server) createOAuthUser(ctx context.Context, email, preferredUsername, avatarURL, provider string, now time.Time) (model.User, error) {
	baseName := strings.ReplaceAll(strings.TrimSpace(preferredUsername), " ", "_")
	username, err := model.NormalizeUsername(baseName, email)
	if err != nil {
		username, err = model.NormalizeUsername("", email)
		if err != nil {
			return model.User{}, err
		}
	}
	randomPw, err := crypto.RandomToken()
	if err != nil {
		return model.User{}, err
	}
	pwHash, err := crypto.HashPassword(randomPw)
	if err != nil {
		return model.User{}, err
	}
	for attempt := 0; attempt < 4; attempt++ {
		candidate := username
		if attempt > 0 {
			suffix, err := crypto.RandomHex(2)
			if err != nil {
				return model.User{}, err
			}
			if len(candidate) > 27 {
				candidate = strings.ToValidUTF8(candidate[:27], "")
			}
			candidate = candidate + "_" + suffix
		}
		userID, err := crypto.PrefixedID("usr")
		if err != nil {
			return model.User{}, err
		}
		created, err := s.store.RegisterUser(ctx, store.RegisterUserParams{
			User: model.User{
				ID:             userID,
				Email:          email,
				Username:       candidate,
				AvatarURL:      avatarURL,
				PasswordHash:   pwHash,
				PasswordSet:    false,
				OAuthProviders: model.DecodeOAuthProviders(provider),
				Role:           model.RoleUser,
				Disabled:       false,
				CreatedAt:      now,
				UpdatedAt:      now,
			},
			RequireInvite: s.cfg.RequireInvite,
			DeferSession:  true,
			Now:           now,
		})
		if err == nil {
			return created, nil
		}
		if errors.Is(err, store.ErrAlreadyExists) {
			if existing, fErr := s.store.FindUserByEmail(ctx, email); fErr == nil {
				return existing, nil
			}
			continue
		}
		return model.User{}, err
	}
	return model.User{}, errors.New("could not allocate unique username")
}

func (entry oauthStateEntry) redirectError(w http.ResponseWriter, r *http.Request, errCode string) {
	entry.redirect(w, r, url.Values{"error": {errCode}})
}

func (entry oauthStateEntry) redirect(w http.ResponseWriter, r *http.Request, q url.Values) {
	if entry.ClientState != "" {
		q.Set("client_state", entry.ClientState)
	}
	http.Redirect(w, r, entry.RedirectURI+"?"+q.Encode(), http.StatusFound)
}
