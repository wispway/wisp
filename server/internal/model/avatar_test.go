package model

import (
	"strings"
	"testing"
)

func TestNormalizeAvatarURL(t *testing.T) {
	const github = "https://avatars.githubusercontent.com/u/1?v=4"
	for _, raw := range []string{github, "https://lh3.googleusercontent.com/p", "https://googleusercontent.com/p"} {
		if got := NormalizeAvatarURL(" " + raw + " "); got != raw {
			t.Errorf("%q -> %q", raw, got)
		}
	}
	for _, raw := range []string{"http://avatars.githubusercontent.com/p", "https://googleusercontent.com.example.net/p", "https://example.net/p", "https://user@lh3.googleusercontent.com/", "https://lh3.googleusercontent.com:8443/", github + strings.Repeat("x", 512), "https://lh3.googleusercontent.com/" + strings.Repeat("界", 100)} {
		if got := NormalizeAvatarURL(raw); got != "" {
			t.Errorf("accepted %q", raw)
		}
	}
}
