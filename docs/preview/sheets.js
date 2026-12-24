const sheetViews = {
  add: () => ['添加配置',importOptions()],
  demo: (s,k) => {
    const sub=k==='link';
    const source={scan:'扫描二维码',photo:'识别图片',link:'订阅地址',text:'剪贴板',folder:'本地文件'}[k];
    return [source, `<div class="panel"><div class="row">${sub?titlePair('个人订阅','https://example.org'):titlePair('洛杉矶 01','VLESS · Reality')}</div></div>${primary('accept:'+k,sub?'确认并下载':'确认导入')}`];
  },
  report: (s,i) => {
    const p=s.profiles[i],active=p===s.profile;
    return ['已导入 1 个节点', `<p class="intro">${p.name} · ${active?'当前配置':'未切换配置'}</p>
      ${p.missing?`<div class="panel note"><strong>国内域名列表下载失败</strong><p>规则模式下，国内域名暂按默认方式解析。</p><button class="action" data-act="repair:${i}">重试下载</button></div>`:''}
      <details><summary>导入详情</summary><p>1 个节点 · 1 个策略组 · 1 条规则 · ${p.missing?0:1} 个规则集</p><p>已自动添加默认代理组和兜底规则（MATCH）。</p>${p.missing?'<p>geosite-cn · 下载超时，无可用缓存。</p>':''}</details>
      ${primary(active?'home':'use:'+i,active?'返回首页':'设为当前配置')}`];
  },
  node: s => ['默认代理',`<div class="panel">${nodeRows(s.profile,s)}</div>${primary('proxy','查看代理与规则')}`],
  choose: s => ['默认代理', `<div class="panel"><button class="choice" data-act="auto" aria-pressed="${s.profile.auto}">${icon('check',21)}${titlePair('自动优选')}</button>${nodeRows(s.profile,s,true)}</div>`],
  schedule: (s,i) => ['自动更新',`<div class="panel">${intervals.map((t,k)=>row(`freq:${i},${k}`,t,'',s.profiles[i].freq===k?icon('check'):'')).join('')}</div><p class="hint">由系统安排检查时间。连接期间只下载，不自动重连。</p>`],
  pending: (s,i) => ['订阅已更新',`<p class="intro">新增节点：大阪 01</p>${s.profile===s.profiles[i]&&s.phase==='on'?'<p class="hint">立即应用会短暂重连。</p>':''}${primary('apply:'+i,'立即应用')}<button class="later" data-act="close">下次连接时应用</button>`],
  rules: () => ['分流规则','<div class="panel"><div class="row"><strong class="grow">MATCH</strong>默认代理</div></div>'],
  flow: (s,i) => ['连接详情',`<p class="intro">${s.flows[i].host}</p><div class="panel"><div class="row"><span class="grow">实际走向</span>${s.flows[i].route}</div></div><button class="primary danger" data-act="cut:${i}">关闭连接</button>`],
  scope: () => ['分应用代理','<p class="intro">当前范围：全部应用</p><p class="hint">可在客户端指定代理或排除的应用。</p>'],
  dns: s => ['DNS 解析',`<p class="intro">Fake-IP 已开启</p><p class="hint">${s.profile?.missing?'国内域名列表不可用，暂按默认方式解析。':'规则模式下，命中国内域名列表的查询使用直连解析。'}全局模式按默认方式解析，直连时交给系统。</p>`],
  background: () => ['后台运行','<p class="intro">锁屏后经常断开？</p><p class="hint">在系统设置里找到 Wisp 的电池用量，允许后台运行。若系统限制自启动，再检查应用启动管理。</p>'],
};
