package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"

	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
)

const (
	defaultGitHubRepo       = "wispway/wisp"
	defaultGitHubAPIBase    = "https://api.github.com"
	maxGitHubReleaseBytes   = 1 * 1024 * 1024
	maxGitHubChecksumBytes  = 256 * 1024
)

var (
	githubRepoPattern = regexp.MustCompile(`^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$`)
	githubTagPattern  = regexp.MustCompile(`^[A-Za-z0-9._+-]{1,64}$`)
)

type syncGitHubReleaseRequest struct {
	Repo string `json:"repo"`
	Tag  string `json:"tag"`
}

type githubReleasePayload struct {
	TagName string               `json:"tag_name"`
	Body    string               `json:"body"`
	Assets  []githubReleaseAsset `json:"assets"`
}

type githubReleaseAsset struct {
	Name               string `json:"name"`
	BrowserDownloadURL string `json:"browser_download_url"`
	Size               int64  `json:"size"`
	Digest             string `json:"digest"`
}

func (s *Server) handleAdminSyncGitHubRelease(w http.ResponseWriter, r *http.Request) {
	auth, _ := middleware.AuthFromContext(r.Context())
	var req syncGitHubReleaseRequest
	if r.ContentLength > 0 {
		if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
			handleDecodeErr(w, err)
			return
		}
	}
	repo := strings.TrimSpace(req.Repo)
	if repo == "" {
		repo = defaultGitHubRepo
	}
	if !githubRepoPattern.MatchString(repo) || strings.Contains(repo, "..") {
		writeError(w, http.StatusBadRequest, "无效的 GitHub 仓库名称")
		return
	}
	tag := strings.TrimSpace(req.Tag)
	if tag != "" && (!githubTagPattern.MatchString(tag) || strings.Contains(tag, "..")) {
		writeError(w, http.StatusBadRequest, "无效的发布标签")
		return
	}

	apiBase := strings.TrimRight(s.githubAPIBase, "/")
	if apiBase == "" {
		apiBase = defaultGitHubAPIBase
	}
	endpoint := apiBase + "/repos/" + repo + "/releases/latest"
	if tag != "" {
		endpoint = apiBase + "/repos/" + repo + "/releases/tags/" + tag
	}

	relPayload, err := s.fetchGitHubRelease(r.Context(), endpoint)
	if err != nil {
		s.logger.Warn("github release sync fetch failed", "repo", repo, "tag", tag, "err", err)
		writeError(w, http.StatusBadGateway, "无法从 GitHub 获取最新发布信息")
		return
	}

	verName := strings.TrimPrefix(strings.TrimPrefix(strings.TrimSpace(relPayload.TagName), "v"), "V")
	verCode := semverToVersionCode(verName)
	if verName == "" || verCode <= 0 {
		writeError(w, http.StatusBadGateway, "GitHub Release 版本号格式无效")
		return
	}

	checksums := s.fetchGitHubChecksums(r.Context(), relPayload.Assets)

	var winAssets []model.ReleaseAsset
	var andAssets []model.ReleaseAsset
	for _, a := range relPayload.Assets {
		name := strings.TrimSpace(a.Name)
		dlURL := strings.TrimSpace(a.BrowserDownloadURL)
		if name == "" || !isHTTPSURL(dlURL) || a.Size < 0 {
			continue
		}
		sha := resolveGitHubAssetSHA(a, checksums)
		if !validSHA256(sha) {
			continue
		}
		lower := strings.ToLower(name)
		switch {
		case strings.HasSuffix(lower, ".apk"):
			andAssets = append(andAssets, model.ReleaseAsset{
				Name:        name,
				ABI:         inferAndroidABI(lower),
				DownloadURL: dlURL,
				SHA256:      sha,
				SizeBytes:   a.Size,
			})
		case strings.Contains(lower, "windows") && (strings.HasSuffix(lower, ".exe") || strings.HasSuffix(lower, ".msi") || strings.HasSuffix(lower, ".zip")):
			winAssets = append(winAssets, model.ReleaseAsset{
				Name:        name,
				ABI:         "x64",
				DownloadURL: dlURL,
				SHA256:      sha,
				SizeBytes:   a.Size,
			})
		}
	}

	if len(winAssets) == 0 && len(andAssets) == 0 {
		writeError(w, http.StatusBadGateway, "未在 GitHub Release 中找到带有效 SHA-256 的客户端安装包")
		return
	}

	now := s.nowFn().UTC()
	notes := strings.TrimSpace(relPayload.Body)
	synced := make([]model.AppRelease, 0, 2)
	for _, item := range []struct {
		platform string
		assets   []model.ReleaseAsset
	}{
		{"windows", winAssets},
		{"android", andAssets},
	} {
		if len(item.assets) == 0 {
			continue
		}
		saved, err := s.store.UpsertRelease(r.Context(), model.AppRelease{
			Platform:     item.platform,
			VersionName:  verName,
			VersionCode:  verCode,
			ReleaseNotes: notes,
			Assets:       item.assets,
			Published:    true,
			CreatedAt:    now,
		})
		if err != nil {
			s.logger.Error("sync github release upsert failed", "platform", item.platform, "err", err)
			writeError(w, http.StatusInternalServerError, "保存同步的发布记录失败")
			return
		}
		synced = append(synced, saved)
	}

	actorID := auth.User.ID
	s.recordAudit(r, &actorID, auth.User.Role, "admin.release.sync_github", "release", verName, map[string]any{
		"repo":      repo,
		"tag":       relPayload.TagName,
		"platforms": len(synced),
	})

	writeJSON(w, http.StatusOK, map[string]any{
		"tag":         relPayload.TagName,
		"versionName": verName,
		"releases":    synced,
	})
}

func (s *Server) fetchGitHubRelease(ctx context.Context, endpoint string) (githubReleasePayload, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return githubReleasePayload{}, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "Wisp-Server")

	resp, err := s.oauthHTTPClient.Do(req)
	if err != nil {
		return githubReleasePayload{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return githubReleasePayload{}, errors.New("github status " + strconv.Itoa(resp.StatusCode))
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxGitHubReleaseBytes+1))
	if err != nil {
		return githubReleasePayload{}, err
	}
	if len(body) > maxGitHubReleaseBytes {
		return githubReleasePayload{}, errors.New("github response too large")
	}
	var out githubReleasePayload
	if err := json.Unmarshal(body, &out); err != nil {
		return githubReleasePayload{}, err
	}
	return out, nil
}

func (s *Server) fetchGitHubChecksums(ctx context.Context, assets []githubReleaseAsset) map[string]string {
	out := make(map[string]string)
	var sumURL string
	for _, a := range assets {
		lower := strings.ToLower(strings.TrimSpace(a.Name))
		if (lower == "sha256sums.txt" || lower == "sha256sums") && isHTTPSURL(a.BrowserDownloadURL) {
			sumURL = strings.TrimSpace(a.BrowserDownloadURL)
			break
		}
	}
	if sumURL == "" {
		return out
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, sumURL, nil)
	if err != nil {
		return out
	}
	req.Header.Set("User-Agent", "Wisp-Server")
	resp, err := s.oauthHTTPClient.Do(req)
	if err != nil {
		return out
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return out
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxGitHubChecksumBytes+1))
	if err != nil || len(body) > maxGitHubChecksumBytes {
		return out
	}
	for _, line := range strings.Split(string(body), "\n") {
		fields := strings.Fields(strings.TrimSpace(line))
		if len(fields) < 2 {
			continue
		}
		sha := strings.ToLower(fields[0])
		if !validSHA256(sha) {
			continue
		}
		name := strings.TrimPrefix(fields[1], "*")
		if idx := strings.LastIndexAny(name, "/\\"); idx >= 0 {
			name = name[idx+1:]
		}
		if name != "" {
			out[strings.ToLower(name)] = sha
		}
	}
	return out
}

func resolveGitHubAssetSHA(a githubReleaseAsset, checksums map[string]string) string {
	digest := strings.ToLower(strings.TrimSpace(a.Digest))
	digest = strings.TrimPrefix(digest, "sha256:")
	if validSHA256(digest) {
		return digest
	}
	return checksums[strings.ToLower(strings.TrimSpace(a.Name))]
}

func inferAndroidABI(lowerName string) string {
	switch {
	case strings.Contains(lowerName, "arm64-v8a"):
		return "arm64-v8a"
	case strings.Contains(lowerName, "armeabi-v7a"):
		return "armeabi-v7a"
	case strings.Contains(lowerName, "x86_64"):
		return "x86_64"
	default:
		return "universal"
	}
}

func semverToVersionCode(ver string) int {
	core := strings.SplitN(strings.SplitN(ver, "+", 2)[0], "-", 2)[0]
	parts := strings.Split(core, ".")
	if len(parts) == 0 || len(parts) > 4 {
		return 0
	}
	nums := [3]int{}
	for i := 0; i < len(parts) && i < 3; i++ {
		n, err := strconv.Atoi(parts[i])
		if err != nil || n < 0 || n > 999 {
			return 0
		}
		nums[i] = n
	}
	code := nums[0]*10000 + nums[1]*100 + nums[2]
	if code <= 0 {
		return 0
	}
	return code
}
