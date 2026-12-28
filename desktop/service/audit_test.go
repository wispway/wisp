package main

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const apiConfig = `"experimental":{"clash_api":{"external_controller":"127.0.0.1:19090","secret":"0123456789abcdef0123456789abcdef"}}`

func startTest(ctrl *ControlServer) int {
	b, _ := json.Marshal(StartRequest{ClashAPIAddr: "127.0.0.1:19090", ConfigJSON: "{" + apiConfig + "}"})
	r := httptest.NewRequest("POST", "/start", strings.NewReader(string(b)))
	w := httptest.NewRecorder()
	ctrl.handleStart(w, r)
	return w.Code
}

func TestStartsSerializedAndShutdownFinal(t *testing.T) {
	entered, release := make(chan struct{}), make(chan struct{})
	var calls atomic.Int32
	first := &fakeProc{pid: 1, done: make(chan error)}
	ctrl := NewControlServer("", "", t.TempDir(), func(_, _, _ string, _ func(string)) (ManagedProcess, error) {
		if calls.Add(1) == 1 {
			close(entered)
			<-release
			return first, nil
		}
		select {
		case <-first.done:
		default:
			t.Error("launched two live processes")
		}
		return &fakeProc{pid: 2, done: make(chan error)}, nil
	})
	result := make(chan int, 2)
	go func() { result <- startTest(ctrl) }()
	<-entered
	go func() { result <- startTest(ctrl) }()
	select {
	case <-result:
		t.Fatal("second start bypassed pending launch")
	case <-time.After(30 * time.Millisecond):
	}
	close(release)
	if <-result != 200 || <-result != 200 {
		t.Fatal("starts failed")
	}
	if err := ctrl.shutdown(); err != nil {
		t.Fatal(err)
	}
	if startTest(ctrl) != 503 || calls.Load() != 2 {
		t.Fatal("start after shutdown")
	}
}

type stuckProc struct{ fakeProc }

func (*stuckProc) Stop(time.Duration) error { return errors.New("timeout") }
func TestFailedStopKeepsOwnership(t *testing.T) {
	ctrl := NewControlServer("", "", t.TempDir(), func(_, _, _ string, _ func(string)) (ManagedProcess, error) { panic("unexpected replacement") })
	proc := &stuckProc{}
	ctrl.proc = proc
	if ctrl.StopCore() == nil || startTest(ctrl) != 500 || ctrl.proc != proc {
		t.Fatal("lost running process")
	}
}

func TestPrivilegedCompilerSubset(t *testing.T) {
	req := StartRequest{ClashAPIAddr: "127.0.0.1:19090", RuleSetFiles: map[string]string{"session/rule_sets/a.json": "e30="}}
	for _, extra := range []string{`"log":{"output":"file"}`, `"Log":{"Output":"file"}`, `"route":{"rule_set":[{"type":"local","path":"other"}]}`, `"outbounds":[{"type":"http","tls":{"certificate_path":"file"}}]`, `"dns":{"servers":[{"type":"hosts","path":"file"}]}`, `"experimental":{"clash_api":{"external_controller":"127.0.0.1:19090"}}`} {
		req.ConfigJSON = "{" + apiConfig + "," + extra + "}"
		if validateStartRequest(&req) == nil {
			t.Errorf("accepted %s", extra)
		}
	}
	req.ConfigJSON = "{" + apiConfig + `,"route":{"rule_set":[{"type":"local","path":"session/rule_sets/a.json"}]},"inbounds":[{"type":"tun"}],"outbounds":[{"type":"vmess","transport":{"type":"ws","path":"/","headers":{"Host":"example.com"}}}]}`
	if err := validateStartRequest(&req); err != nil {
		t.Fatal(err)
	}
	if _, err := decodeAndValidateRuleSets(map[string]string{"session/rule_sets/a.json": "", "session/rule_sets/A.json": ""}); err == nil {
		t.Fatal("case collision")
	}
}

func TestServiceIdentityPinnedAndRotated(t *testing.T) {
	token, cert, data, err := newIdentity()
	if err != nil {
		t.Fatal(err)
	}
	parts := strings.Split(string(data), "\n")
	if len(parts) != 2 || parts[0] != token {
		t.Fatal("bad credential format")
	}
	der, err := base64.StdEncoding.DecodeString(parts[1])
	if err != nil {
		t.Fatal(err)
	}
	leaf, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(leaf)
	verify := func(c tls.Certificate) error {
		actual, err := x509.ParseCertificate(c.Certificate[0])
		if err != nil {
			return err
		}
		_, err = actual.Verify(x509.VerifyOptions{Roots: roots, DNSName: "127.0.0.1"})
		return err
	}
	if err := verify(cert); err != nil {
		t.Fatal(err)
	}
	other, next, _, err := newIdentity()
	if err != nil || other == token || verify(next) == nil {
		t.Fatal("identity reused")
	}
	if _, _, err := listenControl("0.0.0.0:19090", "", ""); err == nil {
		t.Fatal("non-loopback bind")
	}
}

func TestDelayedCleanupDoesNotStopReplacement(t *testing.T) {
	ctrl := NewControlServer("", "", t.TempDir(), nil)
	proc := &fakeProc{pid: 1, done: make(chan error)}
	ctrl.proc = proc
	ctrl.clashAPIAddr = "127.0.0.1:12345"
	r := httptest.NewRequest("POST", "/stop", nil)
	r.Header.Set("X-Wisp-Expected-Controller", "127.0.0.1:12346")
	ctrl.handleStop(httptest.NewRecorder(), r)
	if ctrl.proc != proc {
		t.Fatal("stopped a newer session")
	}
	r.Header.Set("X-Wisp-Expected-Controller", ctrl.clashAPIAddr)
	ctrl.handleStop(httptest.NewRecorder(), r)
	if ctrl.proc != nil {
		t.Fatal("missed matching session")
	}
}
