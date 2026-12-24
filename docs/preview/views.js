const tabs = [['home','首页'],['folder','配置'],['nodes','代理'],['pulse','连接'],['settings','设置']];
const modes = ['规则','全局','直连'];
const intervals = ['关闭','每 6 小时','每 12 小时','每天'];
const scenes = ['单节点','多节点','更新失败','首次导入'];
const arrow = `<span class="chevron">${icon('right',20)}</span>`;
const toggle = value => `<i class="toggle ${value?'on':''}"></i>`;
const primary = (action,text) => `<button class="primary" data-act="${action}">${text}</button>`;
const navButton = (action,glyph,label) => `<button class="tool" data-act="${action}" aria-label="${label}" title="${label}">${icon(glyph,25)}</button>`;
const titlePair = (title,sub) => `<span class="grow"><strong>${title}</strong>${sub?`<small>${sub}</small>`:''}</span>`;
function row(action,title,sub='',end=arrow) {
  return `<button class="row" data-act="${action}">${titlePair(title,sub)}${end}</button>`;
}
function header(title,actions='') {
  return `<header class="top"><h1>${title}</h1><div class="tools">${actions}</div></header>`;
}
function segment(list,current,action) {
  return `<div class="segment" style="--n:${list.length};--active:${current}">${list.map((label,i)=>`<button data-act="${action}:${i}" aria-pressed="${current===i}">${label}</button>`).join('')}</div>`;
}
function duration(seconds) {
  return [Math.floor(seconds/3600),Math.floor(seconds/60)%60,seconds%60].map(n=>String(n).padStart(2,'0')).join(':');
}
function home(s) {
  const p=s.profile;
  if(!p)return `${header('Wisp')}<div class="start"><h2>添加配置</h2>${importOptions()}</div>`;
  const direct=s.mode===2, busy=s.phase==='busy', live=s.phase==='on';
  const status=direct?'直连 · VPN 已关':busy?'连接中':live?'已连接':'未连接';
  const power=`<button class="power" role="switch" aria-checked="${live||busy}" data-act="power">${status}${toggle(live||busy)}</button>`;
  const node=p.nodes[p.chosen];
  const sub=p.failed?'更新失败':p.pending?'新版待应用':p.missing?'域名列表缺失':p.quota?'剩余 74.6 GB':p.updated;
  return `${header('Wisp',power)}${activity(s)}
    <section class="panel routing">
      ${segment(modes,s.mode,'mode')}
      ${row(p.nodes.length>1?'choose':'node','默认代理','',`<span class="value">${p.auto?'自动 · ':''}${node.name}</span>${arrow}`)}
      ${row('profiles','当前配置','',`<span class="value">${p.name}</span>${arrow}`)}
    </section>
    ${p.local&&!p.missing?'':`<section class="panel summary">
      <div class="pair"><button class="grow" data-act="${p.missing?'report:'+s.profiles.indexOf(p):'profiles'}"><small>${p.missing?'资源':p.quota||p.failed||p.pending?'订阅':'上次更新'}</small><b class="${p.failed||p.missing?'warn':''}">${sub}</b></button>
      ${p.missing?`<button class="action" data-act="report:${s.profiles.indexOf(p)}">查看</button>`:p.pending?'<button class="action" data-act="profiles">查看</button>':`<button class="action" data-act="update:${s.profiles.indexOf(p)}">${s.updating===p?'更新中…':p.failed?'重试':s.justUpdated===p?'已更新':'更新'}</button>`}</div>
    </section>`}`;
}
function activity(s) {
  if (s.phase !== 'on') {
    if (s.tab !== 0) return '';
    return `<section class="panel">${row('connections', '网络活动', '', `<span class="value">0 个连接</span>${arrow}`)}</section>`;
  }
  const node = s.profile.nodes[s.profile.chosen];
  const delay = s.testing ? '测速中' : node.ms ? `${node.ms} <em>ms</em>` : '测速';
  const head = s.tab === 0 ? `<button class="strip" data-act="connections">网络活动 ${arrow}</button>` : '';
  return `<section class="panel activity">${head}
    <div class="rates">
      <div><small>${icon('down',16)}下载</small><b id="downRate">${rateAt(0,s.seconds)}</b></div>
      <div><small>${icon('up',16)}上传</small><b id="upRate">${rateAt(1,s.seconds)}</b></div>
    </div>
    <div class="plot">${trafficGraph(s.seconds)}</div>
    <div class="axis"><span>60 秒前</span><span>现在</span></div>
    <div class="stats">
      <div><small>运行时间</small><b id="timer">${duration(s.seconds)}</b></div>
      <div><small>连接数</small><b>${s.flows.length}</b></div>
      <button class="latency" data-act="speed:${s.profile.chosen}" aria-label="测试当前节点延迟" ${s.testing?'disabled':''}>
        <small>延迟 ${icon('refresh',16)}</small><b>${delay}</b>
      </button>
    </div>
  </section>`;
}
function importOptions() {
  return `<div class="panel">${row('demo:scan','扫描二维码')}${row('demo:photo','从图片识别二维码')}${row('demo:link','订阅地址')}${row('demo:text','从剪贴板导入')}${row('demo:folder','选择文件')}</div>`;
}
function issue(text,action,label) {
  return `<div class="issue"><span class="grow">${text}</span><button data-act="${action}">${label}</button></div>`;
}
function profileCard(p,idx,s) {
  const busy=s.updating===p,active=p===s.profile;
  return `<article class="panel profile">
    <div class="pair">${titlePair(p.name,`${p.local?'本地':'订阅'} · ${p.nodes.length} 个节点`)}${active?'<span class="current">使用中</span>':`<button class="action" data-act="use:${idx}">设为当前</button>`}</div>
    ${p.quota?`<div class="quota"><div><span>剩余 <b>74.6</b> GB</span><small>1 月 18 日到期</small></div><progress aria-label="订阅流量剩余比例" max="100" value="74.6"></progress><small>已用 25.4 GB，共 100 GB</small></div>`:''}
    ${p.missing?issue('国内域名解析有变','report:'+idx,'查看'):''}
    ${p.failed?issue('更新超时，已保留原配置','update:'+idx,busy?'更新中…':'重试'):''}
    ${p.pending?issue('新增 1 个节点，尚未应用','pending:'+idx,'查看'):''}
    ${p.local?row('report:'+idx,'导入结果',p.updated):`<div class="pair">${titlePair('上次更新',p.updated)}
      ${!p.pending&&!p.failed?`<button class="action" data-act="update:${idx}" ${busy?'disabled':''}>${busy?'更新中…':'立即更新'}</button>`:''}</div>
      ${s.scene===2?row('schedule:'+idx,'自动更新','',`<span class="value">${intervals[p.freq]}</span>${arrow}`):''}`}
  </article>`;
}
function profiles(s) {
  return header('配置',navButton('demo:scan','scan','扫描二维码')+navButton('add','plus','添加配置'))+(s.profile?s.profiles.map((p,i)=>profileCard(p,i,s)).join(''):importOptions());
}
function nodeRows(p,s,selecting=false) {
  return p.nodes.map((n,i)=>{
    const checked=!p.auto&&i===p.chosen;
    const ms=s.phase==='on'&&n.ms?n.ms+' ms':selecting?'—':'测速';
    return `<div class="pair node"><button class="choice" data-act="pick:${i}" aria-pressed="${checked}">
      ${icon('check',21)}${titlePair(n.name,n.type)}${selecting?`<span class="value">${ms}</span>`:''}</button>
      ${selecting?'':`<button class="action" data-act="speed:${i}" ${s.testing?'disabled':''}>${s.testing==='all'||s.testing===i+1?'测速中':ms}</button>`}</div>`;
  }).join('');
}
function proxy(s) {
  const p=s.profile;
  return header('代理',p&&p.nodes.length>1?'<button class="action" data-act="speed:all">全部测速</button>':'')+(!p?empty():`
  <div class="panel">${row(p.nodes.length>1?'choose':'node','默认代理','',`<span class="value">${p.auto?'自动优选':p.nodes[p.chosen].name}</span>${arrow}`)}${row('rules','分流规则')}</div>
  <h4>节点 · ${p.nodes.length}</h4><div class="panel">${nodeRows(p,s)}</div>`);
}
function connections(s) {
  return header('连接')+segment(['活动连接','日志'],s.logTab,'logs')+
   (s.logTab?`<div class="panel">${s.logs.map(entry=>`<div class="row">${entry}</div>`).join('')}</div>`:
     `${activity(s)}${s.flows.length?`<h4>活动连接 · ${s.flows.length}</h4><div class="panel">${s.flows.map((f,i)=>row('flow:'+i,f.host,f.route)).join('')}</div>`:'<p class="hint">暂无活动连接</p>'}`);
}
function settings(s) {
  return `${header('设置')}<h4>网络</h4><div class="panel">${row('scope','分应用代理','',`<span class="value">全部应用</span>${arrow}`)}
  ${row('dns','DNS 解析','',`<span class="value">${s.profile?.missing?'列表缺失':'Fake-IP'}</span>${arrow}`)}</div>
  <h4>连接</h4><div class="panel">${row('reconnect','离开直连时自动连接','',toggle(s.reconnect))}${row('boot','开机自动连接','',toggle(s.boot))}${row('background','后台运行')}</div>
  <h4>外观</h4><div class="panel">${row('theme','深色模式','',toggle(s.dark))}</div>`;
}
function empty(){return `<div class="panel">${row('add','添加配置')}</div>`;}
