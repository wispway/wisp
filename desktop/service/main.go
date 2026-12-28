package main

import (
	"context"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
)

func defaultDataDir() string {
	if pd := strings.TrimSpace(os.Getenv("ProgramData")); pd != "" {
		return filepath.Join(pd, "WispService")
	}
	return filepath.Join(os.TempDir(), "WispService")
}

func resolvePinnedSingBox(explicit string) (string, error) {
	candidate := strings.TrimSpace(explicit)
	if candidate == "" {
		exe, err := os.Executable()
		if err != nil {
			return "", err
		}
		candidate = filepath.Join(filepath.Dir(exe), "sing-box.exe")
	}
	abs, err := filepath.Abs(candidate)
	if err != nil {
		return "", err
	}
	info, err := os.Stat(abs)
	if err != nil || info.IsDir() {
		return "", fmt.Errorf("sing-box binary not found: %s", abs)
	}
	return abs, nil
}

func main() {
	if isRunningAsWindowsService() {
		if err := runAsWindowsService(); err != nil {
			os.Exit(1)
		}
		return
	}

	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: wisp-service <install|uninstall|run> [flags]")
		os.Exit(2)
	}
	sub := strings.ToLower(strings.TrimSpace(os.Args[1]))
	fs := flag.NewFlagSet(sub, flag.ExitOnError)
	singBoxFlag := fs.String("singbox", "", "pinned path to sing-box.exe")
	userSIDFlag := fs.String("user-sid", "", "Windows user SID granted read access to service auth token")
	listenFlag := fs.String("listen", DefaultListen, "loopback listen address")
	dataDirFlag := fs.String("data-dir", defaultDataDir(), "service data directory")
	_ = fs.Parse(os.Args[2:])

	switch sub {
	case "install":
		singBox, err := resolvePinnedSingBox(*singBoxFlag)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		if err := installWindowsService(singBox, strings.TrimSpace(*userSIDFlag), *dataDirFlag); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println("installed")
	case "uninstall":
		if err := uninstallWindowsService(*dataDirFlag); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println("uninstalled")
	case "run":
		singBox, err := resolvePinnedSingBox(*singBoxFlag)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		token, err := ensureAuthToken(*dataDirFlag, strings.TrimSpace(*userSIDFlag))
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		ctrl := NewControlServer(token, singBox, filepath.Join(*dataDirFlag, "work"), nil)
		ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer cancel()
		if err := runControlHTTP(ctx, *listenFlag, ctrl); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
	default:
		fmt.Fprintf(os.Stderr, "unknown command: %s\n", sub)
		os.Exit(2)
	}
}
