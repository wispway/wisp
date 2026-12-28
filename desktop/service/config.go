package main

import (
	"errors"
	"fmt"
	"strings"
)

// The privileged service accepts the desktop compiler's subset, not arbitrary
// sing-box options (e.g. log files, caches, local certificates or extra APIs).
func validateCompiledConfig(root map[string]any, req *StartRequest) error {
	for k := range root {
		switch k {
		case "log", "experimental", "dns", "inbounds", "endpoints", "outbounds", "route":
		default:
			return errors.New("unsupported config section")
		}
	}
	exp, _ := root["experimental"].(map[string]any)
	clash, _ := exp["clash_api"].(map[string]any)
	secret, _ := clash["secret"].(string)
	if len(exp) != 1 || len(clash) != 2 || clash["external_controller"] != req.ClashAPIAddr || len(strings.TrimSpace(secret)) < 32 {
		return errors.New("expected only authenticated loopback clash_api matching clashApiAddr")
	}
	return validateOptions(root, "", req.RuleSetFiles, 0)
}

// Static option names only. Data maps are terminal and may not contain options.
var compilerKeys = func() map[string]bool {
	keys := make(map[string]bool)
	for _, k := range strings.Fields(`log level timestamp experimental clash_api external_controller secret
 dns inbounds endpoints outbounds route type tag address mtu stack auto_route strict_route listen listen_port
 rules rule_set final auto_detect_interface find_process default_domain_resolver format mode invert action outbound
 inbound source_ip_cidr protocol process_name port port_range domain domain_suffix domain_keyword ip_cidr network
 private_key detour domain_resolver peers public_key pre_shared_key allowed_ips reserved server server_port server_ports
 hop_interval method password plugin plugin_opts uuid alter_id security flow obfs up_mbps down_mbps congestion_control
 udp_relay_mode idle_session_check_interval idle_session_timeout min_idle_session version username tls enabled server_name
 insecure alpn utls fingerprint reality short_id transport path headers service_name host default url interval tolerance
 servers predefined inet4_range inet6_range query_type strategy reverse_mapping`) {
		keys[k] = true
	}
	return keys
}()

func validateOptions(value any, parent string, files map[string]string, depth int) error {
	if depth > 64 {
		return errors.New("config too deep")
	}
	switch v := value.(type) {
	case []any:
		for _, item := range v {
			if err := validateOptions(item, parent, files, depth+1); err != nil {
				return err
			}
		}
	case map[string]any:
		for k, child := range v {
			if parent == "headers" || parent == "predefined" {
				if _, ok := child.(string); ok {
					continue
				}
				items, ok := child.([]any)
				if !ok {
					return errors.New("invalid string map")
				}
				for _, item := range items {
					if _, ok := item.(string); !ok {
						return errors.New("invalid string list")
					}
				}
				continue
			}
			if !compilerKeys[k] {
				return fmt.Errorf("unsupported option under %s", parent)
			}
			switch k {
			case "path":
				path, ok := child.(string)
				if !ok {
					return errors.New("invalid path")
				}
				switch parent {
				case "rule_set":
					if _, ok := files[path]; !ok || v["type"] != "local" {
						return errors.New("rule set must reference an uploaded file")
					}
				case "transport":
				case "servers":
					if v["type"] != "https" {
						return errors.New("unexpected DNS file path")
					}
				default:
					return errors.New("unexpected file path")
				}
			case "plugin":
				if child != "obfs-local" && child != "v2ray-plugin" {
					return errors.New("unsupported plugin")
				}
			case "type":
				if !allowedType(parent, child) {
					return errors.New("unsupported config type")
				}
			}
			if err := validateOptions(child, k, files, depth+1); err != nil {
				return err
			}
		}
	}
	return nil
}

func allowedType(parent string, value any) bool {
	switch parent {
	case "inbounds":
		return value == "tun" || value == "mixed"
	case "outbounds":
		switch value {
		case "direct", "selector", "urltest", "shadowsocks", "vmess", "vless", "trojan", "hysteria2", "tuic", "anytls", "socks", "http":
			return true
		}
	case "endpoints":
		return value == "wireguard"
	case "rule_set":
		return value == "local"
	case "servers":
		return value == "udp" || value == "tls" || value == "https" || value == "hosts" || value == "fakeip"
	case "rules":
		return value == "logical"
	case "obfs", "transport":
		return true
	}
	return false
}
