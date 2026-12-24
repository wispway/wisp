const $ = q=>document.querySelector(q);
const screenEl=$('#screen'), page=$('#page'), dialog=$('dialog');
let state, toastTimeout;
const pages = [home,profiles,proxy,connections,settings];
function profile(local, multiple=false) {
  const nodes=[{name:'洛杉矶 01',type:'VLESS · Reality',ms:86}];
  if(multiple) nodes.push({name:'东京 02',type:'Trojan',ms:51},{name:'新加坡 01',type:'Shadowsocks',ms:68});
  return {name:local?'个人节点':'日常订阅',nodes,local,chosen:0,auto:false,freq:0,updated:'今天 09:10',quota:!local};
}
function reset(scene=0) {
  const p=profile(false,scene===1);
  if(scene===2) {p.failed=true; p.freq=3;}
  const isEmpty=scene===3;
  state={dark:state?.dark??false, scene, tab:scene===2?1:0, mode:0, lastMode:0, logTab:0, reconnect:true, boot:false,
    phase:isEmpty?'off':'on',seconds:2272,profile:isEmpty?null:p,profiles:isEmpty?[]:[p,profile(true)],
    logs:[isEmpty?'等待导入配置':'已连接 · 规则模式'],flows:[],testing:false,updating:null};
  seedFlows(); dialog.close(); $('#toast').classList.remove('show'); page.scrollTop=0; render();
}
function seedFlows() {
  const s=state;
  s.flows=[];
  if(s.phase==='on') for (let host of ['images.example.org','news.example.org','files.example.net']) addFlow(host);
}
function addFlow(host) {
  const s=state, p=s.profile;
  s.flows.unshift({host,route:`${s.mode===0?'MATCH':'全局'} → ${p.nodes[p.chosen].name}`});
}
function delayed(ms,fn) {
  const before=state;
  setTimeout(()=>{if(state===before) fn(before);},ms);
}
function toast(msg) {
  const el=$('#toast'); el.textContent=msg; el.classList.add('show'); clearTimeout(toastTimeout);
  toastTimeout=setTimeout(()=>el.classList.remove('show'),2400);
}
function render() {
  const s=state;
  document.body.classList.toggle('dark',s.dark);
  $('#scenes').innerHTML=scenes.map((title,i)=>`<button data-act="scene:${i}" aria-pressed="${s.scene===i}">${title}</button>`).join('');
  $('#scenePicker').value=s.scene;
  $('#theme').innerHTML=icon(s.dark?'sun':'moon',18)+`<span>${s.dark?'浅色':'深色'}预览</span>`;
  $('#theme').setAttribute('aria-label',s.dark?'浅色预览':'深色预览');
  page.className='page'+s.tab;
  page.innerHTML=pages[s.tab](s);
  $('nav').innerHTML=tabs.map(([glyph,title],i)=>`<button data-act="tab:${i}" ${s.tab===i?'aria-current="page"':''}>${icon(glyph,25)}${title}</button>`).join('');
}
function placeDialog() {
  const r=screenEl.getBoundingClientRect();
  Object.assign(dialog.style,{left:`${r.left}px`,top:`${r.top}px`,width:`${r.width}px`,height:`${r.height}px`});
}
function sheet(key,i) {
  const [title,body]=sheetViews[key](state,i);
  $('.sheet').innerHTML=`<header><h2 id="sheetTitle">${title}</h2>${navButton('close','close','关闭')}</header>${body}`;
  $('.sheet').scrollTop=0; placeDialog(); if(!dialog.open)dialog.showModal();
}
function go(tab) {dialog.close(); state.tab=tab; page.scrollTop=0; render();}
function stop() {
  state.profile?.nodes.forEach(node=>{ node.ms=null; });
  state.phase='off'; state.seconds=0; state.flows=[]; state.testing=false; state.attempt=null; state.testId=null;
}
function connect() {
  const s=state, attempt=Symbol();
  stop(); s.attempt=attempt;
  if(s.profile.pending) commit(s.profile);
  if(s.mode===2)s.mode=s.lastMode;
  s.phase='busy'; render();
  delayed(700,()=>{
    if(s.attempt!==attempt) return;
    s.phase='on'; s.logs.unshift('已连接 · '+modes[s.mode]+'模式'); seedFlows(); render();
  });
}
function setMode(mode) {
  const s=state,prev=s.mode;
  if(mode===prev)return;
  s.mode=mode;
  if(mode===2){stop(); s.logs.unshift('已关闭 VPN · 直连'); render();return;}
  s.lastMode=mode;
  if(s.phase!=='off'||(prev===2&&s.reconnect))connect();else render();
}
function pick(index,auto) {
  const s=state,p=s.profile;
  dialog.close();
  if(auto) index=p.nodes.reduce((best,n,i)=>n.ms&&(!p.nodes[best].ms||n.ms<p.nodes[best].ms)?i:best,0);
  const change=p.chosen!==index;
  p.chosen=index; p.auto=auto;
  if(change&&s.phase==='on') {
    addFlow(`cdn${s.flows.length}.example.org`);
    s.logs.unshift('新连接使用 '+p.nodes[index].name);
  }
  render();
}
function speed(index) {
  const s=state;
  dialog.close();
  if(s.phase!=='on')return toast('连接后可测速');
  if(s.testing)return;
  const token=Symbol(); s.testId=token; s.testing=index==='all'?'all':Number(index)+1; render();
  delayed(650,()=>{
    if(s.testId!==token)return;
    s.profile.nodes.forEach((n,i)=>{if(index==='all'||i===Number(index))n.ms=(n.ms||75)+(n.ms%2?3:-3);});
    s.testing=false; render();
  });
}
function update(p) {
  if(state.updating)return toast('正在更新，请稍候');
  state.updating=p; render();
  delayed(750,s=>{
    s.updating=null;
    if(p.failed){p.failed=false; p.pending=true;}
    else {
      p.updated='刚刚'; s.justUpdated=p;
      delayed(1800,()=>{ if(s.justUpdated===p && s.updating!==p){s.justUpdated=null; render();} });
    }
    render();
  });
}
function commit(p) {
  p.pending=false; p.updated='刚刚'; p.nodes.push({name:'大阪 01',type:'Trojan',ms:null});
}
function activate(i) {
  const s=state, live=s.phase!=='off'; s.profile=s.profiles[i];
  stop(); go(0); if(live)connect();
}
function handle(action) {
  const [key,value]=action.split(':'), s=state, i=Number(value);
  if(Object.hasOwn(sheetViews,key))return sheet(key,value);
  switch(key) {
    case 'close':return dialog.close();
    case 'scene':return reset(i);
    case 'tab':return go(i);
    case 'home':return go(0);
    case 'profiles':return go(1);
    case 'proxy':return go(2);
    case 'connections':s.logTab=0;return go(3);
    case 'logs':s.logTab=i;break;
    case 'power':
      if(!s.profile)return sheet('demo','scan');
      if(s.phase==='off')return connect();
      stop();s.logs.unshift('已断开');break;
    case 'mode':return setMode(i);
    case 'speed':return speed(value);
    case 'pick':return pick(i,false);
    case 'auto':return pick(0,true);
    case 'accept': {
      const p=profile(value!=='link');p.updated='刚刚';p.missing=value==='photo';if(!p.local)p.quota=false;if(s.profiles.some(old=>old.name===p.name))p.name+=' '+(s.profiles.length+1);
      if(!s.profile)s.profile=p;
      s.profiles.push(p);render();return sheet('report',s.profiles.length-1);
    }
    case 'use':return activate(i);
    case 'repair':s.profiles[i].missing=false;render();return sheet('report',i);
    case 'update':return update(s.profiles[i]);
    case 'freq': {
      const [idx,freq]=value.split(',').map(Number);s.profiles[idx].freq=freq;dialog.close();break;
    }
    case 'apply': {
      const p=s.profiles[i];commit(p);dialog.close();
      if(s.phase==='on'&&s.profile===p)return connect();break;
    }
    case 'cut':s.flows.splice(i,1);dialog.close();break;
    case 'theme':s.dark=!s.dark;break;
    case 'boot':case 'reconnect':s[key]=!s[key];break;
  }
  render();
}
$('#scenePicker').innerHTML=scenes.map((name,i)=>`<option value="${i}">${name}</option>`).join('');
$('#scenePicker').onchange=e=>reset(Number(e.target.value));

$('#theme').onclick=()=>handle('theme'); $('#reset').innerHTML=icon('refresh',19); $('#reset').onclick=()=>reset(state.scene);
window.addEventListener('resize',placeDialog);
document.addEventListener('click',e=>{
  if(e.target===dialog){dialog.close();return;}
  const b=e.target.closest('[data-act]');if(b)handle(b.dataset.act);
});
setInterval(()=>{
  if(state.phase!=='on')return;
  const seconds=++state.seconds;
  const timer=$('#timer');
  if(!timer)return;
  timer.textContent=duration(seconds);
  $('#downRate').innerHTML=rateAt(0,seconds);
  $('#upRate').innerHTML=rateAt(1,seconds);
  $('.plot').innerHTML=trafficGraph(seconds);
},1000);
reset();
