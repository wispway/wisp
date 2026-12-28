package web

import (
	"embed"
	"io/fs"
	"net/http"
	"path"
	"strings"
)

//go:embed static/*
var embeddedFS embed.FS

const adminCSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: https://avatars.githubusercontent.com https://googleusercontent.com https://*.googleusercontent.com; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"

// Handler serves the embedded Wisp Web Admin console under /admin/ with strict security headers.
func Handler() http.Handler {
	sub, err := fs.Sub(embeddedFS, "static")
	if err != nil {
		panic("failed to load embedded admin web assets: " + err.Error())
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}

		// Strip /admin prefix and clean relative path safely.
		rel := strings.TrimPrefix(r.URL.Path, "/admin")
		if rel == "" || rel == "/" {
			serveFile(w, r, sub, "index.html", "text/html; charset=utf-8")
			return
		}
		if !strings.HasPrefix(rel, "/assets/") {
			http.NotFound(w, r)
			return
		}

		assetName := strings.TrimPrefix(rel, "/assets/")
		cleaned := path.Clean("/" + assetName)
		if cleaned != "/"+assetName || strings.Contains(assetName, "/") || assetName == "" || assetName == "." || assetName == ".." {
			http.NotFound(w, r)
			return
		}

		contentType := mimeForAsset(assetName)
		if contentType == "" {
			http.NotFound(w, r)
			return
		}
		serveFile(w, r, sub, assetName, contentType)
	})
}

func serveFile(w http.ResponseWriter, r *http.Request, fsys fs.FS, name, contentType string) {
	data, err := fs.ReadFile(fsys, name)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Security-Policy", adminCSP)
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(data)
	}
}

func mimeForAsset(name string) string {
	switch path.Ext(name) {
	case ".css":
		return "text/css; charset=utf-8"
	case ".js":
		return "application/javascript; charset=utf-8"
	case ".svg":
		return "image/svg+xml"
	case ".png":
		return "image/png"
	default:
		return ""
	}
}
