package api

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"

	"github.com/wispway/wisp/server/internal/middleware"
	"github.com/wispway/wisp/server/internal/model"
)

const (
	defaultGitHubRepo      = "wispway/wisp"
	defaultGitHubAPIBase   = "https://api.github.com"
	maxGitHubReleaseBytes  = 1 * 1024 * 1024
	maxGitHubChecksumBytes = 256 * 1024
)

var (
	githubRepoPattern    = regexp.MustCompile(`^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$`)
	githubVersionPattern = regexp.MustCompile(`^[0-9]+(\.[0-9]+){0,2}(-[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$`)
	githubTagPattern     = regexp.MustCompile(`^[A-Za-z0-9._+-]{1,64}$`)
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
	if r.ContentLength != 0 {
		if err := decodeJSON(w, r, defaultJSONBodyLimit, &req); err != nil {
			handleDecodeErr(w, err)
			return
		}
	}
	repo := strings.TrimSpace(req.Repo)
	if repo == "" {
		repo = defaultGitHubRepo
	}
	if !githubRepoPattern.MatchString(repo) || strings.Contains(repo, "..") || strings.HasPrefix(repo, "./") || strings.HasSuffix(repo, "/.") {
		writeError(w, http.StatusBadRequest, "无效的 GitHub 仓库名称")
		return
	}
	tag := strings.TrimSpace(req.Tag)
	if tag != "" && (!githubTagPattern.MatchString(tag) || strings.Contains(tag, "..") || tag == ".") {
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

	verName := relPayload.TagName
	if strings.HasPrefix(verName, "v") || strings.HasPrefix(verName, "V") {
		verName = verName[1:]
	}
	verCode := semverToVersionCode(verName)
	if (tag != "" && tag != relPayload.TagName) || verCode <= 0 {
		writeError(w, http.StatusBadGateway, "GitHub Release 版本号格式无效")
		return
	}

	var checksums map[string]string

	var winAssets []model.ReleaseAsset
	var andAssets []model.ReleaseAsset
	for _, a := range relPayload.Assets {
		name := strings.TrimSpace(a.Name)
		dlURL := strings.TrimSpace(a.BrowserDownloadURL)
		lower := strings.ToLower(name)
		android := strings.HasSuffix(lower, ".apk")
		windows := strings.Contains(lower, "windows") && (strings.HasSuffix(lower, ".exe") || strings.HasSuffix(lower, ".msi") || strings.HasSuffix(lower, ".zip"))
		if !android && !windows {
			continue
		}
		if !s.githubAssetURL(dlURL) || a.Size <= 0 {
			writeError(w, http.StatusBadGateway, "GitHub Release 安装包地址或大小无效")
			return
		}
		sha := resolveGitHubAssetSHA(a, checksums)
		if sha == "" && checksums == nil {
			checksums = s.fetchGitHubChecksums(r.Context(), relPayload.Assets)
			sha = resolveGitHubAssetSHA(a, checksums)
		}
		// A failed checksum download must not replace an existing multi-ABI
		// release with a partial list of just the assets with inline digests.
		if !validSHA256(sha) {
			writeError(w, http.StatusBadGateway, "GitHub Release 安装包缺少有效的 SHA-256")
			return
		}
		asset := model.ReleaseAsset{Name: name, DownloadURL: dlURL, SHA256: sha, SizeBytes: a.Size}
		if android {
			asset.ABI = inferAndroidABI(lower)
			andAssets = append(andAssets, asset)
		} else {
			asset.ABI = "x64"
			winAssets = append(winAssets, asset)
		}
	}

	if len(winAssets) == 0 && len(andAssets) == 0 {
		writeError(w, http.StatusBadGateway, "未在 GitHub Release 中找到带有效 SHA-256 的客户端安装包")
		return
	}

	now := s.nowFn().UTC()
	notes := strings.TrimSpace(relPayload.Body)
	releases := make([]model.AppRelease, 0, 2)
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
		releases = append(releases, model.AppRelease{
			Platform:     item.platform,
			VersionName:  verName,
			VersionCode:  verCode,
			ReleaseNotes: notes,
			Assets:       item.assets,
			Published:    true,
			CreatedAt:    now,
		})
	}
	synced, err := s.store.UpsertReleases(r.Context(), releases)
	if err != nil {
		s.logger.Error("sync github release upsert failed", "err", err)
		writeError(w, http.StatusInternalServerError, "保存同步的发布记录失败")
		return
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

// The API and asset origins are different. A test API override trusts only
// that exact origin, not arbitrary hosts returned in a release document.
func (s *Server) githubOrigin(u *url.URL, asset bool) bool {
	if u == nil || u.Scheme != "https" || u.User != nil || u.Hostname() == "" {
		return false
	}
	if s.githubAPIBase != "" {
		base, err := url.Parse(s.githubAPIBase)
		return err == nil && u.Host == base.Host
	}
	if !asset {
		return u.Host == "api.github.com"
	}
	switch u.Host {
	case "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com":
		return true
	}
	return false
}

func (s *Server) githubAssetURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	return err == nil && s.githubOrigin(u, true)
}

func (s *Server) githubGet(req *http.Request, asset bool) (*http.Response, error) {
	if !s.githubOrigin(req.URL, asset) {
		return nil, errors.New("invalid GitHub origin")
	}
	// Do not mutate the shared OAuth client's redirect policy.
	client := *s.oauthHTTPClient
	client.CheckRedirect = func(next *http.Request, via []*http.Request) error {
		if len(via) >= 5 || !s.githubOrigin(next.URL, asset) {
			return http.ErrUseLastResponse
		}
		if check := s.oauthHTTPClient.CheckRedirect; check != nil {
			return check(next, via)
		}
		return nil
	}
	return client.Do(req)
}

func (s *Server) fetchGitHubRelease(ctx context.Context, endpoint string) (githubReleasePayload, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return githubReleasePayload{}, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "Wisp-Server")

	resp, err := s.githubGet(req, false)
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
		if (lower == "sha256sums.txt" || lower == "sha256sums") && s.githubAssetURL(a.BrowserDownloadURL) {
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
	resp, err := s.githubGet(req, true)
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
		line = strings.TrimSpace(line)
		if len(line) <= 65 || (line[64] != ' ' && line[64] != '\t') {
			continue
		}
		sha := strings.ToLower(line[:64])
		if !validSHA256(sha) {
			continue
		}
		name := strings.TrimPrefix(strings.TrimSpace(line[64:]), "*")
		if idx := strings.LastIndexAny(name, "/\\"); idx >= 0 {
			name = name[idx+1:]
		}
		if name != "" {
			if old, exists := out[name]; exists && old != sha {
				out[name] = "" // ambiguous basename
			} else {
				out[name] = sha
			}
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
	return checksums[strings.TrimSpace(a.Name)]
}

func inferAndroidABI(lowerName string) string {
	switch {
	case strings.Contains(lowerName, "arm64"), strings.Contains(lowerName, "aarch64"):
		return "arm64-v8a"
	case strings.Contains(lowerName, "armeabi-v7a"), strings.Contains(lowerName, "armv7"), strings.Contains(lowerName, "arm32"):
		return "armeabi-v7a"
	case strings.Contains(lowerName, "x86_64"), strings.Contains(lowerName, "x86-64"), strings.Contains(lowerName, "amd64"):
		return "x86_64"
	case strings.Contains(lowerName, "x86"):
		return "x86"
	case strings.Contains(lowerName, "armeabi"):
		return "armeabi"
	case strings.Contains(lowerName, "riscv"), strings.Contains(lowerName, "mips"):
		return ""
	default:
		return "universal"
	}
}

func semverToVersionCode(ver string) int {
	if len(ver) > 64 || !githubVersionPattern.MatchString(ver) {
		return 0
	}
	core := strings.SplitN(strings.SplitN(ver, "+", 2)[0], "-", 2)[0]
	parts := strings.Split(core, ".")
	nums := [3]int{}
	for i := range parts {
		n, err := strconv.Atoi(parts[i])
		if err != nil || n < 0 || n > 999 || (i > 0 && n > 99) {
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
