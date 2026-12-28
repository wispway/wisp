//go:build windows

package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

var validUserSIDRe = regexp.MustCompile(`^S-1-5-21(-\d+){3,6}$`)

func configureHiddenWindow(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
}

func isRunningAsWindowsService() bool {
	inService, err := svc.IsWindowsService()
	return err == nil && inService
}

func ensureAuthToken(dataDir, userSID string) (string, error) {
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return "", err
	}
	tokenPath := filepath.Join(dataDir, "auth.token")
	var token string
	if raw, err := os.ReadFile(tokenPath); err == nil {
		trimmed := strings.TrimSpace(string(raw))
		if len(trimmed) >= 32 {
			token = trimmed
		}
	}
	if token == "" {
		gen, err := generateRandomToken()
		if err != nil {
			return "", err
		}
		token = gen
		if err := writeFileAtomic(tokenPath, []byte(token)); err != nil {
			return "", err
		}
	}
	if err := applyTokenACL(tokenPath, userSID); err != nil {
		return "", err
	}
	return token, nil
}

func applyTokenACL(tokenPath, userSID string) error {
	// Protected DACL: SYSTEM full, Builtin Administrators full, and installing user read-only.
	sddl := "D:P(A;;FA;;;SY)(A;;FA;;;BA)"
	if validUserSIDRe.MatchString(userSID) {
		sddl += fmt.Sprintf("(A;;FR;;;%s)", userSID)
	}
	sd, err := windows.SecurityDescriptorFromString(sddl)
	if err != nil {
		return err
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return err
	}
	return windows.SetNamedSecurityInfo(
		tokenPath,
		windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION,
		nil,
		nil,
		dacl,
		nil,
	)
}

func installWindowsService(singBoxPath, userSID, dataDir string) error {
	if userSID != "" && !validUserSIDRe.MatchString(userSID) {
		return errors.New("invalid user SID")
	}
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	exe, err = filepath.Abs(exe)
	if err != nil {
		return err
	}
	if _, err := ensureAuthToken(dataDir, userSID); err != nil {
		return err
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	if existing, err := m.OpenService(ServiceName); err == nil {
		_, _ = existing.Control(svc.Stop)
		_ = waitServiceState(existing, svc.Stopped, 5*time.Second)
		_ = existing.Delete()
		_ = existing.Close()
		time.Sleep(400 * time.Millisecond)
	}

	args := []string{"run", "-singbox", singBoxPath, "-data-dir", dataDir}
	if userSID != "" {
		args = append(args, "-user-sid", userSID)
	}
	s, err := m.CreateService(ServiceName, exe, mgr.Config{
		DisplayName: ServiceDisplay,
		Description: ServiceDesc,
		StartType:   mgr.StartAutomatic,
	}, args...)
	if err != nil {
		return err
	}
	defer s.Close()
	if err := s.Start(); err != nil {
		return err
	}
	return waitServiceState(s, svc.Running, 8*time.Second)
}

func uninstallWindowsService(dataDir string) error {
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	if s, err := m.OpenService(ServiceName); err == nil {
		_, _ = s.Control(svc.Stop)
		_ = waitServiceState(s, svc.Stopped, 6*time.Second)
		if err := s.Delete(); err != nil {
			_ = s.Close()
			return err
		}
		_ = s.Close()
	}
	_ = os.RemoveAll(dataDir)
	return nil
}

func waitServiceState(s *mgr.Service, want svc.State, timeout time.Duration) error {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		st, err := s.Query()
		if err == nil && st.State == want {
			return nil
		}
		time.Sleep(150 * time.Millisecond)
	}
	return errors.New("service state transition timed out")
}

type wispSvcHandler struct {
	singBoxPath string
	userSID     string
	dataDir     string
	listenAddr  string
}

func (h *wispSvcHandler) Execute(args []string, r <-chan svc.ChangeRequest, changes chan<- svc.Status) (bool, uint32) {
	const accepts = svc.AcceptStop | svc.AcceptShutdown
	changes <- svc.Status{State: svc.StartPending}

	token, err := ensureAuthToken(h.dataDir, h.userSID)
	if err != nil {
		return false, 1
	}
	ctrl := NewControlServer(token, h.singBoxPath, filepath.Join(h.dataDir, "work"), nil)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	errCh := make(chan error, 1)
	go func() {
		errCh <- runControlHTTP(ctx, h.listenAddr, ctrl)
	}()

	changes <- svc.Status{State: svc.Running, Accepts: accepts}

	for {
		select {
		case err := <-errCh:
			if err != nil {
				return false, 1
			}
			changes <- svc.Status{State: svc.StopPending}
			return false, 0
		case c := <-r:
			switch c.Cmd {
			case svc.Interrogate:
				changes <- c.CurrentStatus
			case svc.Stop, svc.Shutdown:
				changes <- svc.Status{State: svc.StopPending}
				cancel()
				<-errCh
				return false, 0
			}
		}
	}
}

func runAsWindowsService() error {
	fs := flag.NewFlagSet("svc", flag.ContinueOnError)
	singBoxFlag := fs.String("singbox", "", "")
	userSIDFlag := fs.String("user-sid", "", "")
	listenFlag := fs.String("listen", DefaultListen, "")
	dataDirFlag := fs.String("data-dir", defaultDataDir(), "")
	rawArgs := os.Args[1:]
	if len(rawArgs) > 0 && strings.EqualFold(rawArgs[0], "run") {
		rawArgs = rawArgs[1:]
	}
	_ = fs.Parse(rawArgs)

	singBox, err := resolvePinnedSingBox(*singBoxFlag)
	if err != nil {
		return err
	}
	return svc.Run(ServiceName, &wispSvcHandler{
		singBoxPath: singBox,
		userSID:     strings.TrimSpace(*userSIDFlag),
		dataDir:     *dataDirFlag,
		listenAddr:  *listenFlag,
	})
}
