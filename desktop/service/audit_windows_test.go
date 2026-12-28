package main

import (
	"os"
	"path/filepath"
	"testing"

	"golang.org/x/sys/windows"
)

func TestRejectInsecureServiceDir(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "service")
	if err := os.Mkdir(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if checkPrivateDir(dir, true) == nil {
		t.Fatal("adopted untrusted directory")
	}
	if privateDir(t.TempDir(), true) == nil {
		t.Fatal("accepted unrelated directory")
	}
}

func TestPrivateServiceDir(t *testing.T) {
	if !windows.GetCurrentProcessToken().IsElevated() {
		t.Skip("needs elevated token to set Administrators owner")
	}
	dir := filepath.Join(t.TempDir(), "service")
	if err := checkPrivateDir(dir, true); err != nil {
		t.Fatal(err)
	}
	if err := checkPrivateDir(dir, false); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "fixture")
	if err := writeFileAtomic(path, []byte("fixture")); err != nil {
		t.Fatal(err)
	}
	sid := "S-1-5-21-1001-1002-1003-1004"
	if err := applyTokenACL(path, sid); err != nil {
		t.Fatal(err)
	}
	actual, err := windows.GetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		t.Fatal(err)
	}
	want, err := windows.SecurityDescriptorFromString("D:P(A;;FA;;;SY)(A;;FA;;;BA)(A;;FR;;;" + sid + ")")
	if err != nil {
		t.Fatal(err)
	}
	if !matchesProtectedACL(actual, want) {
		t.Fatalf("unexpected credential ACL: %s", actual.String())
	}
}

func TestBundledEnginePin(t *testing.T) {
	if verifiedEngine([]byte("sing-box version 1.14.10")) {
		t.Fatal("accepted version marker instead of digest")
	}
	if data, err := os.ReadFile("../bin/sing-box.exe"); err == nil && !verifiedEngine(data) {
		t.Fatal("engine does not match pin")
	}
}
