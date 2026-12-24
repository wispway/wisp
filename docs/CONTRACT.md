# Wisp 数据与运行契约 · v0.1.0

规格 1.1，首次发布前的 IR v1。按章节读取：§1 模型，§2 体检，§3 输入，§4 编译，§5 内核，§6 运行，§7 存储，§8 诊断，§9 回归。下文规定应用语义，不把内部字段直接当作 libbox 签名或 sing-box 配置字段。

## 1. `WispConfig` 模型和校验

### 1.1 顶层与标识

JSON 用 `snake_case`，时间用 UTC ISO-8601。显示名供人阅读，所有引用都用 ID。未知可选字段忽略；不能理解的影响连接语义的字段按 §3 处理。

| 字段 | 必须满足 |
| --- | --- |
| `ir_version` | 整数 `1`；其他版本拒绝，不猜测结构 |
| `id`, `name`, `updated_at` | 本地生成唯一 `p_` ID；配置名 1～64 字符；最近一次成功导入/更新时间 |
| `source` | `kind` 为 `clash`、`share_links` 或 `wisp`；`url` 可空，仅用于重新拉取 |
| `nodes`, `groups` | 均非空；外部输入先补齐再校验 |
| `default_proxy` | 指向一个 `select` 组，沿所有成员路径最终只能到代理节点 |
| `rules`, `rule_sets` | 规则非空，唯一且末尾为 MATCH；规则集默认 `[]` |
| `dns` | `fake_ip` 默认 true、`direct_dns` 默认 `223.5.5.5`（IP）、`remote_doh` 默认 `https://1.1.1.1/dns-query`（HTTPS URL） |

节点 `n_`、组 `g_`、规则集 `rs_` 的 ID 由稳定身份确定，建议取规范化身份摘要的前 16 位十六进制；节点使用协议、服务器、端口、认证和传输特征，不依赖展示名、排序或延迟；组和规则集按来源名。冲突按输入顺序加后缀并告警，同名引用无法区分时取首个并说明。规则按最终顺序 `r_001` 起编号。保留 `g_default`、`g_auto` 给自动生成的组。外来 ID 只作逻辑引用，不作任意文件路径。

### 1.2 节点

公共字段：`id`、`name`（缺省 `server:port`）、`type`、`server`（域名或 IP）、`port`（1～65535）、`params`、可选 `tls` 和 `transport`。

| `type` | `params` 必须 | `params` 可选 |
| --- | --- | --- |
| `shadowsocks` | `method`, `password` | `plugin`, `plugin_opts` |
| `vmess` | `uuid` | `alter_id` 默认 0，`security` 默认 `auto` |
| `vless` | `uuid` | `flow` |
| `trojan` | `password` | — |
| `hysteria2` | `password` | `obfs`（`type`, `password`）、`up_mbps`, `down_mbps` |
| `tuic` | `uuid`, `password` | `congestion_control`, `udp_relay_mode` |

- `tls`：显式 `enabled`，以及 `sni`、`insecure`（默认 false）、`alpn` 数组、`fingerprint`、`reality`（`public_key`, `short_id`）。VMess/VLESS 没有 TLS 声明时不强开；Reality 只用于 VLESS 且启用 TLS；Trojan/Hysteria2/TUIC 默认启用 TLS。保留显式 SNI，不用忽略证书错误来修复转换失败。
- `transport`：VMess/VLESS/Trojan 的 `type` 为 `tcp`、`ws`、`grpc` 或 `http`，按需携带 `path`、`host`、`headers`、`service_name`。原生 TCP 不生成虚构的传输层；WS 默认路径 `/`。不能支持的关键组合跳过该节点，不能改成裸 TCP。

### 1.3 组、规则和规则集

- **组**：`id,name,type,members`。`select` 支持节点、组和显式 `DIRECT`，默认代理组及其子树除外；`url-test` 只纳入纯代理成员，可配 `url`（缺省取设置）、`interval_sec`（30～3600，默认 300）、`tolerance_ms`（0～1000，默认 50）。成员有序、非空，所有引用存在且无环。
- **规则**：`id,type,value,target`。类型见 §4.3；仅 MATCH 不需要 `value`；IP 类规则可带 `no_resolve`（默认 false），为 true 时不为该条额外发起解析。目标是已有组或节点 ID、`DIRECT`、`REJECT`。RULE_SET 的值是规则集 ID，GEO 代码小写，CIDR 与地址族匹配。
- **规则集**：`id,name,behavior,format,url`。支持 `domain/ipcidr/classical`、`yaml/text`、HTTP(S)。GEO 二进制资源由规则代码派生，不混入导入的 provider 数量。
- **校验**：`E-VALIDATE-001` 顶层，`002` 节点，`003` 组引用/环/默认代理，`004` 规则，`005` MATCH，`006` 规则集，`007` DNS。每类 ID 唯一。归一化后仍有结构错误则拒绝本次候选，不覆盖旧版。

### 1.4 最小可校验样例（非真实节点）

```json
{
  "ir_version": 1, "id": "p_demo", "name": "单节点", "updated_at": "2026-12-23T00:00:00Z",
  "source": {"kind":"share_links"},
  "nodes": [{"id":"n_demo","name":"示例","type":"shadowsocks","server":"node.example.com","port":8388,
             "params":{"method":"aes-256-gcm","password":"example-only"}}],
  "groups": [{"id":"g_default","name":"节点选择","type":"select","members":["n_demo"]}],
  "default_proxy": "g_default", "rule_sets": [],
  "rules": [{"id":"r_001","type":"MATCH","target":"g_default"}],
  "dns": {"fake_ip":true,"direct_dns":"223.5.5.5","remote_doh":"https://1.1.1.1/dns-query"}
}
```

## 2. 导入报告

`ImportReport` 包含 `ok`、成功时的 `profile_id` 和 `counts{nodes,groups,rules,rule_sets}`，以及 `warnings[]`、`errors[]`。数量按最终保存的 IR 计算，明确标注自动补齐的组和规则。每条诊断有 `code`、`where`（如 `proxies[3]`）、简短原因和处理结果（降级、跳过、复用缓存等）。不得带原始链接或凭据。失败不生成新配置，不把旧配置计作本次成功。

## 3. 导入与更新

### 3.1 Clash YAML

只解析数据，原始订阅上限 10 MB。先识别节点来源、组和规则，再拉取引用的资源。`proxies[]` 直取名称、地址、端口与认证字段；`ss` 归一化为 `shadowsocks`。常用映射：

| Clash | IR |
| --- | --- |
| SS `cipher`, `plugin`, `plugin-opts` | `method`, `plugin`, 按插件格式转换的 `plugin_opts` |
| VMess `alterId`, `cipher`；VLESS `flow` | `alter_id`, `security`, `flow` |
| `tls`, `servername`/`sni`, `skip-cert-verify`, `alpn`, `client-fingerprint` | `tls.enabled`, `sni`, `insecure`, `alpn`, `fingerprint` |
| `reality-opts.public-key/short-id` | `tls.reality.public_key/short_id`，保留 short-id 的前导零 |
| `network`, `ws-opts`, `grpc-opts`, `h2-opts` | `transport.type`、路径、Host 和必要请求头、服务名；h2 按兼容 HTTP 传输转换 |
| Hysteria2 `obfs`, `obfs-password`, `up`, `down` | `obfs.type/password`, `up_mbps`, `down_mbps` |
| TUIC `congestion-controller`, `udp-relay-mode` | `congestion_control`, `udp_relay_mode` |

- **节点源**：支持内联节点，以及 `proxy-groups[].use` 引用的 HTTP(S) `proxy-providers` 中的 `proxies` YAML，复用同一节点解析器。不递归加载订阅。无法展开的来源单独告警，不丢掉其他有效节点。
- **组**：读 `proxy-groups[].proxies` 和 `use` 展开的成员，按名字解析为 ID。`select`、`url-test` 原样，`interval` 按秒、`tolerance` 按毫秒。`fallback` 降为手选，`load-balance` 降为自动优选；不把 `relay` 冒充等效链路。无法表达的组和成员（如组内 `REJECT`）跳过并告警，不影响规则目标中的拒绝动作。清除无效引用与空组直到稳定，再检查环。
- **规则**：`TYPE,VALUE,TARGET[,opts]` 或 `MATCH,TARGET`。类型转大写并把连字符转下划线，域名小写。保留 `no-resolve` 的“不为此条额外解析”语义；无法表达的选项提示差异。未知类型、缺失目标或 provider 的单条规则跳过，首条 MATCH 后的项告警忽略。最终缺 MATCH 按 §3.3 补齐。
- **规则源**：`rule-providers` 的 HTTP(S) 项按 §1.3 映射，`format` 缺省 `yaml`，不支持的格式或本地路径逐项提示。两类 provider 的用途不同，不能把外部节点源当规则集。
- **DNS**：无声明使用 §1.1；显式 `fake-ip` 开、`redir-host` 关。取能表达的首个普通 UDP DNS IP 和首个 HTTPS fallback，不能无损转换的设置告警并保留默认值。设置覆盖优先于配置，不把“缺省”当作关闭。

### 3.2 分享链接

去掉开头的 BOM；整份 Base64 订阅允许换行。解码后逐行处理，忽略空行，支持 URL 转义、IPv6 方括号以及常见 Base64 变体。名称优先取解码后的片段，再取协议内名称或 `server:port`。坏行单独报告；不要记录原文。

| 前缀 | 关键解析 |
| --- | --- |
| `vmess://` | Base64 JSON：`add,port,id,aid,scy,ps,tls,sni,net,host,path,alpn` |
| `vless://` | UUID、`flow`；`security=none/tls/reality`，`pbk` 优先、兼容 `pb`；`sid,sni,fp,alpn`；Reality 缺有效 `fp` 时编译用 `chrome`；`type,path,host,serviceName` |
| `trojan://` | 密码、`sni,allowInsecure/insecure,alpn,fp` 与传输参数 |
| `ss://` | SIP002 或整体 Base64 旧格式；拆解 method、password、plugin 及选项 |
| `hysteria2://`、`hy2://` | 密码、`sni,insecure,obfs,obfs-password,up,down`；仅明确存在单端口时才可降级忽略端口跳跃 |
| `tuic://` | UUID 与密码，`congestion_control,udp_relay_mode,alpn,sni,allow_insecure` |

### 3.3 统一补齐与 Wisp JSON

1. Clash 和分享链接先剔除缺凭据、协议/传输不可表达的节点；**只剩一个有效节点也能继续**。无有效节点才报 `E-IMPORT-001`。非关键字段忽略并告警。
2. 优先复用 MATCH 指向的纯代理 `select`。否则生成 `g_default`，纳入可用节点及纯代理组，去重且不反向引用自身。原 MATCH 指向可用代理节点或纯代理组时优先列为首选，否则首选第一个节点。只有节点且至少两个时再生成 `g_auto`，含全部节点，作为手选组的可选成员。
3. 只在缺少有效 MATCH 时补 `MATCH → default_proxy`。已有 `MATCH,DIRECT`、`MATCH,REJECT` 或指定节点的规则必须保留。规则模式下改默认代理不会改写原有规则，界面要能看出两者区别。
4. Wisp JSON 是已归一化的 IR，按版本和 §1 严格校验，不再重复补组。另存副本时重分配本地 Profile ID，不信任外部路径或设备偏好。导出默认移除 `source.url`，保留恢复配置所需的节点与规则源；提醒文件含敏感信息。

### 3.4 资源与提交

- 仅在导入/更新时取资源。相同请求去重，资源单次超时 8 s；单个规则文件 ≤ 5 MB，GEO 文件合计 ≤ 20 个。DNS 依赖的 `geosite-cn` 即使没有 GEOSITE 业务规则也要准备。节点源按订阅大小限制。
- 下载到暂存区并校验格式和实际内容。失败按“**同源有效旧缓存 → 无缓存跳过并说明影响**”处理。节点源无缓存时跳过该来源；所有来源都不可用时更新失败。规则缺失时不删除 IR 中原有的有效规则引用，编译时再跳过。
- 新配置必须通过 IR 校验和锁定内核的配置检查；更新已连接的当前配置还需新服务就绪。通过前旧配置与关联资源保持可恢复。提交方式见 §7；网络不通和配置非法分开报告，不以外部测速网站可用作为保存前提。

## 4. 编译成 sing-box 运行配置

### 4.1 输入与输出

输入为 IR、`rule/global`、生效设置、当前配置的手选记录、已验证资源快照。输出为 `config_json`、本地规则文件清单与 `CompileReport.warnings`。相同输入得到相同 JSON 字节；固定顺序、相对路径，不写入当前时间。编译器不联网、不自己读缓存。`direct` 不编译。

TUN 双栈起点 `172.19.0.1/30`、`fdfe:dcba:9876::1/126`，MTU 1500；路由、栈和 DNS 交付以锁定版本的 Android 平台接口实测为准。先确保系统 DNS 能到达内核，再处理业务规则。

### 4.2 出站与选择

节点和组的 tag 使用各自 ID。`DIRECT` 映射到内置 `direct` 出站；`REJECT` 是动作，不是普通出站。

- `select → selector`：有效的已保存成员优先，否则第一个有效成员。用户手选只能选直接成员；嵌套组按实际选择向下解析。失效记录只清理受影响的组。
- `url-test → urltest`：成员、URL、间隔和容差按 §1.3；自动结果来自内核，不写成用户手选。显示实际选择，不以列表排序代替。

### 4.3 路由

| IR | 规则模式的语义 |
| --- | --- |
| DOMAIN、DOMAIN_SUFFIX、DOMAIN_KEYWORD | `domain`、`domain_suffix`、`domain_keyword` |
| IP_CIDR、IP_CIDR6 | `ip_cidr`，对真实目标地址判断，不把虚拟地址当目标 IP |
| GEOIP、GEOSITE | 引用本地 `geoip-<code>.srs`、`geosite-<code>.srs`（binary） |
| RULE_SET | 引用转换后的本地 `<rule_set_id>.json`（source） |
| MATCH → 组、节点、DIRECT | `route.final` 取相应出站 tag，其中 DIRECT 为 `direct` |
| MATCH → REJECT | 最后一个无条件拒绝动作，不能把 `REJECT` 写入 `route.final` |

规则模式按 IR 顺序生成；普通 REJECT 在命中处拒绝。首条可用、含 IP 条件且未标 `no-resolve` 的规则前插入一次 `resolve`；此前的域名规则可先命中，`no-resolve` 不主动触发解析。缺资源跳过对应条目，不能生成悬空引用。全局模式不生成订阅业务分流规则，`route.final = default_proxy`；两种模式均保留必要的 DNS/TUN 处理，不断言全局 `route.rules` 必须为空。关闭 Fake-IP 时同样要验证域名分流实际有效。

### 4.4 DNS 优先级

1. **启动解析**：节点服务器域名和需本地解析的 DoH 服务端主机名指定独立的直连真实解析器；不能依赖尚未连接的代理，也不参与 Fake-IP。字面 IP 无需解析。
2. **接管**：让 Android VPN 的系统 DNS 指向内核处理的地址，按锁定版本使用 TUN 内建能力或 DNS 路由动作。不要把应用自带的加密 DNS 当成系统查询。
3. **应用查询**：执行 [PRD §3.2](PRD.md) 的顺序，直连例外优先于虚拟应答。远程 DoH 的出站是 `default_proxy`，不是 MATCH。Fake-IP 只作用于应用 A 查询；内核为真实拨号或 IP 规则所需的解析不得再次获得虚拟地址。
4. **降级**：规则模式缺 `geosite-cn` 时不生成其 DNS 引用，记 `W-COMPILE-002`。不要因为资源缺失把全部业务改成直连。

## 5. 内核桥接与验证范围

锁定 **sing-box / libbox 1.14.10**，使用 [singbox-libbox/libbox-android 的第三方预编译 AAR](https://github.com/singbox-libbox/libbox-android/releases/download/1.14.10/libbox.aar)，不是官方发行包。`scripts/fetch-libbox.sh` 校验 `app/libs/libbox.aar`；本地文件 SHA-256 为 `f5cc11c29327651560d78cb1d70d46625d9da042c72099148e97b1215eca0fa7`。校验值用于确认文件一致，未从源码重建比对。

- **配置检查**：Windows amd64 的同版 `sing-box check -c` 对最小配置和 `clash_sample` 生成的规则、全局、仅代理所选、关闭 Fake-IP 四个变体均返回 0。使用本地测试规则资源，证明内核接受配置，不代表公网可达。
- **运行验证**：Android 14 / API 34、x86_64 debug、真实 libbox 和本机隔离测试服务。由模拟器内应用流量经 TUN 访问测试目标，核对服务端协议入口、响应标识和 HTTP 状态。不是 ARM64 真机或用户线路的结果。
- **真机验收（2026-12-24，一加 Ace 5 / ColorOS / Android 15，包 `Wisp-0.1.0-d7c203f-arm64-v8a.apk`，SHA-256 `b62f469b…b8a1fd`）**：用户单条 VLESS + Reality 链接 + 仅含该节点的订阅，经浏览器 `ip138.com` 核对出口为美国洛杉矶、断开恢复本地。通过：单链接导入（1 节点，4 条降级提示为补组、补 MATCH、缺 `geosite-cn` 取消国内直连解析）、全局/规则/直连模式切换与重连、订阅导入与设为当前、运行中更新订阅不中断、断开重连、代理页单节点测速成功（规则 350 ms / 全局 600 ms）、通知与磁贴启停、分应用“仅代理所选=Chrome”与“全部应用”均正常上网、活动连接随刷新增加、日志有记录、设置页 DNS 当前生效信息与关闭/恢复 Fake-IP 后网页可访问、后台运行引导弹窗、切模式自动重连、息屏 1 分钟、划掉任务卡、飞行模式开关、Wi-Fi/移动数据互切、开机自动连接、系统移除 VPN 授权后重授权、强停后重开可连。未在真机测：首次 VPN 授权弹窗点“取消”（本地模拟器已测）、排除所选模式、规则 `DIRECT`/`REJECT` 目标、AC-09 的 A/AAAA 解析断言（需 adb，用户不连数据线）、日志与配置导出分享、运行中多节点故障转移、息屏 15 分钟与双网切换 5 次、连续 3 天稳定性。以上未测项均不得记为真机通过。

| 能力与关键实现 | 本地实测 |
| --- | --- |
| `Libbox.checkConfig`、`startOrReloadService`、`closeService`；`RunController` 串行切换，`ReloadTransaction` 先验证、再激活、最后提交，失败回滚 | VPN 授权可取消再同意；首页、通知断开及磁贴启停可用。坏订阅更新被拒，旧连接仍返回 200。模拟激活、提交、回滚失败及撤权竞态另由单测覆盖。 |
| `PlatformBridge` 上报非 VPN 接口和默认网络变化，保护出站 socket；`AndroidTun` 建双栈 TUN，`WispVpnService` 管理 fd，栈为 `gvisor` | VLESS + Reality Vision、VMess TCP、Trojan、Shadowsocks、Hysteria2、TUIC 分别走对应本地入口，目标均返回 200。模拟器 Wi-Fi 断开再恢复后，无需手动重连。 |
| 规则、模式、分应用和 DNS | 验证了代理、直连、拒绝、切全局及直连停 VPN；以 `com.android.shell` 核对仅选、排除、全部。系统 A 查询得到 `198.18.0.2`，请求该地址时测试节点看到原域名，目标返回 200。 |
| `selectOutbound` 后等 `writeGroups` 确认再持久化；自动组读内核实际选择 | 手选可跨重连保留。相同节点的两份配置来回切换，实际入口依次为 TUIC、VLESS、TUIC；更新移除手选项后告警并回退。自动组首项不可用时选中第二项，业务 GET 返回 200；未模拟运行中节点突然失效。 |
| `CommandClient.urlTest(tag)`，从 `writeOutbounds` 获取新结果 | 自动组使用配置地址，测试服务对 HEAD 返回 501 时内核仍报告延迟，因此延迟不等于 HTTP 成功。手测使用内置目标，被隔离服务拒绝后显示失败，不沿用旧延迟。公网成功路径待验。 |
| `writeConnectionEvents`、`closeConnection`；重载后重订阅，丢弃旧客户端回调 | 重载后仍能观察新连接；关闭两条并发请求中的一条，另一条继续。 |
| `writeStatus`、`writeLogs`；统一脱敏，系统文件选择器保存，私有临时文件分享 | 日志保存为非空文本，抽查未发现测试 UUID、原分享链接或完整订阅地址。配置导出后可回导为独立副本，分享能调起系统选择器，未向第三方发送。 |

应用层约束：

- `check/start/stop/selectOutbound/closeConnection` 有明确成功或失败结果。状态、流量、连接和组选择用可重新订阅的快照，日志为事件。断开后清运行态，保留当前会话日志供排查。
- 未连接时可预选；运行时等内核确认成功再保存并刷新，拒绝切换不改当前项。组状态和活动连接分别表示“随后会选谁”和“这条实际走谁”。
- 手动测速并发最多 4，单项等待默认 5 s。按本次会话、目标和测试开始时间关联新结果，超时/失败不复用旧值。底层只确认发起时，等待后续结果再显示延迟。若须服务运行则提供连接后测速入口；若内核单测使用固定 URL，设置页明确自定义地址仅作用于支持它的测试。不能用手机直连耗时冒充节点延迟。

## 6. 运行状态与 Android

### 6.1 连接状态

| 触发 | 行为与完成状态 |
| --- | --- |
| 点击连接或磁贴 | 检查当前配置和应用名单；直连模式下主动连接恢复上次规则/全局模式（初始规则）。每次先检查 `VpnService.prepare()`，需系统确认时进入待授权。 |
| 用户取消授权 / 同意 | 取消回未连接，无隧道和残留通知；同意后才启动前台服务。开机入口不能代替用户授权。 |
| 连接中 | 编译、检查、建隧道，内核和 TUN 都就绪才转已连接。15 s 启动超时不含用户授权等待；失败清理后显示原因，可重试。 |
| 切模式、切配置或应用新设置 | 重新应用时先检查候选；需要重连则断开中 → 连接中。失败恢复旧选择、配置与运行状态，恢复失败显示真实错误。 |
| 用户取消、断开、切直连或系统撤权 | 取消尚未完成的启动和重连；清理完成回未连接。重复断开无副作用，过期回调不能复活服务。 |
| 网络变化或 UI 重建 | 通知内核更新底层网络；页面重新订阅实际状态，不反复启动服务。进程已终止时不拿上次保存的状态冒充已连接。 |
| 开机广播 | 按 FR-12 校验启动条件；无法后台启动时保留可见原因，不在后台循环重试。 |

### 6.2 分应用名单

每次建 TUN 只用一种名单。先过滤已卸载、不可用的包和 Wisp 自身，提交时再次检查。

| 模式 | `VpnService.Builder` 操作 |
| --- | --- |
| `all` | 仅 `addDisallowedApplication` 排除自身 |
| `allow` | 仅 `addAllowedApplication` 添加有效所选包；若最终成功添加数为零，停止建隧道并提示选择 |
| `disallow` | 仅 `addDisallowedApplication` 排除自身和有效所选包 |

## 7. 数据与设置

### 7.1 本地存储

放在 `filesDir`，不依赖外部共享目录。以下是逻辑布局，允许等价实现：

| 位置 | 内容 |
| --- | --- |
| `profiles/index.json` | 当前配置 ID（可空）、配置摘要、当前有效版本引用 |
| `profiles/<id>/<revision>/` | 配置 JSON 与该版本引用的资源清单 |
| `rule_cache/` | 校验过的资源；以来源、格式和内容版本区分，不能只按显示名覆盖 |
| `work/session-a/`、`work/session-b/` | 运行与候选交替使用，分别存 `rule_sets/` 和 `selector.db`；只在准备非活动槽时清掉该槽的旧选择缓存，保留原槽供回滚 |
| `work/verify/` | 导入检查专用，检查后清理；运行 JSON 不另存副本 |
| `exports/` | 每次分享生成独立快照，只临时授权读取；启动时清理超过 24 小时的文件 |

候选先写新目录，最后原子替换索引，失败保留旧指向。中断后只信任已提交版本，清理不再引用的暂存文件，不能删除运行中或其他配置使用的资源。用户更新同一来源保留本地配置 ID 和自定义显示名。并发更新或切换不得让较早的迟到结果覆盖新选择。

### 7.2 DataStore 偏好

| 键 | 默认和生效规则 |
| --- | --- |
| `mode`, `last_proxy_mode` | 默认 `rule`。切换与普通断开按 FR-05、§6.1，不把直连保存为上次代理模式 |
| `saved_selections` | 按 Profile ID、组 ID 保存手选成员 ID。读时检查是否仍属该组；失效回退并告警 |
| `per_app_mode`, `allow_packages`, `disallow_packages` | `all`、空集合；应用设置重建隧道或下次连接生效 |
| `dns_direct`, `dns_remote`, `fake_ip_override` | 未设表示继承当前配置；用户覆盖最高优先，三项一起保存；已连接时尝试立即应用，否则下次连接生效 |
| `boot_connect`, `auto_reconnect` | 默认关、开；后者控制离开直连时是否自动连接，不覆盖用户主动断开 |
| `speedtest_url`, `log_level` | 默认值见 FR-15。配置编译的测速组及内核日志级别重连生效，页面日志筛选即时生效 |

## 8. 诊断码速查

同一行内编号与描述逐项对应。保留来源位置，区分“本次失败”和“已用旧版继续工作”。

| 前缀 | 编号与含义 |
| --- | --- |
| `W-IMPORT-` 节点 | 101 不支持的类型；102 非关键字段忽略；103 关键参数无效或不兼容，跳过；104 同名或重复标识；111 未知链接；112 链接解析失败；113 链接选项降级 |
| `W-IMPORT-` 规则 | 210 不支持的规则；211 规则源不存在；212 MATCH 后规则忽略；213 目标不存在；214 补默认 MATCH；215 选项无法保留 |
| `W-IMPORT-` 组 | 301 类型降级或无法表达；302 成员缺失；303 不兼容成员；304 移除空组；305 自动补组；306 旧选择失效 |
| `W-IMPORT-` 资源 | 401 DNS/顶层字段降级；501 无可用资源而跳过；502 不支持的 provider；503 新资源失败，复用旧缓存 |
| `W-COMPILE-` | 001 缺资源跳过规则；002 国内 DNS 分流资源不可用 |
| `E-IMPORT-` / `E-VALIDATE-` | 导入 001 输入非法或无有效节点，002 版本不支持；校验 001～007 见 §1.3 |
| `E-SUB-` | 001 超时；002 HTTP 非成功状态；003 超限；004 空响应；005 网络或读取失败 |
| `E-CORE-` | 001 启动失败；002 配置被拒；003 TUN 失败；004 测速不可用；005 启动超时；006 切换失败；007 关闭连接失败 |
| `E-APP-` | 001 无有效白名单应用；002 需前台授权；003 配置提交失败；004 旧服务恢复失败 |

## 9. 最小回归集

测试按实现阶段加入，覆盖成功和失败路径，不要求为每行单独建类。IR 结构变更时同步样例和夹具；首次发布后破坏兼容的变化才升级版本并安排迁移。

| 阶段 | 编号与可观察结果 |
| --- | --- |
| P1 | CT-01 最小配置通过真实内核检查，坏配置能被拒绝；CT-02 取消授权、启动超时、重复停止和迟到回调不残留运行态 |
| P2 | CT-03 六类分享链接与混合坏行按实际计数，单节点及纯节点 YAML 自动补组与 MATCH；CT-04 常用传输、TLS 关/开、Reality、外部节点源、缺关键字段分别保留或报告 |
| P2 | CT-05 JSON 往返保留语义、不覆盖原配置，未知版本拒绝；CT-06 下载、解析、校验、提交失败仍可读取旧版，旧缓存优先于跳过 |
| P3 | CT-07 组环与悬空引用被识别，手选、重连、更新、成员移除和跨配置隔离；CT-08 同输入编译字节一致，实际内核接受两种模式，MATCH 分别为节点、组、DIRECT、REJECT 时全局始终走默认代理 |
| P3 | CT-09 单独验证启动解析、A/AAAA、关闭 Fake-IP、缺 `geosite-cn` 以及规则资源降级；CT-10 三种名单互斥、空白名单与应用被卸载不会放大全局范围 |
| P4 | CT-11 测速不复用旧值，连接事件增删、展示上限、断开清零、日志截断和脱敏；CT-12 更新后启动失败恢复旧服务，主动停止或撤权不误重连，首页、通知和磁贴共用状态 |
