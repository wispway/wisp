# Wisp CONTRACT（接口与数据契约）

| 字段 | 值 |
| --- | --- |
| 文档版本 | 1.0（P0 冻结稿，待审计） |
| IR 版本 | `ir_version = 1` |
| 日期 | 2026-12-23 |

约定：JSON 字段全部 `snake_case`；未列出的字段读取时忽略（`ignoreUnknownKeys`）；时间戳为 UTC ISO-8601；"必须"=校验失败即拒绝，"应"=缺失时取默认值。

## 1. IR：`WispConfig`（ir_version = 1）

### 1.1 顶层

| 字段 | 类型 | 必须 | 说明 |
| --- | --- | --- | --- |
| `ir_version` | int | 是 | 固定为 `1`；更高版本拒绝（`E-IMPORT-002`） |
| `id` | string | 是 | Profile ID：`p_` + sha1(创建时间戳 + name) 前 8 位十六进制 |
| `name` | string | 是 | Profile 显示名，1–64 字符 |
| `updated_at` | string | 是 | 最近导入/更新时间 |
| `source` | object | 是 | `{ "kind": "clash"|"share_links"|"wisp", "url": string? }`；`url` 仅 Clash 订阅 URL，导出时可保留（界面打码） |
| `nodes` | array | 是 | 见 1.3，≥1 |
| `groups` | array | 是 | 见 1.4，≥1 |
| `rule_sets` | array | 否 | 见 1.5，默认 `[]` |
| `rules` | array | 是 | 见 1.6，≥1，最后一条必须为 `MATCH` |
| `dns` | object | 是 | 见 1.7 |

### 1.2 标识符规则（确定性、可复现）

- 节点 `id`：`n_` + `sha1(type + "|" + server + "|" + port + "|" + credential)` 前 8 位十六进制；`credential` 为 uuid / password / auth 字符串（shadowsocks 用 `method + ":" + password`）。同一次导入内重复则依次加 `-2`、`-3`。
- 策略组 `id`：`g_` + `sha1(name)` 前 8 位十六进制；重名依次加 `-2`。
- 规则集 `id`：`rs_` + `sha1(name)` 前 8 位十六进制；重名依次加 `-2`。
- 规则 `id`：`r_` + 3 位序号（`r_001` 起，按最终顺序编号）。
- 规则集条目内引用一律用 `id`，不使用 `name`。

### 1.3 `Node`

公共字段：`id`、`name`（默认 `server:port`）、`type`、`server`（域名或 IP）、`port`（1–65535）、`params`（对象，按类型）、`tls`（对象，可选）、`transport`（对象，可选）。

支持的 `type` 与 `params`：

| type | 必须 | 可选（`params` 内） |
| --- | --- | --- |
| `shadowsocks` | `method`、`password` | `plugin`、`plugin_opts` |
| `vmess` | `uuid` | `alter_id`(int，默认 0)、`security`(默认 `auto`) |
| `vless` | `uuid` | `flow`(如 `xtls-rprx-vision`) |
| `trojan` | `password` | — |
| `hysteria2` | `password` | `obfs`(`{type,password}`)、`up_mbps`、`down_mbps` |
| `tuic` | `uuid`、`password` | `congestion_control`、`udp_relay_mode` |

`transport`（仅 vmess/vless/trojan 使用，可选）：`{ "type": "tcp"|"ws"|"grpc"|"http", "path": string?, "host": string?, "service_name": string?, "headers": object? }`；`ws` 默认 `path="/"`；`http` 沿用 Clash 的 h2 语义。

`tls`：`{ "sni": string?, "insecure": bool(默认 false), "alpn": [string]?, "fingerprint": string?, "reality": { "public_key": string, "short_id": string }? }`；`reality` 仅 `vless` 允许，给了 `reality` 即视为启用 Reality。`hysteria2`/`tuic`/`vless`/`trojan` 缺省 `tls` 时按启用 TLS、`sni=server` 处理。

### 1.4 `Group`

| 字段 | 类型 | 必须 | 说明 |
| --- | --- | --- | --- |
| `id` / `name` | string | 是 | 见 1.2 |
| `type` | string | 是 | `select` 或 `url-test` |
| `members` | array<string> | 是 | 节点或策略组 `id`，≥1，保持顺序 |
| `url` | string | 否 | 仅 `url-test`；缺省取设置 `speedtest_url` |
| `interval_sec` | int | 否 | 仅 `url-test`，默认 300，范围 30–3600 |
| `tolerance_ms` | int | 否 | 仅 `url-test`，默认 50，范围 0–1000 |

### 1.5 `RuleSet`

| 字段 | 类型 | 必须 | 说明 |
| --- | --- | --- | --- |
| `id` / `name` | string | 是 | 见 1.2 |
| `behavior` | string | 是 | `domain` / `ipcidr` / `classical` |
| `format` | string | 是 | `yaml` 或 `text` |
| `url` | string | 是 | http(s) 地址 |

### 1.6 `Rule`

| 字段 | 类型 | 必须 | 说明 |
| --- | --- | --- | --- |
| `id` | string | 是 | 见 1.2 |
| `type` | string | 是 | `DOMAIN` / `DOMAIN_SUFFIX` / `DOMAIN_KEYWORD` / `IP_CIDR` / `IP_CIDR6` / `GEOIP` / `GEOSITE` / `RULE_SET` / `MATCH` |
| `value` | string | 条件 | 除 `MATCH` 外必须；`RULE_SET` 为规则集 `id`；`GEOIP`/`GEOSITE` 为小写 code（如 `cn`）；`IP_CIDR`/`IP_CIDR6` 为合法 CIDR |
| `target` | string | 是 | 策略组 `id` / 节点 `id` / `DIRECT` / `REJECT` |

### 1.7 `dns`

`{ "fake_ip": bool（默认 true）, "direct_dns": string（IP 字面量，默认 "223.5.5.5"）, "remote_doh": string（https URL，默认 "https://1.1.1.1/dns-query"） }`。运行期设置可覆盖（CONTRACT §7.2）。`geosite_split` 恒为启用（不设字段）：`geosite-cn` 可用时命中域名走 `direct_dns`，否则自动退回全部走 `remote_doh`。

### 1.8 校验规则（`Validator`，错误码 `E-VALIDATE-00x`）

| 编号 | 规则 | 错误码 |
| --- | --- | --- |
| VAL-01 | `ir_version == 1`；`id/name/updated_at/source` 合法 | E-VALIDATE-001 |
| VAL-02 | 节点：`id` 唯一、`type` 受支持、`server` 非空、`port` 合法、`params` 必填齐全、`tls.reality` 仅 vless | E-VALIDATE-002 |
| VAL-03 | 策略组：`id` 唯一、`type` 合法、`members` 均指向存在的节点或组、无环（DFS 检测）、参数范围合法 | E-VALIDATE-003 |
| VAL-04 | 规则：`type` 合法、`value` 齐全且格式正确、`RULE_SET` 引用的 `rule_set` 存在、`target` 指向存在的节点/组或 `DIRECT`/`REJECT` | E-VALIDATE-004 |
| VAL-05 | 规则：恰好一条 `MATCH` 且为最后一条（其后规则不可达） | E-VALIDATE-005 |
| VAL-06 | 规则集：`id` 唯一、`behavior`/`format` 受支持、`url` 为 http(s) | E-VALIDATE-006 |
| VAL-07 | `dns`：`direct_dns` 为合法 IP、`remote_doh` 为 https URL | E-VALIDATE-007 |

### 1.9 示例（合法完整 IR）

```json
{
  "ir_version": 1,
  "id": "p_3f6a9c21",
  "name": "示例订阅",
  "updated_at": "2026-12-23T12:00:00Z",
  "source": { "kind": "clash", "url": "https://example.com/sub?token=REDACTED" },
  "nodes": [
    {
      "id": "n_a1b2c3d4", "name": "香港 01", "type": "vless",
      "server": "hk01.example.com", "port": 443,
      "params": { "uuid": "11111111-2222-3333-4444-555555555555", "flow": "xtls-rprx-vision" },
      "tls": { "sni": "hk01.example.com", "insecure": false,
               "reality": { "public_key": "PUBKEY_BASE64URL", "short_id": "abcd" } },
      "transport": { "type": "tcp" }
    },
    {
      "id": "n_5e6f7a8b", "name": "日本 01", "type": "shadowsocks",
      "server": "jp01.example.com", "port": 8388,
      "params": { "method": "aes-256-gcm", "password": "ss-password-here" }
    }
  ],
  "groups": [
    { "id": "g_1111aaaa", "name": "节点选择", "type": "select",
      "members": ["n_a1b2c3d4", "n_5e6f7a8b", "g_2222bbbb"] },
    { "id": "g_2222bbbb", "name": "自动选择", "type": "url-test",
      "members": ["n_a1b2c3d4", "n_5e6f7a8b"],
      "url": "https://www.gstatic.com/generate_204", "interval_sec": 300, "tolerance_ms": 50 }
  ],
  "rule_sets": [
    { "id": "rs_9c8d7e6f", "name": "ads", "behavior": "domain", "format": "yaml",
      "url": "https://example.com/rules/ads.yaml" }
  ],
  "rules": [
    { "id": "r_001", "type": "DOMAIN_SUFFIX", "value": "local", "target": "DIRECT" },
    { "id": "r_002", "type": "IP_CIDR", "value": "192.168.0.0/16", "target": "DIRECT" },
    { "id": "r_003", "type": "RULE_SET", "value": "rs_9c8d7e6f", "target": "REJECT" },
    { "id": "r_004", "type": "GEOSITE", "value": "cn", "target": "DIRECT" },
    { "id": "r_005", "type": "GEOIP", "value": "cn", "target": "DIRECT" },
    { "id": "r_006", "type": "MATCH", "target": "g_1111aaaa" }
  ],
  "dns": { "fake_ip": true, "direct_dns": "223.5.5.5", "remote_doh": "https://1.1.1.1/dns-query" }
}
```

## 2. 导入报告 `ImportReport`

```json
{
  "ok": true,
  "profile_id": "p_3f6a9c21",
  "counts": { "nodes": 2, "groups": 2, "rules": 6, "rule_sets": 1 },
  "warnings": [
    { "code": "W-IMPORT-301", "message": "策略组「故障转移」类型 fallback 已降级为 select", "where": "proxy-groups[2]" },
    { "code": "W-IMPORT-210", "message": "规则 PROCESS-NAME,qq 不支持，已跳过", "where": "rules[4]" }
  ],
  "errors": []
}
```

失败：`{ "ok": false, "warnings": [], "errors": [ { "code": "E-IMPORT-002", "message": "..." } ] }`，不产生 Profile。`counts` 为落盘 IR 的实际数量。

## 3. 导入契约

### 3.1 Clash YAML → IR

**proxies[]**（`type` 映射见 §1.3；`name/server/port` 直取）：

| Clash 字段 | IR 落点 |
| --- | --- |
| `cipher`(ss) | `params.method`；`plugin` / `plugin-opts`（对象序列化为 `k=v;k=v`）→ `plugin` / `plugin_opts` |
| `alterId`、`cipher`(vmess) | `params.alter_id`、`params.security` |
| `flow` | `params.flow` |
| `tls`、`servername`/`sni`、`skip-cert-verify`、`alpn`、`client-fingerprint` | `tls.enabled` 隐含、`tls.sni`、`tls.insecure`、`tls.alpn`、`tls.fingerprint` |
| `reality-opts.public-key` / `.short-id` | `tls.reality.public_key` / `.short_id` |
| `network`、`ws-opts.path`、`ws-opts.headers.Host`、`grpc-opts.grpc-service-name`、`h2-opts.path/host` | `transport.type`（`ws`/`grpc`/`http`/`tcp`）、`transport.path`、`transport.host`、`transport.service_name` |
| `obfs`、`obfs-password` | `params.obfs.type`、`params.obfs.password`（hysteria2） |
| `up`、`down` | `params.up_mbps`、`params.down_mbps` |
| `congestion-controller`、`udp-relay-mode` | `params.congestion_control`、`params.udp_relay_mode`（tuic） |

- 不支持的 `type`（ssr、socks5、http、snell、wireguard、trojan-go 等）：跳过，`W-IMPORT-101`。
- 未映射字段：按节点汇总一条 `W-IMPORT-102`（含字段名列表）。
- 无有效节点 → `E-IMPORT-001`。

**proxy-groups[]**：`name`→组名；`type`：`select` 原样；`url-test` 原样（`url`、`interval`→`interval_sec`、`tolerance`→`tolerance_ms`）；`fallback` → `select`（`W-IMPORT-301`）；`load-balance` / `relay` / 其他 → `url-test`（`W-IMPORT-301`，`url` 缺省取 `speedtest_url`）。`members` 中 `DIRECT`/`REJECT` 丢弃（`W-IMPORT-303`）；指向不存在对象的成员跳过（`W-IMPORT-302`）；清理后为空的组移除（`W-IMPORT-304`）；最终无有效策略组 → `E-IMPORT-003`。

**rules[]**（`TYPE,VALUE,TARGET[,opts]`；引号按 Clash 规则解析；`no-resolve` 等 opts 忽略）：

| Clash TYPE | IR | 备注 |
| --- | --- | --- |
| `DOMAIN` / `DOMAIN-SUFFIX` / `DOMAIN-KEYWORD` | 同名类型 | value 小写化 |
| `IP-CIDR` / `IP-CIDR6` | 同名类型 | 保持原值 |
| `GEOIP` / `GEOSITE` | 同名类型 | value 小写化 code |
| `RULE-SET` | `RULE_SET` | value=对应规则集 `id`；provider 不存在 → 跳过 `W-IMPORT-211` |
| `MATCH` | `MATCH` | 其后规则忽略并 `W-IMPORT-212` |
| 其他（PROCESS-NAME、SRC-IP-CIDR、DST-PORT、DOMAIN-REGEX、URL-REGEX 等） | — | 跳过 `W-IMPORT-210` |

`target`：组/节点名 → 对应 `id`；`DIRECT`/`REJECT` 原样；找不到目标 → 跳过规则 `W-IMPORT-213`。源规则无 `MATCH` → 末尾补 `{type:"MATCH", target: 第一个策略组}` 并 `W-IMPORT-214`。

**rule-providers**（对象 `{name: {type, url, behavior, format?}}`）：`type=http` → IR `rule_sets[]`（`behavior` 原样，`format` 缺省 `yaml`，`url` 原样）；`type=file` 或其他 → 跳过 `W-IMPORT-502`。

**dns**：`enhanced-mode == "fake-ip"` → `dns.fake_ip = true`，否则 `false`；`nameserver` 中第一个非 https 地址取主机部分（去 `udp://`、去端口）为 `direct_dns`；`fallback` 中第一个 `https://` 为 `remote_doh`；缺省用 §1.7 默认值；其余未映射字段 `W-IMPORT-401`。顶层 `mixed-port`/`mode`/`rules` 之外字段（`dns.enable`、`hosts`、`tun`、`sniffer` 等）忽略并汇总 `W-IMPORT-401`。

### 3.2 分享链接 → IR

每行一个链接；取 `#` 后 URL 解码为 `name`，为空则 `server:port`。`server/port` 解析失败 → `W-IMPORT-112`；不认识的 scheme → `W-IMPORT-111`。

| scheme | 关键解析（→ IR） |
| --- | --- |
| `vmess://` | base64(JSON)：`add`→server，`port`，`id`→uuid，`aid`→alter_id，`scy`→security，`ps`→name，`tls=="tls"`→tls，`sni`→tls.sni，`net`+`host`/`path`/`path`→transport，`alpn` |
| `vless://` | `uuid@host:port?`：`flow`；`security`：`tls`→tls，`reality`→tls.reality(`pbk`→public_key、`sid`→short_id)，`sni`，`fp`→fingerprint，`alpn`；`type`+`path`/`host`/`serviceName`→transport |
| `trojan://` | `password@host:port?`：`sni`，`allowInsecure`/`insecure`，`alpn`，`fp`，`type`/`path`/`host`/`serviceName`→transport |
| `ss://` | SIP002：`base64(method:password)@host:port?plugin=...`，或旧式 `base64(method:password@host:port)`；`plugin` 拆出 `plugin` 与 `plugin_opts` |
| `hysteria2://`、`hy2://` | `auth@host:port?`：`sni`、`insecure`、`obfs`、`obfs-password`、`up`/`down`；端口跳跃（`mport`）忽略并 `W-IMPORT-113` |
| `tuic://` | `uuid:password@host:port?`：`congestion_control`、`udp_relay_mode`、`alpn`、`sni`、`allow_insecure` |

全部链接无效 → `E-IMPORT-001`。

### 3.3 Wisp JSON：`ir_version == 1` 直接经 `Validator`；`>1` → `E-IMPORT-002`；非法 JSON → `E-IMPORT-001`。

### 3.4 资源预下载（导入/更新期，见 ARCH §5.2）

- `rule_sets[].url`：OkHttp GET，超时 8 s，大小上限 5 MB；成功 → 转 sing-box 本地 `rule_set` 源文件缓存；失败 → `W-IMPORT-501`（不阻断）。
- `GEOIP`/`GEOSITE` 所需 `.srs`：按 code 去重下载（上限每文件 5 MB，总数 ≤ 20 个）；失败 → `W-IMPORT-501`（不阻断，编译时跳过该规则）。
- 原始订阅文本上限 10 MB；超限 → `E-SUB-003`。

## 4. 编译契约（IR → sing-box 运行时配置）

输入：`WispConfig`、`mode`（`rule`|`global`）、`dns`（设置覆盖后的有效值）、`speedtest_url`、`work_dir`。
输出：`config_json: string`、`rule_set_files: {相对路径 → 内容/字节}`、`CompileReport { warnings: [{code, message}] }`。相同输入必须产出**字节级相同**的 `config_json`（键序固定、按 IR 顺序输出）。

### 4.1 结构总览（字段名以锁定内核版本 schema 为准，见 D-05）

```
log            级别、时间戳
dns            见 4.4（语义要求，字段名按锁定版本）
inbounds[]     tun：tag="tun-in"，address=["172.19.0.1/30","fdfe:dcba:9876::1/126"]，
               auto_route=true，strict_route=true，stack="mixed"，mtu=1500
outbounds[]    每节点一个（tag=节点 id）；每策略组一个（tag=组 id）；"direct"
route          rules[]（按 IR 顺序）+ final
```

### 4.2 outbounds

- 节点：由 `type/params/tls/transport` 映射为对应 sing-box outbound，`tag = Node.id`。
- `select` 组：`{ "type":"selector","tag":Group.id,"outbounds":Group.members,"default":Group.members[0] }`。
- `url-test` 组：`{ "type":"urltest","tag":Group.id,"outbounds":Group.members,"url":有效url,"interval":"<interval_sec>s","tolerance":tolerance_ms }`。
- 内置：`{ "type":"direct","tag":"direct" }`。

### 4.3 route 规则映射

| IR | sing-box route rule |
| --- | --- |
| `DOMAIN` | `domain: [value]` |
| `DOMAIN_SUFFIX` | `domain_suffix: [value]` |
| `DOMAIN_KEYWORD` | `domain_keyword: [value]` |
| `IP_CIDR` / `IP_CIDR6` | `ip_cidr: [value]` |
| `GEOIP` | `rule_set: ["geoip-<code>"]` |
| `GEOSITE` | `rule_set: ["geosite-<code>"]` |
| `RULE_SET` | `rule_set: ["rs_xxx"]` |
| `MATCH` | 不入数组；`route.final = target` |

目标映射：组 → `outbound: "<g_id>"`；节点 → `outbound: "<n_id>"`；`DIRECT` → `outbound: "direct"`；`REJECT` → 按锁定内核版本输出拒绝动作（旧版 `outbound:"block"` / 新版 `action:"reject"`），IR 语义不变。

**模式**：`rule` → 上述全部规则；`global` → `route.rules = []`，`route.final = MATCH.target`。
**缺失资源降级**：若某规则引用的 `rule_set` 资源未缓存，该规则从 `rules` 中移除并在 `CompileReport.warnings` 记 `W-COMPILE-001`。

### 4.4 DNS（语义要求）

1. 直连 DNS 服务器：使用有效 `direct_dns`，经 `direct` 出站；tag `dns-direct`。
2. 远程 DoH 服务器：使用有效 `remote_doh`，出站（detour）为 `MATCH.target` 组；tag `dns-remote`。
3. DNS 规则：`geosite-cn` 资源可用 → 命中查询路由到 `dns-direct`；默认路由到 `dns-remote`。`geosite-cn` 不可用 → 不生成该条，全部走 `dns-remote`，`CompileReport` 记 `W-COMPILE-002`。
4. `fake_ip=true`：A/AAAA 查询由 fake-ip 机制返回 `198.18.0.0/15` 假地址（内核 fakeip 服务器 + tun 配合）；`fake_ip=false`：不启用 fake-ip，返回真实解析。
5. 不要求 IPv6 特殊优化；`inet6_range` 不分配（只 `A` 使用 fake-ip）。

### 4.5 rule_set 落盘

| 来源 | 落盘路径 | sing-box 引用 |
| --- | --- | --- |
| `GEOIP`/`GEOSITE` `.srs` | `work/rule_sets/geoip-<code>.srs` / `geosite-<code>.srs`（二进制，从缓存复制） | `type:"local", format:"binary", path:"rule_sets/..."` |
| `RULE_SET` provider | `work/rule_sets/rs_xxx.json`（由缓存 YAML/TEXT 编译为 sing-box source 格式） | `type:"local", format:"source", path:"rule_sets/..."` |

## 5. CoreBridge 契约（`:app/corebridge`，`libbox` 只在实现内出现）

### 5.1 接口（Kotlin 示意）

```kotlin
interface CoreBridge {
    val state: StateFlow<CoreState>
    val traffic: StateFlow<TrafficSnapshot>
    val connections: StateFlow<List<ConnectionInfo>>
    val logs: SharedFlow<LogEntry>
    suspend fun start(configJson: String, workDir: String): Result<Unit>   // 失败映射 E-CORE-001/002/003/005
    suspend fun stop()
    suspend fun urlTest(tag: String, url: String, timeoutMs: Long = 5000): Int?  // ms；失败/超时返回 null
    fun closeConnection(id: String)
}

sealed interface CoreState {
    data object Disconnected : CoreState
    data object Connecting : CoreState                      // start 已发起，TUN/内核未就绪
    data class Connected(val sinceEpochMs: Long) : CoreState
    data object Stopping : CoreState
    data class Error(val code: String, val message: String) : CoreState
}

data class TrafficSnapshot(val upBytes: Long, val downBytes: Long, val upBps: Long, val downBps: Long, val activeConnections: Int)
data class ConnectionInfo(
    val id: String,            // 内核连接 id
    val host: String,          // 域名或 ip:port
    val outboundTag: String,   // 最终节点标签（或 "direct"）
    val chain: List<String>,   // 例如 ["g_xxx", "n_xxx"]
    val uploadBytes: Long, val downloadBytes: Long,
    val startedAtMs: Long
)
data class LogEntry(val timeMs: Long, val level: String, val message: String)
```

`PlatformHost`（由 `WispVpnService` 实现并注入）：建立 TUN 并返回 fd（含地址/路由/MTU/分应用名单）、`protect(fd)`、读取当前网络（Wi-Fi/蜂窝/无）与可用性；Wisp 自身以 `addDisallowedApplication` 永远排除。

### 5.2 约束

- 连接列表上限 200（超出丢弃最旧）；日志缓冲 2000 行；`urlTest` 并发上限 4。
- `CoreBridge` 不得在 `state` 之外抛异常；所有失败转换为 `Error(code, message)` 或 `Result.failure`。
- `logs` 不写入订阅 URL；`start` 前由调用方保证 `config_json` 已通过编译且工作目录已写入。

### 5.3 附录 A：libbox 映射表（**P1 第 1 天回填，回填前禁止在 `CoreBridge` 以外调用任何 libbox 符号**）

| 能力 | libbox 提供者（锁定版本后填写） |
| --- | --- |
| 配置加载与服务启动/停止 | 待回填 |
| TUN 回调与 fd 交付（PlatformInterface） | 待回填 |
| 出站 socket protect / 网络检测 | 待回填 |
| 连接事件流与关闭单连接 | 待回填 |
| 流量统计 | 待回填 |
| 日志输出 | 待回填 |
| URL 测速 | 待回填 |

## 6. 状态机

| 当前状态 | 触发事件 | 下一状态 | 副作用 |
| --- | --- | --- | --- |
| 未连接 | 用户连接 / 磁贴 / 开机自连 | 连接中 | 起前台服务；`Compiler`；`VpnService.Builder` 建 TUN；`CoreBridge.start` |
| 连接中 | 内核与 TUN 就绪 | 已连接 | 通知切"已连接"；开始流量/连接采集 |
| 连接中 | 启动失败 / 15 s 超时 | 错误 | 停内核、关 TUN、错误码上屏（E-CORE-*） |
| 连接中 | 用户取消/断开 | 断开中 | 停内核、撤通知 |
| 已连接 | 用户断开 / 磁贴 / 切直连模式 | 断开中 | 停内核、关 TUN、撤前台通知 |
| 已连接 | 系统 `onRevoke`（用户或系统撤销 VPN） | 未连接 | 停内核、清状态，无需报错 |
| 已连接 | 当前 Profile 切换（FR-02） | 断开中 → 连接中 | 重新编译并重连（保持"已连接"意图） |
| 断开中 | 清理完成 | 未连接 | 清运行态（保留 Profile/设置/日志缓冲） |
| 错误 | 用户点重试 / 断开 | 连接中 / 未连接 | 先清理再执行 |
| 任意 | 应用进程被杀 | （进程外）未连接 | 下次启动按未连接展示；VPN 由系统回收 |

## 7. 持久化契约

### 7.1 文件布局（`filesDir` 下）

```
profiles/index.json          { "ir_version":1, "current_profile_id": string, "profiles":[ {id,name,updated_at,source_kind,counts} ] }
profiles/<profile_id>.json   WispConfig（§1 全量）
rule_cache/<sha1(url)>.<ext> 下载缓存（srs/json/yaml/text）
work/config.json             最近一次编译产物（仅运行期）
work/rule_sets/*             最近一次编译复制/生成的 rule_set 文件
exports/ir-<epoch>.json      用户导出的 IR
exports/log-<epoch>.txt      用户导出的日志
```

- 写文件采用"写临时文件 → 原子重命名"；`index.json` 与 Profile 文件不一致时以 `index.json` 为准并忽略孤儿文件。
- 缓存清理：`exports/` 超过 10 个时删最旧；`rule_cache/` 不自动清理（体积上限由下载限制保证）。

### 7.2 设置项（DataStore Preferences）

| key | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `mode` | string | `rule` | `rule` / `global` / `direct` |
| `per_app_mode` | string | `all` | `all` / `allow` / `disallow` |
| `allow_packages`、`disallow_packages` | string set | 空 | 包名列表（FR-08） |
| `dns_direct`、`dns_remote` | string? | null | null=使用当前 Profile `dns` 对应值；非空覆盖 |
| `fake_ip_override` | bool? | null | null=使用 Profile `dns.fake_ip`；非空覆盖 |
| `boot_connect` | bool | false | 开机自动连接 |
| `auto_reconnect` | bool | true | 直连/切模式后是否自动重连（FR-05） |
| `speedtest_url` | string | `https://www.gstatic.com/generate_204` | 测速与 `url-test` 缺省 url |
| `log_level` | string | `info` | `info` / `warn` / `error` |

生效时机：`mode`、`per_app_mode`、`allow/disallow`、`dns_*`、`fake_ip_override`、`log_level` 在**下次连接/重连**生效（设置页提示）；`auto_reconnect`、`boot_connect`、`speedtest_url` 立即生效（`speedtest_url` 对已存在组需重新编译，随下次连接）。

## 8. 错误码与警告码

| 码 | 含义 |
| --- | --- |
| `W-IMPORT-101` | 不支持的节点类型，已跳过 |
| `W-IMPORT-102` | 节点存在未映射字段 |
| `W-IMPORT-111` | 无法识别的分享链接，已跳过 |
| `W-IMPORT-112` | 分享链接解析失败，已跳过 |
| `W-IMPORT-113` | 分享链接含不支持选项（如端口跳跃），已忽略该选项 |
| `W-IMPORT-210` | 不支持的规则类型，已跳过 |
| `W-IMPORT-211` | RULE-SET 引用不存在的 provider，已跳过 |
| `W-IMPORT-212` | MATCH 之后的规则被忽略 |
| `W-IMPORT-213` | 规则目标不存在，已跳过 |
| `W-IMPORT-214` | 源规则无 MATCH，已补默认 MATCH |
| `W-IMPORT-301` | 策略组类型被降级 |
| `W-IMPORT-302` | 策略组成员不存在，已跳过 |
| `W-IMPORT-303` | 策略组成员含 DIRECT/REJECT，已忽略 |
| `W-IMPORT-304` | 空策略组已移除 |
| `W-IMPORT-401` | DNS/顶层存在未映射字段 |
| `W-IMPORT-501` | 规则资源下载失败，相关规则将被跳过 |
| `W-IMPORT-502` | 不支持的 rule-provider 类型，已跳过 |
| `W-COMPILE-001` | 规则集资源缺失，规则已跳过 |
| `W-COMPILE-002` | geosite-cn 缺失，DNS 分流退回全量远程 |
| `E-IMPORT-001` | 输入无法解析或没有有效内容 |
| `E-IMPORT-002` | IR 版本不支持 |
| `E-IMPORT-003` | 无有效策略组 |
| `E-IMPORT-004` | 订阅下载失败且无可用本地内容 |
| `E-VALIDATE-001…007` | 对应 VAL-01…07 |
| `E-CORE-001` | 内核启动失败 |
| `E-CORE-002` | 配置被内核拒绝 |
| `E-CORE-003` | TUN 建立失败 |
| `E-CORE-004` | 测速不可用 |
| `E-CORE-005` | 启动超时（15 s） |
| `E-SUB-001` | 订阅/资源下载超时 |
| `E-SUB-002` | 订阅/资源 HTTP 非 2xx |
| `E-SUB-003` | 订阅内容超过 10 MB |
| `E-SUB-004` | 订阅内容为空 |

## 9. 变更控制

- 新增**可选**字段不升 `ir_version`；删除字段、改变字段语义或必填性 → `ir_version` + 1，并同步 `PRD/ARCH/CONTRACT/DECISIONS`。
- `VALIDATE`/导入/编译必须有 golden 夹具（`core/src/test/resources/golden/`）：至少覆盖 §1.9 示例、一份 Clash YAML、一组分享链接、期望编译输出（JSON 结构比较，字段顺序无关部分按规范化比较）。
- 契约测试清单：`CT-01` IR 样例通过校验；`CT-02` 同一输入多次编译字节一致；`CT-03` 缺失 rule_set 触发 `W-COMPILE-001` 并跳过规则；`CT-04` global 模式 `route.rules == []` 且 final 为 MATCH 目标；`CT-05` 导入报告包含预期警告码集合；`CT-06` 未知 `ir_version` 返回 `E-IMPORT-002`；`CT-07` 循环引用组触发 `E-VALIDATE-003`；`CT-08` 无 MATCH 自动补全并告警。
