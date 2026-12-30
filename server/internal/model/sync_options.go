package model

import (
	"encoding/json"
	"net/netip"
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

// Keep in step with LocalNetworkOptions.host, NetUtil.parseHttps/parseTlsDns
// and SyncRuleSetDef.isValid. A bad record makes the entire snapshot unreadable.
var dnsLabel = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`)
var ruleSetID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// Mirrors :core NodeFavoriteKey.isValid (including literal IPv6 addresses).
var favoriteKey = regexp.MustCompile(`^[a-z0-9_-]+\|[\p{L}\p{Nd}._:%-]+\|([1-9][0-9]{0,4})$`)

func validFavoriteKey(key string) bool {
	match := favoriteKey.FindStringSubmatch(key)
	if match == nil {
		return false
	}
	port, _ := strconv.Atoi(match[1])
	return port <= 65535
}

func validMappingName(name string) bool {
	name = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(name)), ".")
	if len(name) > 253 {
		return false
	}
	if addr, err := netip.ParseAddr(name); err == nil && addr.Is4() {
		return false
	}
	for _, label := range strings.Split(name, ".") {
		if !dnsLabel.MatchString(label) {
			return false
		}
	}
	return true
}

func validSyncEndpoint(raw string, dns bool) bool {
	if dns {
		if addr, err := netip.ParseAddr(raw); err == nil && addr.Is4() {
			return true
		}
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Hostname() == "" || strings.HasSuffix(u.Host, ":") || strings.ContainsAny(raw, "?# \\<>\"{}|^`") {
		return false
	}
	if u.Scheme != "https" && !(dns && u.Scheme == "tls" && u.Path == "") {
		return false
	}
	if p := u.Port(); p != "" {
		n, err := strconv.Atoi(p)
		if err != nil || n < 1 || n > 65535 {
			return false
		}
	}
	host := u.Hostname()
	if addr, err := netip.ParseAddr(host); err == nil {
		return addr.Is4() || (addr.Is6() && !addr.Is4In6() && addr.Zone() == "")
	}
	return validMappingName(host) && strings.TrimSpace(host) == host
}

func validRuleSet(rec syncRecordEnvelope, obj map[string]json.RawMessage) bool {
	var def struct {
		Name, URL, Format, Behavior, Target string
		Enabled, AutoUpdate                 bool
	}
	def.Format = "srs"
	def.Target = "PROXY"
	for _, key := range []string{"format", "target", "behavior", "enabled", "autoUpdate"} {
		if string(obj[key]) == "null" {
			return false
		}
	}
	if json.Unmarshal(rec.Value, &def) != nil || strings.TrimSpace(def.Name) == "" || !ruleSetID.MatchString(rec.ID) || !validSyncEndpoint(strings.TrimSpace(def.URL), false) {
		return false
	}
	switch def.Format {
	case "srs":
	case "text", "yaml":
		if def.Behavior != "domain" && def.Behavior != "ipcidr" && def.Behavior != "classical" {
			return false
		}
	default:
		return false
	}
	switch def.Target {
	case "DIRECT", "REJECT", "PROXY":
		return true
	}
	for _, prefix := range []string{"cg_", "pc_", "GROUP:cg_", "CHAIN:pc_"} {
		if strings.HasPrefix(def.Target, prefix) {
			return true
		}
	}
	return false
}
