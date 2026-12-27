package model

import (
	"encoding/json"
	"testing"
)

func TestSyncPayloadWireTypes(t *testing.T) {
	for _, raw := range []string{
		`null`,
		`{"schemaVersion":null}`,
		`{"scenes":null}`,
		`{"globalRules":[{"id":"r","deleted":true}]}`,
		`{"androidAppPolicies":[{"id":"app","updatedAtMs":1,"value":{}}]}`,
		`{"adSettings":{"id":"ads","updatedAtMs":1,"value":false}}`,
		`{"scenes":[{"id":"s","updatedAtMs":1,"value":{"id":"s"}}]}`,
		`{"globalRules":[{"id":"r","updatedAtMs":1,"value":{"id":"r","type":"DOMAIN","value":"example.test","action":"PROXY"}}]}`,
	} {
		if _, _, err := ValidateSyncPayload(json.RawMessage(raw)); err == nil {
			t.Errorf("accepted %s", raw)
		}
	}
	for _, raw := range []string{
		`{}`,
		`{"schemaVersion":1,"globalRules":[{"id":"r","updatedAtMs":0,"deleted":true}]}`,
		`{"schemaVersion":2,"adSettings":null,"windowsAppPolicies":[{"id":"a","updatedAtMs":1,"value":"DIRECT"}]}`,
	} {
		if _, _, err := ValidateSyncPayload(json.RawMessage(raw)); err != nil {
			t.Errorf("rejected %s: %v", raw, err)
		}
	}
}

func TestVaultDefaultsAndBounds(t *testing.T) {
	const fields = `"saltB64":"AA==","ivB64":"AA==","ciphertextB64":"AA=="}`
	if err := ValidateEncryptedVault(json.RawMessage(`{` + fields)); err != nil {
		t.Fatal(err)
	}
	for _, header := range []string{`"iterations":0`, `"iterations":1000001`, `"version":0`, `"kdf":null`, `"algorithm":"unknown"`} {
		if err := ValidateEncryptedVault(json.RawMessage(`{` + header + `,` + fields)); err == nil {
			t.Errorf("accepted %s", header)
		}
	}
}
