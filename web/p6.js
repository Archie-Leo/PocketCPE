// PocketCPE P6.0 — Web 管理后台交互（原生 JS，无外部依赖）
'use strict';

const STATUS_DEFAULT_MS=10000;
const STATUS_NETWORK_MS=2500;
const STATUS_HIDDEN_MS=30000;
let S=null;                 // 最近一次 /status 快照
let lastOkAt=0;
let offlineNotified=false;
let statusBusy=false,statusTimer=null,statusReqSeq=0;
let currentPath='',routeDepth=0,lastRenderedDepth=0;
let switchBusy={hotspot:false,cpe:false,wallpaper:false,alwaysOn:false,nightAuto:false,charge:false};
let brightnessDragging=false,brightnessDirty=false,brightnessBusy=false,brightnessTimer=null;
let planDirty=false;
let wpPickingManual=false,wpResults=[];
let modalResolve=null;
let toastTimer=null;
let logsLoaded=false;

/* ================= 基础工具 ================= */
function toast(msg,ms){
 if(!msg)return;
 const t=el('toast');t.textContent=String(msg);t.classList.add('show');
 if(toastTimer)clearTimeout(toastTimer);
 toastTimer=setTimeout(()=>{t.classList.remove('show');},ms||2400);
}
function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));}
function fmtTime(ms){
 if(!ms||ms<=0)return '—';
 try{return new Date(ms).toLocaleString('zh-CN',{hour12:false,month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit'});}catch(e){return '—';}
}
function fmtTimeFull(ms){
 if(!ms||ms<=0)return '—';
 try{return new Date(ms).toLocaleString('zh-CN',{hour12:false});}catch(e){return '—';}
}
function fmtUptime(sec){
 sec=Math.max(0,Number(sec)||0);
 const d=Math.floor(sec/86400),h=Math.floor(sec%86400/3600),m=Math.floor(sec%3600/60);
 if(d>0)return d+' 天 '+h+' 小时';
 if(h>0)return h+' 小时 '+m+' 分钟';
 return m+' 分钟';
}
function fmtGb(bytes){
 if(bytes===null||bytes===undefined||bytes<0)return '—';
 return (bytes/1e9).toFixed(2)+' GB';
}
function placeShort(p){
 p=String(p||'').trim();
 if(!p)return '—';
 let first=p.split('·')[0].trim();
 if(first.indexOf('省')>=0){const after=first.slice(first.indexOf('省')+1).trim();if(after)first=after;}
 first=first.replace(/市$/,'').replace(/县$/,'');
 if(first.length>6)first=first.slice(-4);
 return first||'—';
}
function carrierLabel(c){
 const s=String(c||'').trim();
 if(!s)return '';
 if(/CHN-CT|CHINA\s*TELECOM|中国电信/i.test(s))return '中国电信';
 if(/CHN-UNICOM|CHINA\s*UNICOM|中国联通/i.test(s))return '中国联通';
 if(/CHN-MOBILE|CMCC|CHINA\s*MOBILE|中国移动/i.test(s))return '中国移动';
 return s;
}
function pct(n){return Math.max(0,Math.min(100,Math.round(n)));}
function chargingText(v){return ({2:'充电中',3:'放电中',4:'未充电',5:'已充满'})[v]||'';}
function netSummary(x){
 const n=(x&&x.net)||{};
 if(n.overall==='OK')return '正常';
 if(n.overall==='DEGRADED')return '降级';
 if(n.overall==='OFFLINE')return '异常';
 if(x&&x.ap===13)return '热点开启';
 return '检测中';
}
function setText(id,text,cls){
 const e=el(id);if(!e)return;
 e.textContent=(text===null||text===undefined||text==='')?'—':String(text);
 if(cls!==undefined)e.className=cls;
}
function setRowVal(id,text,state){
 const e=el(id);if(!e)return;
 e.textContent=(text===null||text===undefined||text==='')?'—':String(text);
 e.className='row-value'+(state?(' '+state):'');
}
function setSwitch(btn,on){
 if(!btn)return;
 btn.setAttribute('aria-checked',on?'true':'false');
}
function switchOn(btn){return btn&&btn.getAttribute('aria-checked')==='true';}

async function api(path,opts){
 opts=opts||{};
 const r=await icFetch('/'+path,Object.assign({cache:'no-store'},opts),opts.timeoutMs||14000);
 const text=await r.text();
 let j=null;
 try{j=text?JSON.parse(text):null;}catch(e){}
 if(!r.ok){
  const msg=(j&&(j.message||j.reason||j.error))||('请求失败 '+r.status);
  const err=new Error(msg);err.status=r.status;err.body=j;throw err;
 }
 return j===null?text:j;
}
function postHeaders(path,headers){
 return api(path,{method:'POST',headers:Object.assign({'X-CPE-Action':'1'},headers||{})});
}
function postJSON(path,obj){
 return api(path,{method:'POST',headers:{'X-CPE-Action':'1','Content-Type':'application/json'},body:JSON.stringify(obj||{})});
}
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

/* ================= 模态框 / 底部选择面板 ================= */
function showModal(opt){
 opt=opt||{};
 return new Promise(resolve=>{
  modalResolve=resolve;
  el('modalTitle').textContent=opt.title||'';
  el('modalText').textContent=opt.text||'';
  const cancel=el('modalCancel'),ok=el('modalOk');
  cancel.hidden=!opt.cancelLabel;
  cancel.textContent=opt.cancelLabel||'取消';
  ok.textContent=opt.okLabel||'确认';
  ok.className='modal-btn '+(opt.danger===false?'primary':'danger');
  el('modalBackdrop').hidden=false;
 });
}
function closeModal(val){
 el('modalBackdrop').hidden=true;
 const r=modalResolve;modalResolve=null;
 if(r)r(!!val);
}
function confirmDialog(title,text,okLabel){
 return showModal({title,text,okLabel:okLabel||'确认',cancelLabel:'取消',danger:true});
}
function alertDialog(title,text){
 return showModal({title,text,okLabel:'知道了',cancelLabel:null,danger:false});
}
function openSheet(title,items,current,cb){
 const wrap=el('sheet');
 wrap.innerHTML='<div class="sheet-handle"></div><div class="sheet-title">'+esc(title)+'</div>'+
  items.map(it=>'<button class="sheet-item'+(String(it.value)===String(current)?' selected':'')+'" data-val="'+esc(it.value)+'">'+
   '<span>'+esc(it.label)+'</span><svg class="check"><use href="#i-check"/></svg></button>').join('');
 wrap.hidden=false;el('sheetBackdrop').hidden=false;
 wrap.querySelectorAll('.sheet-item').forEach(b=>{
  b.addEventListener('click',()=>{const v=b.getAttribute('data-val');closeSheet();if(cb)cb(v);});
 });
}
function closeSheet(){el('sheet').hidden=true;el('sheetBackdrop').hidden=true;}

/* ================= 路由 ================= */
const ROUTES={
 '/home':{page:'page-home',tab:'home'},
 '/home/network':{page:'page-network',tab:'home',title:'网络状态',back:'/home'},
 '/family':{page:'page-family',tab:'family'},
 '/family/details':{page:'page-family-details',tab:'family',title:'连接详情',back:'/family'},
 '/settings':{page:'page-settings',tab:'settings'},
 '/settings/device':{page:'page-device',tab:'settings',title:'设备',back:'/settings'},
 '/settings/network':{page:'page-network',tab:'settings',title:'网络与热点',back:'/settings'},
 '/settings/plan':{page:'page-plan',tab:'settings',title:'流量套餐',back:'/settings'},
 '/settings/display':{page:'page-display',tab:'settings',title:'显示与亮度',back:'/settings'},
 '/settings/charge':{page:'page-charge',tab:'settings',title:'电池与充电',back:'/settings'},
 '/settings/weather':{page:'page-weather',tab:'settings',title:'天气',back:'/settings'},
 '/settings/remote':{page:'page-remote',tab:'settings',title:'远程连接',back:'/settings'},
 '/settings/logs':{page:'page-logs',tab:'settings',title:'日志与诊断',back:'/settings'},
 '/settings/about':{page:'page-about',tab:'settings',title:'关于 PocketCPE',back:'/settings'}
};
function currentRoutePath(){
 let p=(location.hash||'').replace(/^#/,'');
 if(!p||!ROUTES[p])p='/home';
 return p;
}
function navigate(path,replace){
 if(!ROUTES[path])path='/home';
 if(path===currentPath)return;
 if(replace){
  history.replaceState({p6:true,path:path,depth:routeDepth},'', '#'+path);
 }else{
  routeDepth++;
  history.pushState({p6:true,path:path,depth:routeDepth},'', '#'+path);
 }
 renderRoute();
}
function applyRoute(){
 const p=currentRoutePath();
 if(!history.state||!history.state.p6){
  routeDepth=0;lastRenderedDepth=0;
  history.replaceState({p6:true,path:p,depth:0},'', '#'+p);
 }else{
  routeDepth=history.state.depth||0;
  if(history.state.path!==p)history.replaceState({p6:true,path:p,depth:routeDepth},'', '#'+p);
 }
 renderRoute();
}
function renderRoute(){
 const p=currentRoutePath();
 const meta=ROUTES[p];
 const prevPath=currentPath;
 const prevMeta=prevPath&&ROUTES[prevPath]?ROUTES[prevPath]:null;
 const depth=history.state&&history.state.p6?(history.state.depth||0):routeDepth;
 const slideBack=depth<lastRenderedDepth;
 lastRenderedDepth=depth;
 currentPath=p;
 document.querySelectorAll('.page').forEach(pg=>{pg.classList.remove('active','slide-back');});
 const pg=el(meta.page);
 if(pg){pg.classList.add('active');if(slideBack&&pg.classList.contains('subpage'))pg.classList.add('slide-back');}
 if(meta.page==='page-network'){const t=el('page-network-title');if(t)t.textContent=meta.title||'网络状态';}
 // 一级导航选中态与滑动胶囊
 const tabs=['home','family','settings'];
 document.querySelectorAll('.dock-item').forEach(b=>b.classList.toggle('active',b.getAttribute('data-tab')===meta.tab));
 const idx=Math.max(0,tabs.indexOf(meta.tab));
 const ind=el('dockIndicator');if(ind)ind.style.transform='translateX('+(idx*100)+'%)';
 // 离开家庭功能范围：按既有策略释放媒体资源（家庭 ↔ 连接详情内部导航不中断）
 if(prevMeta&&prevMeta.tab==='family'&&meta.tab!=='family'){try{icLeaveFamily();}catch(e){}}
 // 页面级数据与副作用
 if(meta.page==='page-plan'){planDirty=false;fillPlanInputs();updatePlan();}
 if(meta.page==='page-weather'){updateWeather();}
 if(meta.page==='page-display'){updateDisplay();}
 if(meta.page==='page-charge'){updateCharge();}
 if(meta.page==='page-logs'){loadLogs();}
 if(meta.page==='page-network'){refreshStatus(true);}
 if(meta.page==='page-family'||meta.page==='page-family-details'){try{icRenderChrome();}catch(e){}}
 if(prevPath!==p)window.scrollTo(0,0);
 scheduleStatus();
}

/* ================= 状态轮询 ================= */
function statusDelay(){
 if(document.hidden)return STATUS_HIDDEN_MS;
 if(currentPath==='/home/network'||currentPath==='/settings/network')return STATUS_NETWORK_MS;
 if(currentPath==='/settings/charge')return 5000;
 return STATUS_DEFAULT_MS;
}
function scheduleStatus(){
 if(statusTimer)clearTimeout(statusTimer);
 statusTimer=setTimeout(statusLoop,statusDelay());
}
async function statusLoop(){
 if(!document.hidden){try{await refreshStatus(false);}catch(e){}}
 scheduleStatus();
}
async function refreshStatus(force){
 if(statusBusy&&!force)return S;
 const seq=++statusReqSeq;
 statusBusy=true;
 try{
  const x=await api('status',{timeoutMs:12000});
  if(seq!==statusReqSeq)return S; // 忽略过期响应，避免旧状态覆盖刚提交的配置
  S=x;lastOkAt=Date.now();offlineNotified=false;
  updateAll();
  return S;
 }catch(e){
  if(seq!==statusReqSeq)return S;
  if(force||!offlineNotified){
   offlineNotified=true;
   const hs=el('homeOnlineDot');if(hs)hs.className='dot dot-red';
   const ht=el('homeStatusText');if(ht)ht.textContent='离线 · 无法连接红米管理页';
   if(force)toast('连接失败：'+(e.message||'请检查 Tailscale 网络'));
  }
  return S;
 }finally{if(seq===statusReqSeq)statusBusy=false;}
}

function updateAll(){
 if(!S)return;
 updateHome();updateNetwork();updateSettings();updateDevice();updatePlan();updateDisplay();updateCharge();updateWeather();updateRemote();updateMediaStatus();
}

/* ================= 首页 ================= */
function updateHome(){
 const x=S;if(!x)return;
 const title=el('homeTitle');if(title)title.textContent=x.deviceName||'PocketCPE';
 const carrier=carrierLabel(x.carrier||''),nt=(x.netType||'').trim();
 let line='在线';if(carrier)line+=' · '+carrier;if(nt)line+=' '+nt;
 const hs=el('homeOnlineDot');if(hs)hs.className='dot dot-green';
 const ht=el('homeStatusText');if(ht)ht.textContent=line;
 const planGb=x.plan&&x.plan.gb>0?Number(x.plan.gb):0;
 const usedBytes=x.used>=0?Number(x.used):-1;
 const usedGb=usedBytes>=0?usedBytes/1e9:null;
 const remain=planGb>0&&usedGb!==null?Math.max(0,planGb-usedGb):null;
 const remainPct=planGb>0&&remain!==null?pct(remain/planGb*100):null;
 const circle=2*Math.PI*50;
 const fg=el('homeRingFg');
 if(planGb>0&&remain!==null){
  setText('homeRemain',remain.toFixed(2));
  setText('homeUsedPlan','已用 '+(usedGb!==null?usedGb.toFixed(2):'—')+' GB / '+planGb+' GB');
  setText('homeRemainPct',remainPct);
  if(fg){
   fg.style.strokeDashoffset=String(circle*(1-remainPct/100));
   fg.style.stroke=remainPct<=10?'var(--red)':(remainPct<=20?'var(--orange)':'var(--blue)');
  }
  const cap=el('homeRingCaption');if(cap)cap.textContent='剩余';
 }else{
  setText('homeRemain','—');
  setText('homeUsedPlan',usedGb!==null?('未设置套餐 · 已用 '+usedGb.toFixed(2)+' GB'):'未设置套餐');
  setText('homeRemainPct','—');
  if(fg){fg.style.strokeDashoffset=String(circle);fg.style.stroke='var(--blue)';}
  const cap=el('homeRingCaption');if(cap)cap.textContent='未设置';
 }
 setText('homeToday',x.today>=0?(Number(x.today)/1e9).toFixed(2):'—');
 setText('homeBat',x.level>=0?x.level+'%':'—');
 const tempValid=typeof x.temp==='number'&&isFinite(x.temp)&&x.temp>=0;
 setText('homeTemp',tempValid?Math.round(x.temp)+'°C':'—');
 const ch=chargingText(x.charging);
 setText('homePower',(x.plugged?'外部供电':'电池供电')+(ch?' · '+ch:''));
 if(!switchBusy.hotspot)setSwitch(el('swHotspot'),x.ap===13);
 if(!switchBusy.cpe)setSwitch(el('swCpe'),!!(x.mode&&x.mode.active));
 const ns=el('homeNetSummary');
 if(ns){ns.textContent=netSummary(x);ns.className='row-value '+(netSummary(x)==='正常'?'ok':(netSummary(x)==='异常'?'bad':(netSummary(x)==='降级'?'warn':'')));}
}

/* ================= 网络页 ================= */
function updateNetwork(){
 const x=S;if(!x)return;
 const n=x.net||{};
 const hs=x.ap===13;
 setRowVal('netHotspot',x.hotspotUserOff?'已关闭':(hs?'开启':'关闭'),hs&&!x.hotspotUserOff?'ok':'warn');
 setRowVal('netMobile',n.mobile?'已连接':'未连接',n.mobile?'ok':'warn');
 setRowVal('netInternet',n.internetState==='unknown'?'未检测':(n.internet?'在线':'离线'),n.internetState==='unknown'?'':(n.internet?'ok':'bad'));
 setRowVal('netTailscale',n.tailscale?'在线':'离线',n.tailscale?'ok':'bad');
 const rx=Number(x.rxRateMbps),tx=Number(x.txRateMbps);
 setText('netDown',(isFinite(rx)&&rx>=0)?rx.toFixed(2)+' Mbps':'—');
 setText('netUp',(isFinite(tx)&&tx>=0)?tx.toFixed(2)+' Mbps':'—');
 const clients=Number(x.clients);
 const cr=el('netClientsRow');
 if(cr)cr.hidden=!(clients>=0);
 setText('netClients',clients>=0?clients+' 台':'—');
 setText('netUptime',fmtUptime(x.uptimeSec!==undefined?x.uptimeSec:(x.up||0)/1000));
}

/* ================= 设置页 ================= */
function updateSettings(){
 const x=S;if(!x)return;
 setText('setDeviceName',x.deviceName||'PocketCPE');
 setText('setUptime','已运行 '+fmtUptime(x.uptimeSec!==undefined?x.uptimeSec:(x.up||0)/1000));
 const planGb=x.plan&&x.plan.gb>0?x.plan.gb:0;
 setText('setPlanVal',planGb>0?planGb+' GB':'未设置');
 const wx=((x.wallpaper||{}).weather)||{};
 const eff=wx.effective||{};
 const effPlace=eff.available?(eff.place||''):'';
 setText('setWeatherVal',eff.available?placeShort(effPlace):'未定位');
 const d=x.display||{};
 const disp=d.nightAutoOff?'夜间自动':(d.alwaysOnPolicy?'始终常亮':'默认');
 setText('setDisplayVal',disp);
 const sn=el('setNetVal');if(sn)sn.textContent='';
 setText('setRemoteVal',(x.net&&x.net.tailscale)?'Tailscale':'离线');
 const ch=x.charge||{};const ccfg=ch.config||{};const ceff=ch.effective||{};
 setText('setChargeVal',ccfg.enabled?(ceff.label||'已开启'):'原厂管理');
}

/* ================= 设备 / 套餐 / 远程 ================= */
function updateDevice(){
 const x=S;if(!x)return;
 setText('devName',x.deviceName||'PocketCPE');
 setText('devModel',x.model||'—');
 setText('devUptime',fmtUptime(x.uptimeSec!==undefined?x.uptimeSec:(x.up||0)/1000));
 setText('devBat',x.level>=0?x.level+'%':'—');
 const tempValid=typeof x.temp==='number'&&isFinite(x.temp)&&x.temp>=0;
 setText('devTemp',tempValid?Number(x.temp).toFixed(1)+'°C':'—');
 setText('devPower',x.plugged?'外部供电':'电池供电');
 const ch=chargingText(x.charging);
 setText('devCharging',ch||'未知');
}
function fillPlanInputs(){
 if(!S||planDirty)return;
 const gb=S.plan&&S.plan.gb>0?S.plan.gb:'';
 const gi=el('planGbInput'),di=el('planDateInput');
 if(gi&&document.activeElement!==gi)gi.value=gb;
 if(di&&document.activeElement!==di)di.value=(S.plan&&S.plan.date)||S.date||'';
}
function updatePlan(){
 if(!S)return;
 fillPlanInputs();
 const planGb=S.plan&&S.plan.gb>0?Number(S.plan.gb):0;
 const usedGb=S.used>=0?Number(S.used)/1e9:null;
 setText('planUsed',usedGb!==null?usedGb.toFixed(2)+' GB':'—');
 if(planGb>0&&usedGb!==null){
  const remain=Math.max(0,planGb-usedGb);
  const usedPct=Math.max(0,Math.round(usedGb/planGb*100));
  setText('planRemain',remain.toFixed(2)+' GB');
  setText('planPercent',usedPct+'%');
  let alert='正常',cls='ok';
  if(usedGb>=planGb){alert='已超出套餐';cls='bad';}
  else if(usedPct>=80){alert='已使用超过 80%';cls='bad';}
  else if(usedPct>=60){alert='已使用超过 60%';cls='warn';}
  setRowVal('planAlert',alert,cls);
 }else if(planGb>0&&usedGb===null){
  setText('planRemain','—');setText('planPercent','—');setRowVal('planAlert','流量数据不可用','');
 }else{
  setText('planRemain','—');setText('planPercent','—');setText('planAlert','未设置套餐');
 }
}
function updateRemote(){
 const x=S;if(!x)return;
 setRowVal('remoteTailscale',(x.net&&x.net.tailscale)?'在线':'离线',(x.net&&x.net.tailscale)?'ok':'bad');
 setRowVal('remoteHttps',x.https?'已启用 HTTPS':'未启用',''+(x.https?'ok':'warn'));
 setText('remoteHost',location.host||'—');
 setRowVal('remoteGuard',x.guardUserStopped?'用户已停止':((x.ap===13||(x.net&&x.net.hotspot))?'运行中':'检查中'),x.guardUserStopped?'bad':'ok');
}

/* ================= 显示与亮度 ================= */
function updateSliderVisual(slider,valEl,pctVal){
 const p=Math.max(0,Math.min(100,Math.round(pctVal)));
 if(slider){slider.value=String(p);slider.style.setProperty('--pct',p+'%');}
 if(valEl)valEl.textContent=p+'%';
}
function updateDisplay(){
 const x=S;if(!x)return;
 const d=x.display||{};
 const wp=x.wallpaper||{};
 if(!switchBusy.wallpaper){
  const sw=el('swWallpaper');if(sw)setSwitch(sw,!!wp.active);
  const note=el('wpModeNote');
  if(note){
   if(wp.remotePending&&wp.remoteTarget)note.textContent='切换请求已排队：请返回红米应用前台'+(wp.remoteTarget==='enter'?'进入':'退出')+'壁纸模式';
   else note.textContent='';
  }
 }
 if(!switchBusy.alwaysOn){
  const policy=d.alwaysOnPolicy?'always':'default';
  document.querySelectorAll('#segAlwaysOn .seg-item').forEach(b=>b.classList.toggle('active',b.getAttribute('data-policy')===policy));
 }
 if(!switchBusy.nightAuto){
  const sw=el('swNightAuto');if(sw)setSwitch(sw,!!d.nightAutoOff);
 }
 if(!brightnessDragging&&!brightnessBusy&&!brightnessDirty){
  const day=Math.round((Number(d.dayBrightness!==undefined?d.dayBrightness:0.6))*100);
  const night=Math.round((Number(d.nightBrightness!==undefined?d.nightBrightness:0.12))*100);
  updateSliderVisual(el('daySlider'),el('dayBVal'),day);
  updateSliderVisual(el('nightSlider'),el('nightBVal'),night);
 }
 const note=el('displayNote');
 if(note){
  if(d.displayPolicy==='night_soft_sleep')note.textContent='当前处于夜间自动软熄屏时段（00:00–06:00）';
  else if(!x.plugged)note.textContent='当前为电池供电：已执行断电保护';
  else note.textContent='';
 }
}
function beginBrightnessDrag(e){
 if(brightnessBusy)return;
 brightnessDragging=true;
}
function onBrightnessInput(which){
 const slider=el(which==='day'?'daySlider':'nightSlider');
 const val=el(which==='day'?'dayBVal':'nightBVal');
 if(!slider)return;
 slider.style.setProperty('--pct',slider.value+'%');
 if(val)val.textContent=slider.value+'%';
 brightnessDirty=true;
 if(brightnessTimer)clearTimeout(brightnessTimer);
 if(!brightnessDragging)brightnessTimer=setTimeout(()=>{commitBrightness();},280);
}
function endBrightnessDrag(){
 brightnessDragging=false;
 if(brightnessDirty){if(brightnessTimer)clearTimeout(brightnessTimer);commitBrightness();}
}
async function commitBrightness(){
 if(brightnessBusy){if(brightnessTimer)clearTimeout(brightnessTimer);brightnessTimer=setTimeout(()=>{commitBrightness();},260);return;}
 if(!brightnessDirty)return;
 brightnessDirty=false;
 brightnessBusy=true;
 const day=Number(el('daySlider').value)/100;
 const night=Number(el('nightSlider').value)/100;
 let ok=false;
 try{
  const j=await postHeaders('display',{
   'X-Day-Brightness':day.toFixed(2),
   'X-Night-Brightness':night.toFixed(2)
  });
  if(j){S=Object.assign({},S,j,{display:Object.assign({},(S&&S.display)||{},{
   dayBrightness:j.dayBrightness,nightBrightness:j.nightBrightness,alwaysOnPolicy:j.alwaysOnPolicy,nightAutoOff:j.nightAutoOff,
   displayPolicy:j.displayPolicy,screenMode:j.screenMode,screenModeLabel:j.screenModeLabel,night:j.night
  })});}
  ok=true;
 }catch(e){
  toast('亮度保存失败：'+e.message);
 }finally{
  brightnessBusy=false;
  if(brightnessDirty){brightnessTimer=setTimeout(()=>{commitBrightness();},0);}
  else if(S)updateDisplay();
  if(!ok)refreshStatus(true);
 }
}

/* ================= 电池与充电（P7.2） ================= */
function chargeStateClass(state){
 if(state==='NORMAL_CHARGING')return 'ok';
 if(state==='PAUSED')return 'blue';
 if(state==='ERROR_RECOVERING'||state==='FAULT_LOCKED')return 'bad';
 if(state==='WAITING_POWER'||state==='NOT_AUTHORIZED'||state==='NOT_CPE')return 'warn';
 return '';
}
function updateCharge(){
 const x=S;if(!x)return;
 const ch=x.charge||{};
 const b=ch.battery||{};
 const cfg=ch.config||{};
 const eff=ch.effective||{};
 const perm=ch.permission||{};
 const hasLevel=typeof b.level==='number'&&b.level>=0;
 setText('chargeLevel',hasLevel?b.level+'%':'—');
 const tempValid=typeof b.tempC==='number'&&isFinite(b.tempC);
 setText('chargeTemp',tempValid?Number(b.tempC).toFixed(1)+'°C':'—');
 const curValid=typeof b.currentMA==='number'&&isFinite(b.currentMA);
 if(curValid){
  const v=Number(b.currentMA);
  const dir=Math.abs(v)<0.5?'接近零':(v>0?'充电':'放电');
  setText('chargeCurrent',(v>0?'+':'')+v.toFixed(1)+' mA · '+dir);
 }else setText('chargeCurrent','—');
 const voltValid=typeof b.voltageV==='number'&&isFinite(b.voltageV);
 setText('chargeVoltage',voltValid?Number(b.voltageV).toFixed(3)+' V':'—');
 setText('chargeExternal',b.externalPower?'已连接外部电源':'未连接外部电源');
 setText('chargeStatus',b.chargingStatusLabel||chargingText(b.chargingStatus)||'未知');
 if(!switchBusy.charge){
  const sw=el('swCharge');if(sw)setSwitch(sw,!!cfg.enabled);
 }
 const sl=el('chargeStatusLabel');
 if(sl){sl.textContent=eff.label||'原厂充电管理';sl.className='row-value'+(chargeStateClass(eff.state)?' '+chargeStateClass(eff.state):'');}
 setText('chargeConfigState',cfg.enabled?'已开启（仅 CPE 模式生效）':'已关闭');
 setText('chargeEffectiveState',eff.label||'—');
 setText('chargeCpeState',(x.mode&&x.mode.active)?'已启用':'未启用');
 const pm=el('chargePermission');
 if(pm){pm.textContent=perm.label||'—';pm.className='row-value'+(perm.status==='available'?' ok':(perm.status==='unsupported'?' bad':(perm.status==='unavailable'?' warn':'')));}
 const note=el('chargeErrorNote');
 if(note){
  const d=eff.detail||'';
  note.textContent=(!eff.locked&&d&&d!==(eff.label||''))?d:'';
  note.className='action-note pad-x'+(eff.state==='ERROR_RECOVERING'||eff.state==='FAULT_LOCKED'?' bad':(eff.state==='NOT_AUTHORIZED'||eff.state==='NOT_CPE'?' warn':''));
 }
 const lockSec=el('chargeLockSection');
 if(lockSec){
  const locked=!!eff.locked;
  lockSec.hidden=!locked;
  if(locked){
   setText('chargeLockFault',eff.lockedFaultLabel||eff.lockedFault||'未知故障');
   const relEl=el('chargeLockRelease');
   if(relEl){
    relEl.textContent=eff.releasePending?'未确认，正在重试':'已确认恢复原厂';
    relEl.className='row-value '+(eff.releasePending?'bad':'ok');
   }
   setText('chargeLockReason',eff.lockedReason||eff.detail||'安全故障已锁定，须人工确认异常消除后复位。');
   const rb=el('btnChargeReset');
   if(rb){
    rb.disabled=!eff.canReset||!!eff.releasePending;
    rb.textContent=eff.releasePending?'等待原厂恢复确认…':(eff.canReset?'复位故障锁定':'异常未消除，暂不可复位');
   }
  }
 }
}
async function onChargeReset(){
 const rb=el('btnChargeReset');
 if(!rb||rb.disabled)return;
 rb.disabled=true;
 try{
  const j=await postJSON('charge/reset',{confirm:true});
  if(j&&j.charge)S.charge=j.charge;
  if(!j||j.ok!==true)throw Error((j&&(j.message||j.error))||'复位失败');
  toast('已解除安全故障锁定');
 }catch(e){
  toast('复位失败：'+e.message,3200);
 }finally{
  if(S){updateCharge();updateSettings();}
 }
}
async function onChargeSwitch(){
 if(switchBusy.charge||!S)return;
 const sw=el('swCharge');
 const cur=!!(S.charge&&S.charge.config&&S.charge.config.enabled);
 const target=!cur;
 switchBusy.charge=true;sw.classList.add('busy');setSwitch(sw,target);
 try{
  const j=await postJSON('charge',{enabled:target});
  if(!j||j.ok!==true||!j.charge||!j.charge.config||!!j.charge.config.enabled!==target)throw Error((j&&(j.message||j.error))||'保存失败');
  S.charge=j.charge;
  const eff=j.charge.effective||{};
  if(target&&!eff.active)toast('已保存开启；当前状态：'+(eff.label||'未生效'),3200);
  else toast(target?'智能充电保护已开启':'智能充电保护已关闭');
 }catch(e){
  setSwitch(sw,cur);
  toast('智能充电保护设置失败：'+e.message);
  try{await refreshStatus(true);}catch(_){}
 }finally{
  switchBusy.charge=false;if(sw)sw.classList.remove('busy');
  if(S){updateCharge();updateSettings();}
 }
}

/* ================= 天气页 ================= */
function weatherStateText(x,manualMode){
 const wx=((x.wallpaper||{}).weather)||{};
 const auto=wx.auto||{},man=wx.manual||{};
 const msgs=[];
 if(manualMode&&!man.configured)msgs.push('尚未选择手动城市');
 if(!manualMode&&!auto.available)msgs.push('自动定位尚未完成');
 if(wx.permission==='denied')msgs.push('未授权粗略位置，请在红米本机授权');
 if(auto.lastError)msgs.push('定位失败：'+auto.lastError);
 if(wx.weatherError)msgs.push('天气失败：'+wx.weatherError);
 if(wx.relocatePending)msgs.push('定位请求排队中，等待红米应用返回前台');
 if(wx.refreshPending)msgs.push('天气刷新排队中，等待红米应用返回前台');
 return msgs.length?msgs.join('；'):'正常';
}
function updateWeather(){
 const x=S;if(!x)return;
 const wx=((x.wallpaper||{}).weather)||{};
 const auto=wx.auto||{},man=wx.manual||{},eff=wx.effective||{};
 const mode=wpPickingManual?'manual':(wx.mode==='manual'?'manual':'auto');
 document.querySelectorAll('#wpModeSeg .seg-item').forEach(b=>b.classList.toggle('active',b.getAttribute('data-wp-mode')===mode));
 const autoPanel=el('wpAutoPanel'),manPanel=el('wpManualPanel'),common=el('wpCommonActions'),refresh2=el('wpRefreshWeatherBtn2');
 if(autoPanel)autoPanel.hidden=mode!=='auto';
 if(manPanel)manPanel.hidden=mode!=='manual';
 if(common)common.hidden=mode!=='manual';
 if(refresh2)refresh2.hidden=mode!=='manual';
 setText('wpAutoPlace',auto.available?(auto.place||'已定位'):'尚未定位');
 setText('wpAutoSource',auto.available?(auto.source||'—'):'—');
 setText('wpAutoAt',fmtTimeFull(auto.locatedAt));
 setText('wpWeatherAt',fmtTimeFull(wx.weatherUpdatedAt));
 setText('wpWeatherAt2',fmtTimeFull(wx.weatherUpdatedAt));
 const wtext=wx.weatherText||'天气暂缺';
 setText('wpCurrentWeather',wtext);
 setText('wpCurrentWeather2',wtext);
 setText('wpStatus',weatherStateText(x,false));
 setText('wpStatus2',weatherStateText(x,true));
 setText('wpManualPlace',man.configured?(man.place||(Number(man.lat).toFixed(4)+', '+Number(man.lon).toFixed(4))):'未设置');
 // 自动模式下不允许手动覆盖；仅在手动面板展示搜索结果
 if(mode!=='manual'&&el('wpSearchResults'))el('wpSearchResults').innerHTML='';
}
async function wpSetMode(mode){
 try{
  if(mode==='auto'){
   wpPickingManual=false;
   const j=await postJSON('wallpaper/weather',{mode:'auto'});
   if(j&&j.ok===false)throw Error(j.message||j.error||'切换失败');
   toast('已切换为自动定位');
  }else{
   const man=(((S&&S.wallpaper)||{}).weather||{}).manual||{};
   if(!man.configured||wpPickingManual){
    wpPickingManual=true;updateWeather();
    const s=el('wpSearch');if(s)setTimeout(()=>{try{s.focus();}catch(e){}},120);
    toast('请先搜索并选择中文城市');
    return;
   }
   wpPickingManual=false;
   const j=await postJSON('wallpaper/weather',{mode:'manual',lat:man.lat,lon:man.lon,place:man.place||''});
   if(j&&j.ok===false)throw Error(j.message||j.error||'切换失败');
   toast('已切换为手动城市');
  }
  await refreshStatus(true);
 }catch(e){toast('切换失败：'+e.message);await refreshStatus(true);}
}
async function wpRelocate(){
 const b=el('wpRelocateBtn');if(b)b.disabled=true;
 try{
  const j=await postJSON('wallpaper/weather',{action:'relocate'});
  const msg=j.message||(j.ok?'已提交重新定位请求':'重新定位失败');
  setText('wpActionNote',msg);toast(msg);
  setTimeout(()=>{refreshStatus(true);},1800);
 }catch(e){setText('wpActionNote','重新定位请求失败：'+e.message);toast('重新定位失败：'+e.message);}
 finally{if(b)b.disabled=false;}
}
async function wpRefreshWeather(){
 try{
  const j=await postJSON('wallpaper/weather',{action:'refreshWeather'});
  const msg=j.message||(j.ok?'已提交刷新天气请求':'刷新失败');
  setText('wpActionNote',msg);toast(msg);
  setTimeout(()=>{refreshStatus(true);},1500);
 }catch(e){toast('刷新天气失败：'+e.message);}
}
async function wpSearchCity(){
 const q=(el('wpSearch').value||'').trim();
 const box=el('wpSearchResults');
 if(!q){if(box)box.innerHTML='<div class="action-note">请输入中文城市名称</div>';return;}
 if(box)box.innerHTML='<div class="action-note">搜索中…</div>';
 const btn=el('wpSearchBtn');if(btn)btn.disabled=true;
 try{
  const j=await postJSON('wallpaper/geocode',{q:q});
  if(j.ok===false)throw Error(j.error||'搜索失败');
  wpResults=j.results||[];
  if(!wpResults.length){box.innerHTML='<div class="action-note">未找到匹配城市</div>';return;}
  box.innerHTML=wpResults.map((p,i)=>'<button class="result-item" data-wp-result="'+i+'"><span><b>'+esc(p.display||p.name||'')+'</b><small>'+
   esc([p.admin1,p.country].filter(Boolean).join(' · '))+'</small></span><span class="pick">选择</span></button>').join('');
  box.querySelectorAll('[data-wp-result]').forEach(b=>b.addEventListener('click',()=>wpSelectCity(Number(b.getAttribute('data-wp-result')))));
  setText('wpManualNote','点击城市即可保存为手动指定城市；自动定位不会覆盖。');
 }catch(e){
  box.innerHTML='<div class="action-note bad">'+esc(e.message)+'</div>';
 }finally{if(btn)btn.disabled=false;}
}
async function wpSelectCity(i){
 const p=wpResults[i];if(!p)return;
 try{
  const j=await postJSON('wallpaper/weather',{mode:'manual',lat:p.lat,lon:p.lon,place:p.display||p.name||''});
  if(j&&j.ok===false)throw Error(j.message||j.error||'保存失败');
  wpPickingManual=false;
  setText('wpManualNote','已保存手动城市：'+(p.display||p.name||''));
  toast('已切换为手动城市');
  await refreshStatus(true);
 }catch(e){setText('wpManualNote','保存失败：'+e.message);toast('保存失败：'+e.message);}
}

/* ================= 日志 ================= */
async function loadLogs(){
 const pre=el('logs');if(!pre)return;
 try{
  const txt=await api('logs',{timeoutMs:12000});
  pre.textContent=(typeof txt==='string'&&txt.trim())?txt:'（无日志）';
  pre.scrollTop=pre.scrollHeight;logsLoaded=true;
 }catch(e){pre.textContent='读取失败：'+e.message;}
}

/* ================= 家庭媒体 UI 状态渲染 ================= */
function icRenderChrome(){
 try{
  const st=el('icState');
  const stateText=st?st.textContent:'未连接';
  const active=!!icSid||!!icStarting;
  const connected=!!(icSid&&icPc&&icPc.connectionState==='connected'&&(icPc.iceConnectionState==='connected'||icPc.iceConnectionState==='completed'));
  const connecting=!!(icSid&&icPc&&(icPc.connectionState==='connecting'||icPc.iceConnectionState==='checking'||stateText.indexOf('连接中')>=0||stateText.indexOf('等待')>=0||stateText.indexOf('重连')>=0||stateText.indexOf('重试')>=0));
  const failed=stateText.indexOf('连接失败')>=0||stateText.indexOf('已失效')>=0;
  const videoMode=typeof icVideoMode==='function'&&icVideoMode();
  const audioMode=typeof icAudioMode==='function'&&icAudioMode();
  const voiceOrCamOff=!!(icSid&&(icMode==='voice'||(icMode==='video'&&!icVideoOn)));
  const ph=el('icPlaceholder');
  if(ph){
   const showPh=(!icSid&&!icStarting)||voiceOrCamOff;
   ph.hidden=!showPh;
   if(showPh){
    const title=ph.querySelector('.placeholder-title'),sub=ph.querySelector('.placeholder-sub'),row=el('icEntryRow'),icon=ph.querySelector('.placeholder-icon use');
    if(voiceOrCamOff){
     if(title)title.textContent=icMode==='voice'?'语音通话中':(icSid?'视频已关闭':'客厅摄像头');
     if(sub)sub.textContent=icMode==='voice'?'仅语音通话 · 可使用麦克风与声音控制':(icSid?'声音仍在通话，可点击摄像头重新开启视频':'未建立会话');
     if(row)row.hidden=true;
     if(icon)icon.setAttribute('href',icMode==='video'?'#i-camera-off':'#i-mic');
    }else{
     if(title)title.textContent='客厅摄像头';
     if(sub)sub.textContent='未建立会话';
     if(row)row.hidden=false;
     if(icon)icon.setAttribute('href','#i-camera');
    }
   }
  }
  const live=el('icLive');
  if(live)live.hidden=!(icSid&&connected&&videoMode&&icVideoOn);
  const fs=el('icFullscreenBtn');
  if(fs)fs.hidden=!(icSid&&videoMode);
  const vt=el('icVideoBtn');
  // P6.2：红米摄像头在 VIDEO 固定开启、VIEW 保持只读查看；iPhone 摄像头由底部摄像头按钮控制
  if(vt)vt.hidden=true;
  const controls=el('icCallControls');
  if(controls)controls.hidden=!icSid;
  const wrapSound=el('icWrapSound'),wrapMic=el('icWrapMic'),wrapCam=el('icWrapCam'),wrapFlip=el('icWrapFlip');
  if(wrapSound)wrapSound.hidden=!(icSid&&icPlaysRemoteAudio());
  if(wrapMic)wrapMic.hidden=!(icSid&&audioMode);
  if(wrapCam)wrapCam.hidden=!(icSid&&icMode==='video');
  if(wrapFlip)wrapFlip.hidden=!(icSid&&icMode==='video');
  const qrow=el('icQualityRow');if(qrow)qrow.hidden=!!(icSid&&icMode==='voice');
  const overlay=el('icStateOverlay');
  if(overlay){
   const showOverlay=!!(active&&!connected&&!voiceOrCamOff&&stateText&&stateText!=='未连接'&&stateText!=='已挂断'&&stateText!=='已结束');
   overlay.hidden=!showOverlay;
   if(showOverlay)overlay.textContent=stateText;
  }
  const sub=el('icFamilySub'),dot=el('familyDot');
  let subText='客厅 · 待机',dotCls='dot';
  if(icSid||icStarting){
   if(failed){subText='客厅 · 连接失败';dotCls='dot dot-red';}
   else if(connecting){subText='客厅 · '+(stateText.indexOf('重连')>=0?'重连中':'连接中');dotCls='dot dot-orange';}
   else if(connected){
    subText='客厅 · '+(icMode==='video'?'视频通话':(icMode==='voice'?'语音通话':'实时查看'));dotCls='dot dot-green';
   }else if(icStarting){subText='客厅 · 连接中';dotCls='dot dot-orange';}
   else{subText='客厅 · '+stateText;dotCls='dot dot-orange';}
  }else if(stateText&&stateText!=='未连接'&&stateText!=='已挂断'&&stateText!=='已结束'){
   const isFail=stateText.indexOf('连接失败')>=0;
   subText='客厅 · '+(isFail?'连接失败':stateText);dotCls='dot '+(isFail?'dot-red':'dot-orange');
  }
  if(sub)sub.textContent=subText;
  if(dot)dot.className=dotCls;
  const conn=el('icConnBanner');
  if(conn&&!icSid&&!icReconnect.active&&stateText.indexOf('连接失败')===0)conn.textContent=stateText;
  else if(conn&&(icStarting||(icSid&&connected))&&stateText.indexOf('连接失败')!==0&&!icReconnect.active)conn.textContent='';
 }catch(e){}
}
function updateMediaStatus(){
 const x=S;if(!x)return;
 if(window.P6_MEDIA&&typeof icMergeCapabilities==='function')icMergeCapabilities(x.capabilities||null);
 const hints=[];
 if(!x.https)hints.push('当前为 HTTP：Safari 的麦克风/摄像头需要 HTTPS 安全上下文');
 if(!x.intercomEnabled)hints.push('红米本机未开启家庭对讲（请在设备待机界面长按菜单开启）');
 if(!window.isSecureContext)hints.push('浏览器当前非安全上下文');
 const b=el('icBanner');
 if(b){b.textContent=hints.join('；');b.className=hints.length?'hint-banner warnc':'hint-banner';}
 icRenderChrome();
}

/* ================= 事件绑定 ================= */
function bindEvents(){
 // Dock 三个一级入口
 document.querySelectorAll('.dock-item').forEach(b=>{
  b.addEventListener('click',()=>navigate('/'+b.getAttribute('data-tab')));
 });
 // 二级页返回按钮
 document.querySelectorAll('[data-back]').forEach(b=>{
  b.addEventListener('click',()=>{
   if(routeDepth>0){history.back();}
   else{const m=ROUTES[currentPath];navigate(m&&m.back?m.back:'/home',true);}
  });
 });
 // 链接行
 const nav=(id,p)=>el(id)&&el(id).addEventListener('click',()=>navigate(p));
 nav('rowNetwork','/home/network');
 nav('rowDevice','/settings/device');
 nav('rowSetNetwork','/settings/network');
 nav('rowSetPlan','/settings/plan');
 nav('rowSetDisplay','/settings/display');
 nav('rowSetCharge','/settings/charge');
 nav('rowSetWeather','/settings/weather');
 nav('rowSetRemote','/settings/remote');
 nav('rowSetLogs','/settings/logs');
 nav('rowSetAbout','/settings/about');
 nav('rowFamilyDetails','/family/details');

 // 模态与面板
 el('modalCancel').addEventListener('click',()=>closeModal(false));
 el('modalOk').addEventListener('click',()=>closeModal(true));
 el('modalBackdrop').addEventListener('click',e=>{if(e.target===el('modalBackdrop'))closeModal(false);});
 el('sheetBackdrop').addEventListener('click',closeSheet);

 // 首页开关
 el('swHotspot').addEventListener('click',onHotspotSwitch);
 el('swCpe').addEventListener('click',onCpeSwitch);
 el('netRestoreBtn').addEventListener('click',onRestoreHotspot);

 // 显示与亮度
 el('swWallpaper').addEventListener('click',onWallpaperSwitch);
 // 电池与充电
 el('swCharge').addEventListener('click',onChargeSwitch);
 const btnChargeReset=el('btnChargeReset');if(btnChargeReset)btnChargeReset.addEventListener('click',onChargeReset);
 document.querySelectorAll('#segAlwaysOn .seg-item').forEach(b=>b.addEventListener('click',()=>onAlwaysOnPolicy(b.getAttribute('data-policy'))));
 el('swNightAuto').addEventListener('click',onNightAutoSwitch);
 const dayS=el('daySlider'),nightS=el('nightSlider');
 [dayS,nightS].forEach(s=>{
  if(!s)return;
  s.addEventListener('pointerdown',beginBrightnessDrag);
  s.addEventListener('touchstart',beginBrightnessDrag,{passive:true});
  s.addEventListener('input',()=>onBrightnessInput(s===dayS?'day':'night'));
  s.addEventListener('change',()=>{brightnessDragging=false;commitBrightness();});
  s.addEventListener('pointerup',endBrightnessDrag);
  s.addEventListener('pointercancel',endBrightnessDrag);
  s.addEventListener('touchend',endBrightnessDrag,{passive:true});
 });
 // 套餐
 el('planGbInput').addEventListener('input',()=>{planDirty=true;});
 el('planDateInput').addEventListener('input',()=>{planDirty=true;});
 el('planSaveBtn').addEventListener('click',onSavePlan);
 // 天气
 document.querySelectorAll('#wpModeSeg .seg-item').forEach(b=>b.addEventListener('click',()=>wpSetMode(b.getAttribute('data-wp-mode'))));
 el('wpRelocateBtn').addEventListener('click',wpRelocate);
 el('wpRefreshWeatherBtn').addEventListener('click',wpRefreshWeather);
 el('wpRefreshWeatherBtn2').addEventListener('click',wpRefreshWeather);
 el('wpSearchBtn').addEventListener('click',wpSearchCity);
 el('wpSearch').addEventListener('keydown',e=>{if(e.key==='Enter'){e.preventDefault();wpSearchCity();}});
 // 日志
 el('logsRefreshBtn').addEventListener('click',loadLogs);
 // 家庭媒体入口与控件
 document.querySelectorAll('[data-ic-start]').forEach(b=>b.addEventListener('click',()=>startIntercom(b.getAttribute('data-ic-start'))));
 el('icSoundBtn').addEventListener('click',()=>{if(!icSid)return;icToggleLocalMute();});
 el('icMicBtn').addEventListener('click',()=>{if(!icSid)return;icToggleMute();});
 el('icCameraBtn').addEventListener('click',()=>{if(!icSid||icMode!=='video')return;icToggleCamera();});
 el('icFlipBtn').addEventListener('click',()=>{if(!icSid||icMode!=='video')return;icFlipCamera();});
 el('icHangupBtn').addEventListener('click',()=>{try{icStop();}catch(e){}toast('已挂断');});
 el('icVideoBtn').addEventListener('click',()=>{if(!icSid)return;icToggleVideo();});
 el('icFullscreenBtn').addEventListener('click',icFullscreen);
 el('icQualityRow').addEventListener('click',openQualitySheet);
 el('icQualitySel').addEventListener('change',e=>{icSetQuality(e.target.value);});
 el('icCopyBtn').addEventListener('click',()=>{try{icCopyReport();}catch(e){}});
 // 顶部返回键（iOS PWA 场景）
 window.addEventListener('popstate',applyRoute);
 window.addEventListener('hashchange',()=>{if(currentRoutePath()!==currentPath)applyRoute();});
 document.addEventListener('visibilitychange',()=>{
  if(!document.hidden){refreshStatus(false);scheduleStatus();}
  else{scheduleStatus();}
 });
}
function startIntercom(mode){
 if(S&&S.intercomEnabled===false){toast('红米本机未开启家庭对讲，请先在设备待机界面长按菜单开启');return;}
 if(icStarting)return;
 const map={view:'实时查看',video:'视频通话',voice:'纯语音'};
 toast('正在发起'+(map[mode]||'会话')+'…',1500);
 try{icStart(mode);}catch(e){toast('发起失败：'+(e.message||e));}
}
function openQualitySheet(){
 if(!icSid){toast('建立会话后可选择画质');return;}
 if(icMode==='voice'){toast('纯语音模式不适用画质选择');return;}
 const items=[{value:'auto',label:'自动'},{value:'1',label:'流畅'},{value:'2',label:'标清'},{value:'3',label:'清晰'},{value:'4',label:'高清'}];
 const cur=icQualityMode==='manual'?String(icQualityCap):'auto';
 openSheet('画质',items,cur,v=>{icSetQuality(v);});
}

/* ================= 首页/网络控制（真实状态校验 + 二次确认） ================= */
async function onHotspotSwitch(){
 if(switchBusy.hotspot||!S)return;
 const sw=el('swHotspot');
 const cur=!!S.ap&&S.ap===13;
 const target=!cur;
 if(!target){
  const ok=await confirmDialog('关闭个人热点？','关闭后已连接的设备将断开网络。可稍后在本页或红米本机重新开启。','关闭热点');
  if(!ok)return;
 }
 switchBusy.hotspot=true;sw.classList.add('busy');setSwitch(sw,target);
 try{
  const r=await postHeaders('hotspot',{'X-Hotspot':target?'on':'off'});
  if(r&&r.ok===false)throw Error(r.message||r.error||'请求失败');
  let matched=false;
  for(let i=0;i<9;i++){
   await sleep(700);
   await refreshStatus(true);
   if(S){
    if(target&&S.ap===13&&!S.hotspotUserOff){matched=true;break;}
    if(!target&&(S.ap!==13||S.hotspotUserOff)){matched=true;break;}
   }
  }
  if(!matched)throw Error(target?'热点尚未开启，请检查系统热点状态':'热点尚未关闭，请稍后重试');
  toast(target?'个人热点已开启':'个人热点已关闭');
 }catch(e){
  toast('个人热点操作失败：'+e.message);
  setSwitch(sw,cur);
  await refreshStatus(true);
 }finally{
  switchBusy.hotspot=false;sw.classList.remove('busy');
  if(S)updateHome();
 }
}
async function onCpeSwitch(){
 if(switchBusy.cpe||!S)return;
 const sw=el('swCpe');
 const cur=!!(S.mode&&S.mode.active);
 const target=!cur;
 if(!target){
  const ok=await confirmDialog('退出 CPE 模式？','退出后将恢复设备原有网络与系统设置，可能造成热点或远程连接暂时中断。','退出 CPE');
  if(!ok)return;
 }
 switchBusy.cpe=true;sw.classList.add('busy');setSwitch(sw,target);
 try{
  const r=await postHeaders('mode',{'X-Mode':target?'enter':'exit'});
  if(!r||r.ok===false||r.result==='FAILED')throw Error('模式切换失败');
  await refreshStatus(true);
  if(S&&!!(S.mode&&S.mode.active)!==target)throw Error('模式状态与请求不一致');
  toast(target?'已进入 CPE 模式':'已退出 CPE 模式');
 }catch(e){
  toast('CPE 模式切换失败：'+e.message);
  setSwitch(sw,cur);
  await refreshStatus(true);
 }finally{
  switchBusy.cpe=false;sw.classList.remove('busy');
  if(S)updateHome();
 }
}
async function onRestoreHotspot(){
 const btn=el('netRestoreBtn');if(btn)btn.disabled=true;
 try{
  const r=await postHeaders('restore');
  toast((r&&r.note)||'已请求检查并恢复热点');
  setTimeout(()=>{refreshStatus(true);},1500);
 }catch(e){toast('恢复请求失败：'+e.message);}
 finally{if(btn)btn.disabled=false;}
}

/* ================= 显示与亮度控制 ================= */
async function onWallpaperSwitch(){
 if(switchBusy.wallpaper||!S)return;
 const sw=el('swWallpaper');
 const cur=!!(S.wallpaper&&S.wallpaper.active);
 const target=!cur;
 switchBusy.wallpaper=true;sw.classList.add('busy');setSwitch(sw,target);
 try{
  const j=await postJSON('wallpaper/mode',{active:target});
  if(j&&j.ok===true&&j.active===target){
   if(S.wallpaper)S.wallpaper.active=target;
   if(S.wallpaper){S.wallpaper.remotePending=false;S.wallpaper.remoteTarget='';}
   updateDisplay();
   switchBusy.wallpaper=false;sw.classList.remove('busy');
   toast(j.message||(target?'已进入壁纸模式':'已退出壁纸模式'));
  }else{
   setSwitch(sw,cur);
   switchBusy.wallpaper=false;sw.classList.remove('busy');
   const msg=(j&&j.message)||('无法立即切换壁纸模式；'+(target?'请返回红米应用前台':'请稍后重试'));
   await alertDialog('需要回到红米前台',msg);
  }
 }catch(e){
  setSwitch(sw,cur);
  switchBusy.wallpaper=false;sw.classList.remove('busy');
  await alertDialog('切换失败',e.message||'请求失败');
 }finally{
  switchBusy.wallpaper=false;sw.classList.remove('busy');
  if(S)updateDisplay();
  refreshStatus(true);
 }
}
async function onAlwaysOnPolicy(policy){
 if(switchBusy.alwaysOn||!S)return;
 const target=policy==='always';
 const d=S.display||{};
 if(!!d.alwaysOnPolicy===target){updateDisplay();return;}
 switchBusy.alwaysOn=true;
 const prev=d.alwaysOnPolicy;
 document.querySelectorAll('#segAlwaysOn .seg-item').forEach(b=>b.classList.toggle('active',b.getAttribute('data-policy')===policy));
 try{
  const j=await postHeaders('display',{'X-Always-On':target?'true':'false'});
  if(j){S=Object.assign({},S,j,{display:Object.assign({},S.display||{},{
   alwaysOnPolicy:j.alwaysOnPolicy,nightAutoOff:j.nightAutoOff,displayPolicy:j.displayPolicy,dayBrightness:j.dayBrightness,nightBrightness:j.nightBrightness,
   screenMode:j.screenMode,screenModeLabel:j.screenModeLabel,night:j.night
  })});}
  toast(target?'亮屏策略：始终常亮':'亮屏策略：默认');
 }catch(e){
  toast('保存亮屏策略失败：'+e.message);
  document.querySelectorAll('#segAlwaysOn .seg-item').forEach(b=>b.classList.toggle('active',(b.getAttribute('data-policy')==='always')===prev));
 }finally{
  switchBusy.alwaysOn=false;if(S)updateDisplay();
  refreshStatus(true);
 }
}
async function onNightAutoSwitch(){
 if(switchBusy.nightAuto||!S)return;
 const sw=el('swNightAuto');
 const d=S.display||{};
 const cur=!!d.nightAutoOff;
 const target=!cur;
 switchBusy.nightAuto=true;sw.classList.add('busy');setSwitch(sw,target);
 try{
  const j=await postHeaders('display',{'X-Night-Auto-Off':target?'true':'false'});
  if(j){S=Object.assign({},S,j,{display:Object.assign({},S.display||{},{
   alwaysOnPolicy:j.alwaysOnPolicy,nightAutoOff:j.nightAutoOff,displayPolicy:j.displayPolicy,dayBrightness:j.dayBrightness,nightBrightness:j.nightBrightness,
   screenMode:j.screenMode,screenModeLabel:j.screenModeLabel,night:j.night
  })});}
  toast(target?'夜间自动软熄屏已开启':'夜间自动软熄屏已关闭');
 }catch(e){
  toast('保存夜间自动软熄屏失败：'+e.message);
  setSwitch(sw,cur);
 }finally{
  switchBusy.nightAuto=false;sw.classList.remove('busy');if(S)updateDisplay();
  refreshStatus(true);
 }
}

/* ================= 套餐保存 ================= */
async function onSavePlan(){
 const btn=el('planSaveBtn');if(btn)btn.disabled=true;
 const gb=(el('planGbInput').value||'').trim();
 const date=(el('planDateInput').value||'').trim();
 try{
  const r=await postHeaders('plan',{'X-GB':gb,'X-Date':date});
  if(!r||!r.ok){setText('planMsg','请检查额度和起始日期（额度需为大于 0 的数字）','action-note bad');toast('套餐保存失败，请检查输入');return;}
  planDirty=false;
  setText('planMsg','套餐已保存','action-note ok');
  toast('流量套餐已保存');
  await refreshStatus(true);
 }catch(e){setText('planMsg','保存失败：'+e.message,'action-note bad');toast('保存失败：'+e.message);}
 finally{if(btn)btn.disabled=false;}
}

/* ================= 初始化 ================= */
async function initApp(){
 bindEvents();
 applyRoute();
 await refreshStatus(true);
 scheduleStatus();
}
initApp();
