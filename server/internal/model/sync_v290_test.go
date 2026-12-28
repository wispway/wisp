package model

import (
	"encoding/json"
	"testing"
)

func TestValidateSyncPayloadAcceptsV290RuleSetsAndDnsMappings(t *testing.T) {
	raw := json.RawMessage(`{
		"schemaVersion": 2,
		"revision": 3,
		"updatedAtMs": 1700000000000,
		"customRuleSets": [{
			"id": "rs_1",
			"updatedAtMs": 1700000000000,
			"originDeviceId": "win_1",
			"deleted": false,
			"value": {
				"id": "rs_1",
				"name": "AI Rules",
				"url": "https://example.com/ai.srs",
				"format": "srs",
				"target": "PROXY"
			}
		}],
		"dnsMappings": [{
			"id": "corp.local",
			"updatedAtMs": 1700000000000,
			"originDeviceId": "win_1",
			"deleted": false,
			"value": "10.0.0.53"
		}]
	}`)
	sv, rev, err := ValidateSyncPayload(raw)
	if err != nil {
		t.Fatalf("expected valid payload, got error: %v", err)
	}
	if sv != 2 || rev != 3 {
		t.Fatalf("unexpected header sv=%d rev=%d", sv, rev)
	}
}

func TestValidateSyncPayloadRejectsMalformedRuleSetOrDnsMapping(t *testing.T) {
	badRuleSet := json.RawMessage(`{
		"schemaVersion": 2,
		"revision": 1,
		"customRuleSets": [{
			"id": "rs_1",
			"updatedAtMs": 1,
			"value": {"id": "rs_other", "name": "x", "url": "https://a/b", "format": "srs", "target": "PROXY"}
		}]
	}`)
	if _, _, err := ValidateSyncPayload(badRuleSet); err == nil {
		t.Fatal("expected mismatched ruleset id to fail")
	}

	badDns := json.RawMessage(`{
		"schemaVersion": 2,
		"revision": 1,
		"dnsMappings": [{
			"id": "corp.local",
			"updatedAtMs": 1,
			"value": 12345
		}]
	}`)
	if _, _, err := ValidateSyncPayload(badDns); err == nil {
		t.Fatal("expected non-string dns mapping to fail")
	}
}

func TestSyncOptionsMatchClient(t *testing.T) {
	for _, tt := range []struct {
		record string
		valid  bool
	}{
		{`"dnsMappings":[{"id":"corp.local","updatedAtMs":1,"value":"tls://dns.example:853"}]`, true},
		{`"dnsMappings":[{"id":"corp.local","updatedAtMs":1,"value":"https://[::1]/dns-query"}]`, true},
		{`"dnsMappings":[{"id":"corp.local","updatedAtMs":1,"value":"invalid"}]`, false},
		{`"dnsMappings":[{"id":"10.1.1.1","updatedAtMs":1,"deleted":true}]`, false},
		{`"dnsMappings":[{"id":"corp.local","updatedAtMs":1,"value":"tls://host/path"}]`, false},
		{`"customRuleSets":[{"id":"a","updatedAtMs":1,"value":{"id":"a","name":"name","url":"https://example.test/test.srs"}}]`, true},
		{`"customRuleSets":[{"id":"a","updatedAtMs":1,"value":{"id":"a","name":"name","url":"http://example.test/test.srs","format":"srs","target":"DIRECT"}}]`, false},
		{`"customRuleSets":[{"id":"a","updatedAtMs":1,"value":{"id":"a","name":"name","url":"https://example.test/test.txt","format":"text","target":"DIRECT"}}]`, false},
		{`"customRuleSets":[{"id":"a","updatedAtMs":1,"value":{"id":"a","name":"name","url":"https://example.test/test.srs","format":"srs","target":"NODE:n_local"}}]`, false},
	} {
		if _, _, err := ValidateSyncPayload([]byte(`{` + tt.record + `}`)); (err == nil) != tt.valid {
			t.Errorf("%s: %v", tt.record, err)
		}
	}
}
