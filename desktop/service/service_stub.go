//go:build !windows

package main

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

func configureHiddenWindow(_ *exec.Cmd) {}

func isRunningAsWindowsService() bool { return false }

func runAsWindowsService() error { return errors.New("windows only") }

func installWindowsService(_, _, _ string) error { return errors.New("windows only") }

func uninstallWindowsService(_ string) error { return errors.New("windows only") }

func ensureAuthToken(dataDir, _ string) (string, error) {
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return "", err
	}
	tokenPath := filepath.Join(dataDir, "auth.token")
	if raw, err := os.ReadFile(tokenPath); err == nil {
		if t := strings.TrimSpace(string(raw)); len(t) >= 32 {
			return t, nil
		}
	}
	gen, err := generateRandomToken()
	if err != nil {
		return "", err
	}
	if err := writeFileAtomic(tokenPath, []byte(gen)); err != nil {
		return "", err
	}
	return gen, nil
}
