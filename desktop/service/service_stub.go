//go:build !windows

package main

import (
	"errors"
	"os"
	"os/exec"
	"path/filepath"
)

func defaultDataDir() string { return filepath.Join(os.TempDir(), "WispServiceV2") }

func configureHiddenWindow(_ *exec.Cmd) {}

func isRunningAsWindowsService() bool { return false }

func runAsWindowsService() error { return errors.New("windows only") }

func installWindowsService(_, _, _ string) error { return errors.New("windows only") }

func uninstallWindowsService(_ string) error { return errors.New("windows only") }

func writeCredentials(dataDir, _ string, credentials []byte) error {
	if err := os.MkdirAll(dataDir, 0700); err != nil {
		return err
	}
	return writeFileAtomic(filepath.Join(dataDir, "auth.token"), credentials)
}
