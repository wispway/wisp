//go:build windows

package main

import (
	"context"
	"crypto/sha256"
	_ "embed"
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
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

//go:embed sing-box-windows-amd64.sha256
var engineDigest string

func verifiedEngine(data []byte) bool {
	return fmt.Sprintf("%x", sha256.Sum256(data)) == strings.TrimSpace(engineDigest)
}

var validUserSIDRe = regexp.MustCompile(`^S-1-5-21(-\d+){3,6}$`)

func configureHiddenWindow(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
}

func isRunningAsWindowsService() bool {
	inService, err := svc.IsWindowsService()
	return err == nil && inService
}

func defaultDataDir() string {
	// ProgramData permits standard users to pre-create a directory and fake the
	// client credential file before the first install. Use the protected parent.
	base, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, 0)
	if err != nil {
		return ""
	}
	return filepath.Join(base, "WispTunService")
}

func privateDir(dataDir string, create bool) error {
	if !filepath.IsAbs(dataDir) || !strings.EqualFold(filepath.Clean(dataDir), defaultDataDir()) {
		return errors.New("unexpected service directory")
	}
	return checkPrivateDir(dataDir, create)
}

// Protect the directory at creation, including temp files. Never adopt a writable tree.
func checkPrivateDir(dataDir string, create bool) error {
	name, err := windows.UTF16PtrFromString(dataDir)
	if err != nil {
		return err
	}
	sd, err := windows.SecurityDescriptorFromString("O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)")
	if err != nil {
		return err
	}
	if create {
		sa := windows.SecurityAttributes{Length: uint32(unsafe.Sizeof(windows.SecurityAttributes{})), SecurityDescriptor: sd}
		if err := windows.CreateDirectory(name, &sa); err != nil && !errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
			return err
		}
	}
	attrs, err := windows.GetFileAttributes(name)
	if err != nil {
		return err
	}
	if attrs&windows.FILE_ATTRIBUTE_REPARSE_POINT != 0 || attrs&windows.FILE_ATTRIBUTE_DIRECTORY == 0 {
		return errors.New("unsafe service directory")
	}
	actual, err := windows.GetNamedSecurityInfo(dataDir, windows.SE_FILE_OBJECT, windows.OWNER_SECURITY_INFORMATION|windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		return err
	}
	if !matchesProtectedACL(actual, sd) {
		return errors.New("unexpected service directory owner or ACL")
	}
	return nil
}

// Windows may retain the auto-inheritance processing marker (AI) when
// protecting a DACL. Still require P, the exact ACEs and any requested owner.
func matchesProtectedACL(actual, expected *windows.SECURITY_DESCRIPTOR) bool {
	return strings.Replace(actual.String(), "D:PAI(", "D:P(", 1) == expected.String()
}

func writeCredentials(dataDir, userSID string, credentials []byte) error {
	if err := privateDir(dataDir, true); err != nil {
		return err
	}
	tokenPath := filepath.Join(dataDir, "auth.token")
	if err := writeFileAtomic(tokenPath, credentials); err != nil {
		return err
	}
	return applyTokenACL(tokenPath, userSID)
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
	// Verify the same bytes that will be staged, before replacing a working service.
	if !strings.EqualFold(filepath.Join(filepath.Dir(exe), "sing-box.exe"), singBoxPath) {
		return errors.New("service requires bundled sing-box.exe")
	}
	engineBytes, err := os.ReadFile(singBoxPath)
	if err != nil {
		return err
	}
	if !verifiedEngine(engineBytes) {
		return errors.New("bundled engine digest mismatch")
	}
	helperBytes, err := os.ReadFile(exe)
	if err != nil {
		return err
	}
	if err := privateDir(dataDir, true); err != nil {
		return err
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()
	if err := removeService(m); err != nil {
		return err
	}
	// SCM must not depend on files in the per-user desktop installation.
	installed := filepath.Join(dataDir, "wisp-service.exe")
	engine := filepath.Join(dataDir, "sing-box.exe")
	if err := writeFileAtomic(engine, engineBytes); err != nil {
		return err
	}
	if err := writeFileAtomic(installed, helperBytes); err != nil {
		return err
	}
	args := []string{"run", "-singbox", engine, "-data-dir", dataDir}
	if userSID != "" {
		args = append(args, "-user-sid", userSID)
	}
	s, err := m.CreateService(ServiceName, installed, mgr.Config{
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
	if !filepath.IsAbs(dataDir) || !strings.EqualFold(filepath.Clean(dataDir), defaultDataDir()) {
		return errors.New("unexpected service directory")
	}
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	if err := removeService(m); err != nil {
		return err
	}
	if err := privateDir(dataDir, false); err != nil {
		if errors.Is(err, windows.ERROR_FILE_NOT_FOUND) || errors.Is(err, windows.ERROR_PATH_NOT_FOUND) {
			return nil
		}
		return err
	}
	return os.RemoveAll(dataDir)
}

func removeService(m *mgr.Mgr) error {
	s, err := m.OpenService(ServiceName)
	if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		return nil
	}
	if err != nil {
		return err
	}
	defer s.Close()
	_, _ = s.Control(svc.Stop)
	if err := waitServiceState(s, svc.Stopped, 8*time.Second); err != nil {
		return err
	}
	return s.Delete()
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

	ln, token, err := listenControl(h.listenAddr, h.dataDir, h.userSID)
	if err != nil {
		return false, 1
	}
	ctrl := NewControlServer(token, h.singBoxPath, filepath.Join(h.dataDir, "work"), nil)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	errCh := make(chan error, 1)
	go func() {
		errCh <- runControlHTTP(ctx, ln, ctrl)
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
