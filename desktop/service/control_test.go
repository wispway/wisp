package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type fakeProc struct {
	pid  int
	done chan error
}

func (f *fakeProc) PID() int                   { return f.pid }
func (f *fakeProc) Wait() error                { return <-f.done }
func (f *fakeProc) Stop(_ time.Duration) error { close(f.done); return nil }

func TestControlServerEnforcesTokenAndSanitizesStartRequests(t *testing.T) {
	workDir := t.TempDir()
	started := make(chan [2]string, 1)
	ctrl := NewControlServer("secret-token-1234567890", "/pinned/sing-box.exe", workDir, func(bin, cfg, wd string, onLog func(string)) (ManagedProcess, error) {
		started <- [2]string{bin, cfg}
		onLog(`token="topsecret" connected`)
		return &fakeProc{pid: 4242, done: make(chan error)}, nil
	})
	ts := httptest.NewServer(ctrl.Handler())
	defer ts.Close()

	// Unauthenticated status must fail
	resp, err := http.Get(ts.URL + "/status")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401, got %d", resp.StatusCode)
	}

	// Reject external_ui and path traversal
	badCases := []StartRequest{
		{
			ClashAPIAddr: "127.0.0.1:19090",
			ConfigJSON:   `{"experimental":{"clash_api":{"external_controller":"127.0.0.1:19090","secret":"0123456789abcdef0123456789abcdef","external_ui":"C:\\Windows"}}}`,
		},
		{
			ClashAPIAddr: "0.0.0.0:19090",
			ConfigJSON:   `{"experimental":{"clash_api":{"external_controller":"0.0.0.0:19090"}}}`,
		},
		{
			ClashAPIAddr: "127.0.0.1:19090",
			ConfigJSON:   `{"experimental":{"clash_api":{"external_controller":"127.0.0.1:19090","secret":"0123456789abcdef0123456789abcdef"}}}`,
			RuleSetFiles: map[string]string{"session/rule_sets/../../evil.json": base64.StdEncoding.EncodeToString([]byte("{}"))},
		},
	}
	for i, tc := range badCases {
		b, _ := json.Marshal(tc)
		req, _ := http.NewRequest(http.MethodPost, ts.URL+"/start", bytes.NewReader(b))
		req.Header.Set("X-Wisp-Service-Token", "secret-token-1234567890")
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		if res.StatusCode != http.StatusBadRequest {
			t.Fatalf("case %d: expected 400, got %d", i, res.StatusCode)
		}
	}

	// Valid start request succeeds and writes rule-set file cleanly
	validReq := StartRequest{
		ClashAPIAddr: "127.0.0.1:19090",
		ConfigJSON:   `{"experimental":{"clash_api":{"external_controller":"127.0.0.1:19090","secret":"0123456789abcdef0123456789abcdef"}}}`,
		RuleSetFiles: map[string]string{"session/rule_sets/policy-ad.json": base64.StdEncoding.EncodeToString([]byte(`{"version":1}`))},
	}
	b, _ := json.Marshal(validReq)
	req, _ := http.NewRequest(http.MethodPost, ts.URL+"/start", bytes.NewReader(b))
	req.Header.Set("X-Wisp-Service-Token", "secret-token-1234567890")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusOK {
		t.Fatalf("expected 200, got %d", res.StatusCode)
	}
	paths := <-started
	startedSingBox, startedConfig := paths[0], paths[1]
	if startedSingBox != "/pinned/sing-box.exe" {
		t.Fatalf("unexpected sing-box path: %s", startedSingBox)
	}
	if _, err := os.Stat(startedConfig); err != nil {
		t.Fatalf("expected config file: %v", err)
	}
	if _, err := os.Stat(filepath.Join(workDir, "session", "rule_sets", "policy-ad.json")); err != nil {
		t.Fatalf("expected rule-set file: %v", err)
	}

	// Logs are redacted and streamed cleanly
	logReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/logs?since=0", nil)
	logReq.Header.Set("X-Wisp-Service-Token", "secret-token-1234567890")
	logRes, err := http.DefaultClient.Do(logReq)
	if err != nil {
		t.Fatal(err)
	}
	var logs LogsResponse
	_ = json.NewDecoder(logRes.Body).Decode(&logs)
	logRes.Body.Close()
	if len(logs.Lines) != 1 || strings.Contains(logs.Lines[0], "topsecret") {
		t.Fatalf("unexpected logs: %+v", logs)
	}

	// Stop cleans up running state
	stopReq, _ := http.NewRequest(http.MethodPost, ts.URL+"/stop", nil)
	stopReq.Header.Set("X-Wisp-Service-Token", "secret-token-1234567890")
	stopRes, err := http.DefaultClient.Do(stopReq)
	if err != nil {
		t.Fatal(err)
	}
	stopRes.Body.Close()
	if stopRes.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on stop, got %d", stopRes.StatusCode)
	}
}
