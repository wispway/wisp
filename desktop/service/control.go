package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	ServiceName      = "WispTunService"
	ServiceDisplay   = "Wisp TUN Service"
	ServiceDesc      = "Privileged TUN core runner for Wisp Desktop"
	DefaultListen    = "127.0.0.1:47891"
	ServiceVersion   = "2.9.0"
	maxStartBodySize = 16 << 20 // 16 MiB
	maxRuleSetFiles  = 100
	maxRuleSetTotal  = 32 << 20 // 32 MiB
	maxLogRingSize   = 400
)

var (
	ruleSetNameRe = regexp.MustCompile(`^[A-Za-z0-9._-]+\.(json|srs)$`)
	secretLogRe   = regexp.MustCompile(`(?i)(password|secret|token|uuid|private_key)([\"=:\s]+)([^\s,\"'}]+)`)
)

type StartRequest struct {
	ConfigJSON   string            `json:"configJson"`
	RuleSetFiles map[string]string `json:"ruleSetFiles,omitempty"`
	ClashAPIAddr string            `json:"clashApiAddr"`
}

type StatusResponse struct {
	Running      bool   `json:"running"`
	PID          int    `json:"pid,omitempty"`
	ClashAPIAddr string `json:"clashApiAddr,omitempty"`
	Version      string `json:"version"`
}

type LogsResponse struct {
	NextSeq int64    `json:"nextSeq"`
	Lines   []string `json:"lines"`
}

type logEntry struct {
	seq  int64
	line string
}

type ManagedProcess interface {
	PID() int
	Stop(timeout time.Duration) error
	Wait() error
}

type ProcessStarter func(singBoxPath, configPath, workDir string, onLog func(string)) (ManagedProcess, error)

type osManagedProcess struct {
	cmd  *exec.Cmd
	done chan error
}

func (p *osManagedProcess) PID() int {
	if p.cmd != nil && p.cmd.Process != nil {
		return p.cmd.Process.Pid
	}
	return 0
}

func (p *osManagedProcess) Wait() error {
	return <-p.done
}

func (p *osManagedProcess) Stop(timeout time.Duration) error {
	if p.cmd == nil || p.cmd.Process == nil {
		return nil
	}
	_ = p.cmd.Process.Kill()
	select {
	case <-p.done:
		return nil
	case <-time.After(timeout):
		return errors.New("process did not exit in time")
	}
}

func defaultProcessStarter(singBoxPath, configPath, workDir string, onLog func(string)) (ManagedProcess, error) {
	cmd := exec.Command(singBoxPath, "run", "-c", configPath, "-D", workDir)
	configureHiddenWindow(cmd)
	pr, pw := io.Pipe()
	cmd.Stdout = pw
	cmd.Stderr = pw
	if err := cmd.Start(); err != nil {
		_ = pr.Close()
		_ = pw.Close()
		return nil, err
	}
	done := make(chan error, 1)
	go func() {
		scanner := bufio.NewScanner(pr)
		scanner.Buffer(make([]byte, 0, 64*1024), 512*1024)
		for scanner.Scan() {
			onLog(sanitizeLogLine(scanner.Text()))
		}
		if scanner.Err() != nil {
			_, _ = io.Copy(io.Discard, pr)
		}
		_ = pr.Close()
	}()
	go func() {
		err := cmd.Wait()
		_ = pw.Close()
		done <- err
		close(done)
	}()
	return &osManagedProcess{cmd: cmd, done: done}, nil
}

type ControlServer struct {
	token       string
	singBoxPath string
	workDir     string
	starter     ProcessStarter

	lifecycle    sync.Mutex // serializes stop, work file replacement, launch and shutdown
	closed       bool
	mu           sync.Mutex
	proc         ManagedProcess
	clashAPIAddr string
	logs         []logEntry
	nextLogSeq   int64
}

func NewControlServer(token, singBoxPath, workDir string, starter ProcessStarter) *ControlServer {
	if starter == nil {
		starter = defaultProcessStarter
	}
	return &ControlServer{
		token:       token,
		singBoxPath: singBoxPath,
		workDir:     workDir,
		starter:     starter,
	}
}

func (s *ControlServer) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]any{
			"service": ServiceName,
			"version": ServiceVersion,
		})
	})
	mux.HandleFunc("GET /status", s.requireAuth(s.handleStatus))
	mux.HandleFunc("POST /start", s.requireAuth(s.handleStart))
	mux.HandleFunc("POST /stop", s.requireAuth(s.handleStop))
	mux.HandleFunc("GET /logs", s.requireAuth(s.handleLogs))
	return mux
}

func (s *ControlServer) requireAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		got := strings.TrimSpace(r.Header.Get("X-Wisp-Service-Token"))
		if got == "" || subtle.ConstantTimeCompare([]byte(got), []byte(s.token)) != 1 {
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "unauthorized"})
			return
		}
		next(w, r)
	}
}

func (s *ControlServer) appendLog(line string) {
	line = sanitizeLogLine(line)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.nextLogSeq++
	s.logs = append(s.logs, logEntry{seq: s.nextLogSeq, line: line})
	if len(s.logs) > maxLogRingSize {
		s.logs = s.logs[len(s.logs)-maxLogRingSize:]
	}
}

func (s *ControlServer) handleStatus(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	running := s.proc != nil
	pid := 0
	if s.proc != nil {
		pid = s.proc.PID()
	}
	addr := s.clashAPIAddr
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, StatusResponse{
		Running:      running,
		PID:          pid,
		ClashAPIAddr: addr,
		Version:      ServiceVersion,
	})
}

func (s *ControlServer) handleLogs(w http.ResponseWriter, r *http.Request) {
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	s.mu.Lock()
	nextSeq := s.nextLogSeq
	lines := make([]string, 0, len(s.logs))
	for _, e := range s.logs {
		if e.seq > since {
			lines = append(lines, e.line)
		}
	}
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, LogsResponse{NextSeq: nextSeq, Lines: lines})
}

func (s *ControlServer) handleStop(w http.ResponseWriter, r *http.Request) {
	if err := s.stopSession(r.Header.Get("X-Wisp-Expected-Controller")); err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "failed to stop core"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *ControlServer) StopCore() error { return s.stopSession("") }

func (s *ControlServer) stopSession(expected string) error {
	s.lifecycle.Lock()
	defer s.lifecycle.Unlock()
	s.mu.Lock()
	replaced := expected != "" && expected != s.clashAPIAddr
	s.mu.Unlock()
	if replaced {
		return nil
	} // A delayed cleanup must not stop a newer session.
	return s.stopLocked()
}

func (s *ControlServer) shutdown() error {
	s.lifecycle.Lock()
	defer s.lifecycle.Unlock()
	s.closed = true
	return s.stopLocked()
}

func (s *ControlServer) stopLocked() error {
	s.mu.Lock()
	proc := s.proc
	s.mu.Unlock()
	// Stop can block on logging/Wait. Never hold mu across it or forget a live child.
	if proc != nil {
		if err := proc.Stop(2 * time.Second); err != nil {
			return err
		}
		s.mu.Lock()
		s.proc = nil
		s.clashAPIAddr = ""
		s.mu.Unlock()
	}
	return nil
}

func (s *ControlServer) handleStart(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, maxStartBodySize+1))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "failed to read request"})
		return
	}
	if len(body) > maxStartBodySize {
		writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "request too large"})
		return
	}
	var req StartRequest
	if err := json.Unmarshal(body, &req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json"})
		return
	}
	if err := validateStartRequest(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}
	decodedRuleSets, err := decodeAndValidateRuleSets(req.RuleSetFiles)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
		return
	}

	s.lifecycle.Lock()
	defer s.lifecycle.Unlock()
	if s.closed || r.Context().Err() != nil {
		writeJSON(w, http.StatusServiceUnavailable, map[string]string{"error": "service shutting down"})
		return
	}
	if err := s.stopLocked(); err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "failed to stop previous core"})
		return
	}
	s.mu.Lock()
	s.logs = nil
	s.mu.Unlock()

	configPath, err := s.materializeWorkFiles(req.ConfigJSON, decodedRuleSets)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "failed to write config"})
		return
	}

	proc, err := s.starter(s.singBoxPath, configPath, s.workDir, s.appendLog)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "failed to start sing-box"})
		return
	}

	s.mu.Lock()
	s.proc = proc
	s.clashAPIAddr = req.ClashAPIAddr
	pid := proc.PID()
	s.mu.Unlock()

	go func(current ManagedProcess) {
		_ = current.Wait()
		s.mu.Lock()
		if s.proc == current {
			s.proc = nil
			s.clashAPIAddr = ""
		}
		s.mu.Unlock()
	}(proc)

	writeJSON(w, http.StatusOK, StatusResponse{
		Running:      true,
		PID:          pid,
		ClashAPIAddr: req.ClashAPIAddr,
		Version:      ServiceVersion,
	})
}

func validateLoopbackHostPort(addr string) error {
	host, portStr, err := net.SplitHostPort(strings.TrimSpace(addr))
	if err != nil {
		return errors.New("invalid loopback address")
	}
	if host != "127.0.0.1" {
		return errors.New("address must bind 127.0.0.1")
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 1024 || port > 65535 {
		return errors.New("invalid port")
	}
	return nil
}

func validateStartRequest(req *StartRequest) error {
	if err := validateLoopbackHostPort(req.ClashAPIAddr); err != nil {
		return fmt.Errorf("invalid clashApiAddr: %w", err)
	}
	if strings.TrimSpace(req.ConfigJSON) == "" {
		return errors.New("configJson is required")
	}
	var root map[string]any
	if err := json.Unmarshal([]byte(req.ConfigJSON), &root); err != nil {
		return errors.New("configJson must be a valid JSON object")
	}
	if err := validateCompiledConfig(root, req); err != nil {
		return err
	}
	// Only pass the validated representation to the core, never ambiguous duplicate keys.
	encoded, err := json.Marshal(root)
	if err != nil {
		return err
	}
	req.ConfigJSON = string(encoded)
	return nil
}

func decodeAndValidateRuleSets(files map[string]string) (map[string][]byte, error) {
	if len(files) > maxRuleSetFiles {
		return nil, errors.New("too many rule-set files")
	}
	out := make(map[string][]byte, len(files))
	total := 0
	seen := map[string]bool{}
	for rawRel, b64 := range files {
		clean := strings.ReplaceAll(rawRel, "\\", "/")
		if !strings.HasPrefix(clean, "session/rule_sets/") || strings.Contains(clean, "..") {
			return nil, fmt.Errorf("illegal rule-set path: %s", rawRel)
		}
		base := strings.TrimPrefix(clean, "session/rule_sets/")
		key := strings.ToLower(base)
		if !filepath.IsLocal(base) || seen[key] || strings.Contains(base, "/") || !ruleSetNameRe.MatchString(base) {
			return nil, fmt.Errorf("illegal rule-set filename: %s", rawRel)
		}
		data, err := base64.StdEncoding.DecodeString(b64)
		if err != nil {
			return nil, fmt.Errorf("invalid base64 for %s", base)
		}
		total += len(data)
		if total > maxRuleSetTotal {
			return nil, errors.New("rule-set files exceed size limit")
		}
		seen[key] = true
		out[base] = data
	}
	return out, nil
}

func (s *ControlServer) materializeWorkFiles(configJSON string, ruleSets map[string][]byte) (string, error) {
	sessionDir := filepath.Join(s.workDir, "session")
	ruleSetDir := filepath.Join(sessionDir, "rule_sets")
	if err := os.RemoveAll(ruleSetDir); err != nil {
		return "", err
	}
	if err := os.MkdirAll(ruleSetDir, 0o700); err != nil {
		return "", err
	}
	for name, data := range ruleSets {
		target := filepath.Join(ruleSetDir, name)
		if err := writeFileAtomic(target, data); err != nil {
			return "", err
		}
	}
	configPath := filepath.Join(sessionDir, "config.json")
	if err := writeFileAtomic(configPath, []byte(configJSON)); err != nil {
		return "", err
	}
	return configPath, nil
}

func writeFileAtomic(path string, data []byte) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".wisp-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, path)
}

func generateRandomToken() (string, error) {
	buf := make([]byte, 32)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return hex.EncodeToString(buf), nil
}

func sanitizeLogLine(line string) string {
	return secretLogRe.ReplaceAllString(line, "${1}${2}***")
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}

func runControlHTTP(ctx context.Context, ln net.Listener, ctrl *ControlServer) error {
	srv := &http.Server{
		Handler:           ctrl.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      20 * time.Second,
		IdleTimeout:       30 * time.Second,
	}
	errCh := make(chan error, 1)
	go func() {
		err := srv.Serve(ln)
		if err != nil && !errors.Is(err, http.ErrServerClosed) {
			errCh <- err
		}
		close(errCh)
	}()
	select {
	case <-ctx.Done():
		stopErr := ctrl.shutdown()
		shutCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		if err := srv.Shutdown(shutCtx); err != nil {
			_ = srv.Close()
		}
		return stopErr
	case err := <-errCh:
		_ = ctrl.shutdown()
		return err
	}
}
