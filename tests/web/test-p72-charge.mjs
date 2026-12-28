// P7.2 电池与充电 Web 页面离线 Mock 测试与截图：本地 HTTP 服务 + Mock 充电状态，
// 不连接红米、不写任何真实充电节点、不发起真实音视频会话、不访问摄像头/麦克风/扬声器。
import { chromium } from './node_modules/playwright-core/index.mjs';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const DIR=path.dirname(fileURLToPath(import.meta.url));
const ROOT=path.resolve(DIR,'../..');
const ASSETS=path.join(ROOT,'P3','src','assets');
const SHOTS=path.join(ROOT,'P7','screenshots');
const VERIFY=path.join(ROOT,'P7','verify');
fs.mkdirSync(SHOTS,{recursive:true});fs.mkdirSync(VERIFY,{recursive:true});
const baseStatus=JSON.parse(fs.readFileSync(path.join(ROOT,'P6','verify','p61-final-status.json'),'utf8'));
const results={startedAt:new Date().toISOString(),checks:{},screenshots:[],requests:[],errors:[],consoleErrors:[],pageErrors:[]};
function rec(k,v){results.checks[k]=v;console.log('RESULT',k,JSON.stringify(v).slice(0,1200));}
function assert(c,m){if(!c)throw new Error('ASSERT: '+m);}
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

const mock={
 enabled:false,modeActive:false,authorized:true,unsupported:false,
 level:86,tempC:31.0,currentMA:204.9,voltageV:4.315,externalPower:true,chargingStatus:2,
 decision:null,error:false,failNext:false,requests:[]
};
function resetMock(over){
 Object.assign(mock,{enabled:false,modeActive:false,authorized:true,unsupported:false,level:86,tempC:31.0,currentMA:204.9,voltageV:4.315,externalPower:true,chargingStatus:2,decision:null,error:false,failNext:false,requests:[]},over||{});
}
function evalDecision(){
 if(!mock.enabled)return null;
 if(mock.decision===null){mock.decision=mock.level>=80?'PAUSE':'ALLOW';}
 else if(mock.decision==='PAUSE'){if(mock.level<=60)mock.decision='ALLOW';}
 else if(mock.decision==='ALLOW'){if(mock.level>=80)mock.decision='PAUSE';}
 return mock.decision;
}
function statusLabel(code){return ({2:'充电中',3:'放电中',4:'未充电',5:'已充满'})[code]||'未知';}
function chargeObj(){
 let state,label,detail,active=false;
 if(!mock.enabled){state='FACTORY';label='原厂充电管理';detail='原厂充电管理';}
 else if(!mock.modeActive){state='NOT_CPE';label='未启用CPE模式';detail='未启用CPE模式，原厂充电管理';}
 else if(mock.unsupported){state='NOT_AUTHORIZED';label='未获得控制权限';detail='设备不兼容，已禁止底层充电控制';}
 else if(!mock.authorized){state='NOT_AUTHORIZED';label='未获得控制权限';detail='未检测到特权充电服务，当前仅使用原厂充电管理';}
 else if(mock.error){state='ERROR_RECOVERING';label='控制异常，正在恢复';detail='控制异常，已恢复原厂管理，正在重试';}
 else if(!mock.externalPower){state='WAITING_POWER';label='等待外部供电';detail='等待外部供电';}
 else{const dec=evalDecision();if(dec==='PAUSE'){state='PAUSED';label='已暂停充电';detail='已暂停充电';active=true;}else{state='NORMAL_CHARGING';label='正常充电';detail='正常充电';}}
 let pstate='unknown',plabel='尚未检查（仅在 CPE 模式按需连接特权服务）';
 if(mock.unsupported){pstate='unsupported';plabel='设备不兼容，已禁止底层充电控制';}
 else if(mock.enabled||mock.modeActive){
  if(!mock.authorized){pstate='unavailable';plabel='未获得控制权限（原厂充电管理）';}
  else{pstate='available';plabel='已连接特权充电服务';}
 }
 return {
  config:{enabled:mock.enabled,pauseCapacity:80,resumeCapacity:60,thresholdsFixed:true},
  battery:{
   level:mock.level,tempC:mock.tempC,currentMA:mock.currentMA,voltageV:mock.voltageV,
   externalPower:mock.externalPower,chargingStatus:mock.chargingStatus,
   chargingStatusLabel:statusLabel(mock.chargingStatus),source:'android'
  },
  effective:{
   state,label,detail,active,paused:active,decision:mock.enabled?(evalDecision()):null,
   fault:mock.error?'CONTROL':'NONE',error:mock.error?detail:'',
   cpeActive:mock.modeActive,serviceAlive:true,
   backendKnown:mock.enabled||mock.modeActive,backendSupported:!mock.unsupported,backendAvailable:mock.authorized,
   backendDetail:'',leaseRemainingMs:active?45000:0,lastChangeAt:Date.now(),enabled:mock.enabled
  },
  permission:{status:pstate,label:plabel,detail:''}
 };
}
function mockStatus(){
 const s=JSON.parse(JSON.stringify(baseStatus));
 s.https=true;
 s.ap=13;
 s.level=mock.level;s.temp=mock.tempC;s.charging=mock.chargingStatus;s.plugged=mock.externalPower;
 s.mode=Object.assign({},s.mode||{},{active:mock.modeActive,syncPending:false});
 s.charge=chargeObj();
 return s;
}
function sendJson(res,obj,code=200){const b=Buffer.from(JSON.stringify(obj));res.writeHead(code,{'Content-Type':'application/json; charset=utf-8','Content-Length':b.length,'Cache-Control':'no-store'});res.end(b);}
function readBody(req){return new Promise((resolve)=>{let b=[];req.on('data',d=>b.push(d));req.on('end',()=>{try{resolve(JSON.parse(Buffer.concat(b).toString('utf8')||'{}'));}catch(e){resolve({});}});});}
const MIME={'.html':'text/html; charset=utf-8','.css':'text/css; charset=utf-8','.js':'application/javascript; charset=utf-8','.json':'application/json; charset=utf-8','.webmanifest':'application/manifest+json','.png':'image/png','.svg':'image/svg+xml'};
const server=http.createServer(async(req,res)=>{
 try{
  const u=new URL(req.url,'http://127.0.0.1');
  const p=u.pathname;
  if(p==='/status')return sendJson(res,mockStatus());
  if(p==='/charge'&&req.method==='POST'){
   const b=await readBody(req);
   mock.requests.push({enabled:b.enabled});
   results.requests.push({path:'/charge',method:'POST',body:b});
   if(mock.failNext){mock.failNext=false;return sendJson(res,{ok:false,error:'MOCK_FAIL',message:'模拟保存失败'},200);}
   if(typeof b.enabled!=='boolean')return sendJson(res,{ok:false,error:'BAD_REQUEST',message:'enabled 必须为布尔值'},400);
   mock.enabled=b.enabled;
   mock.decision=null;
   if(mock.enabled)evalDecision();
   const ch=chargeObj();
   return sendJson(res,{ok:true,requested:mock.enabled,charge:ch,effective:ch.effective.active,state:ch.effective.state,label:ch.effective.label,message:ch.effective.detail});
  }
  if(p==='/__mock'&&req.method==='POST'){
   const b=await readBody(req);
   const allowed=['enabled','modeActive','authorized','unsupported','level','tempC','currentMA','voltageV','externalPower','chargingStatus','error','failNext'];
   for(const k of allowed){if(Object.prototype.hasOwnProperty.call(b,k))mock[k]=b[k];}
   if(b.resetDecision===true||b.enabled===true||b.enabled===false){mock.decision=null;}
   if(mock.enabled)evalDecision();
   return sendJson(res,{ok:true,charge:chargeObj(),mock:{enabled:mock.enabled,modeActive:mock.modeActive,authorized:mock.authorized,level:mock.level,decision:mock.decision}});
  }
  if(p==='/logs'||p==='/diagnostics'){res.writeHead(200,{'Content-Type':'text/plain; charset=utf-8'});return res.end('');}
  let f=p==='/'?'panel.html':p.replace(/^\/+/,'');
  const fp=path.join(ASSETS,f);
  if(fp.startsWith(ASSETS)&&fs.existsSync(fp)&&fs.statSync(fp).isFile()){
   const data=fs.readFileSync(fp);res.writeHead(200,{'Content-Type':MIME[path.extname(fp)]||'application/octet-stream','Cache-Control':'no-store'});return res.end(data);
  }
  res.writeHead(404);res.end('not found');
 }catch(e){try{sendJson(res,{ok:false,error:String(e)},500);}catch(_){}}
});
await new Promise(r=>server.listen(0,'127.0.0.1',r));
const PORT=server.address().port;
const ORIGIN='http://127.0.0.1:'+PORT;
const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true,args:['--no-sandbox','--proxy-server=direct://','--proxy-bypass-list=*']});
const ctx=await browser.newContext({viewport:{width:430,height:932},deviceScaleFactor:2,isMobile:true,hasTouch:true,userAgent:'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1'});
const page=await ctx.newPage();
const consoleErrors=[],pageErrors=[];
page.on('console',m=>{if(m.type()==='error')consoleErrors.push(m.text());});
page.on('pageerror',e=>pageErrors.push(e.message));
const text=id=>page.locator('#'+id).textContent();
const waitUntil=async(fn,ms=8000,label='')=>{const t0=Date.now();let lastErr=null;while(Date.now()-t0<ms){try{if(await page.evaluate(fn))return;}catch(e){lastErr=e;}await sleep(150);}throw new Error('waitUntil timeout '+label+(lastErr?' last='+lastErr:''));};
const refreshAndWait=async()=>{await page.evaluate(()=>refreshStatus(true));await sleep(350);};
const setMock=async(obj)=>{await page.evaluate(async o=>{const r=await fetch('/__mock',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(o)});return r.json();},obj);await refreshAndWait();};
async function snap(name){await page.screenshot({path:path.join(SHOTS,name)});results.screenshots.push({file:'P7/screenshots/'+name,mock:true});console.log('SHOT',name);}

try{
 resetMock();
 await page.goto(ORIGIN+'/',{waitUntil:'domcontentloaded',timeout:20000});
 await sleep(1200);
 // 1) 设置页入口 + 电池与充电页初始状态
 await page.locator('.dock-item[data-tab=settings]').click();await sleep(350);
 assert(await page.locator('#rowSetCharge').isVisible(),'settings charge row visible');
 assert((await text('setChargeVal')).length>0,'settings charge summary shown');
 await snap('p72-settings-430x932.png');
 await page.locator('#rowSetCharge').click();await sleep(350);
 assert((await page.evaluate(()=>location.hash))==='#/settings/charge','charge route');
 assert(await page.locator('#page-charge').isVisible(),'charge page visible');
 await sleep(500);
 await waitUntil(()=>typeof S!=='undefined'&&!!S&&!!S.charge,8000,'status charge loaded');
 assert((await text('chargeLevel'))==='86%','level 86: '+await text('chargeLevel'));
 assert((await text('chargeTemp'))==='31.0°C','temp 31.0: '+await text('chargeTemp'));
 assert((await text('chargeCurrent')).includes('+204.9 mA')&&(await text('chargeCurrent')).includes('充电'),'current +204.9 charging: '+await text('chargeCurrent'));
 assert((await text('chargeVoltage'))==='4.315 V','voltage 4.315: '+await text('chargeVoltage'));
 assert((await text('chargeExternal'))==='已连接外部电源','external connected');
 assert((await text('chargeStatus'))==='充电中','status charging');
 const pageText=await page.locator('#page-charge').textContent();
 assert(pageText.includes('80%')&&pageText.includes('60%'),'fixed thresholds 80/60 shown');
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='false','switch off default');
 assert((await text('chargeStatusLabel'))==='原厂充电管理','factory label');
 assert((await text('chargeEffectiveState'))==='原厂充电管理','effective factory');
 assert((await text('chargeConfigState'))==='已关闭','config closed');
 assert((await text('chargeCpeState'))==='未启用','cpe off');
 rec('initial_page',{level:await text('chargeLevel'),temp:await text('chargeTemp'),current:await text('chargeCurrent'),voltage:await text('chargeVoltage'),external:await text('chargeExternal'),status:await text('chargeStatus'),state:await text('chargeStatusLabel'),permission:await text('chargePermission')});
 // 2) 普通模式开启开关：只保存配置，实际未启用 CPE
 await page.locator('#swCharge').click();await sleep(450);
 assert(mock.requests.some(r=>r.enabled===true),'POST /charge enabled true sent');
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='true','switch reflects saved config true');
 assert((await text('chargeConfigState')).includes('已开启'),'config state saved on: '+await text('chargeConfigState'));
 assert((await text('chargeEffectiveState'))==='未启用CPE模式','effective not CPE: '+await text('chargeEffectiveState'));
 assert((await text('chargeStatusLabel'))==='未启用CPE模式','status label not CPE');
 let st=await page.evaluate(()=>fetch('/status',{cache:'no-store'}).then(r=>r.json()));
 assert(st.charge.config.enabled===true&&st.charge.effective.state==='NOT_CPE'&&st.charge.effective.active===false,'status config/effective separated');
 rec('enable_without_cpe',{switch:await page.locator('#swCharge').getAttribute('aria-checked'),config:await text('chargeConfigState'),effective:await text('chargeEffectiveState'),permission:await text('chargePermission')});
 // 3) 进入 CPE：80%+ -> 已暂停充电
 await setMock({modeActive:true,level:86,resetDecision:true});
 assert((await text('chargeCpeState'))==='已启用','cpe active shown');
 assert((await text('chargeStatusLabel'))==='已暂停充电','paused label: '+await text('chargeStatusLabel'));
 assert((await text('chargeEffectiveState'))==='已暂停充电','effective paused');
 assert((await text('chargePermission'))==='已连接特权充电服务','permission available');
 assert(!(await text('chargeStatusLabel')).includes('旁路')&&!(await text('chargeErrorNote')).includes('旁路'),'paused not labelled physical bypass');
 rec('cpe_paused_86',{status:await text('chargeStatusLabel'),effective:await text('chargeEffectiveState'),permission:await text('chargePermission'),note:await text('chargeErrorNote')});
 // 4) 迟滞显示：80->79 hold PAUSE, 60->ALLOW, 75->hold ALLOW, 80->PAUSE
 await setMock({level:79});
 assert((await text('chargeStatusLabel'))==='已暂停充电','79 holds paused');
 await setMock({level:60});
 assert((await text('chargeStatusLabel'))==='正常充电','60 resumes normal');
 await setMock({level:75});
 assert((await text('chargeStatusLabel'))==='正常充电','75 holds normal');
 await setMock({level:80});
 assert((await text('chargeStatusLabel'))==='已暂停充电','80 pauses again');
 rec('hysteresis_ui',{at79:'已暂停充电',at60:'正常充电',at75:'正常充电',at80:'已暂停充电'});
 // 5) 拔插外部电源
 await setMock({level:75,resetDecision:true,externalPower:false,currentMA:-294.9,chargingStatus:3});
 assert((await text('chargeStatusLabel'))==='等待外部供电','unplug waiting power: '+await text('chargeStatusLabel'));
 assert((await text('chargeExternal'))==='未连接外部电源','external unplug shown');
 assert((await text('chargeCurrent')).includes('-294.9 mA')&&(await text('chargeCurrent')).includes('放电'),'discharge current shown');
 const unplugLabel=await text('chargeStatusLabel');
 await setMock({externalPower:true,currentMA:173.0,chargingStatus:2,level:75,resetDecision:true});
 assert((await text('chargeStatusLabel'))==='正常充电','replug normal charging');
 const replugLabel=await text('chargeStatusLabel');
 rec('plug_cycle',{unplug:unplugLabel,replug:replugLabel});
 // 6) 控制权限丢失：只读电池信息仍完整可见
 await setMock({authorized:false,level:75,resetDecision:true});
 assert((await text('chargeStatusLabel'))==='未获得控制权限','no permission label: '+await text('chargeStatusLabel'));
 assert((await text('chargePermission')).includes('未获得控制权限'),'permission text');
 assert((await text('chargeLevel'))==='75%'&&(await text('chargeTemp'))==='31.0°C'&&(await text('chargeCurrent')).includes('173.0')&&(await text('chargeVoltage'))==='4.315 V','all read-only battery rows visible without permission');
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='true','switch still saved config true');
 rec('no_permission',{status:await text('chargeStatusLabel'),permission:await text('chargePermission'),battery:[await text('chargeLevel'),await text('chargeTemp'),await text('chargeCurrent'),await text('chargeVoltage'),await text('chargeExternal'),await text('chargeStatus')]});
 await setMock({authorized:true});
 // 7) 控制异常状态
 await setMock({error:true});
 assert((await text('chargeStatusLabel'))==='控制异常，正在恢复','error label: '+await text('chargeStatusLabel'));
 assert((await text('chargeErrorNote')).length>0,'error detail shown');
 await setMock({error:false});
 assert((await text('chargeStatusLabel'))==='正常充电','error recovered');
 rec('error_state',{label:'控制异常，正在恢复',recovered:await text('chargeStatusLabel')});
 // 8) Web 开关失败回滚（POST 500）
 await page.evaluate(()=>{window.__origToast=window.toast;window.__lastToast='';window.toast=(m)=>{window.__lastToast=String(m);};});
 await setMock({failNext:true,enabled:true,modeActive:true,authorized:true,error:false,externalPower:true,level:75,resetDecision:true});
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='true','precondition switch true before failure');
 const reqBefore=mock.requests.length;
 await page.locator('#swCharge').click();await sleep(500);
 assert(mock.requests.length===reqBefore+1&&mock.requests[mock.requests.length-1].enabled===false,'failure request sent');
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='true','switch rolled back on failed POST');
 assert((await page.evaluate(()=>window.__lastToast||'')).includes('设置失败'),'failure toast shown: '+await page.evaluate(()=>window.__lastToast));
 await setMock({failNext:false});
 rec('toggle_failure_rollback',{requestsBefore:reqBefore,requestsAfter:mock.requests.length,switchAfterFail:await page.locator('#swCharge').getAttribute('aria-checked'),toast:await page.evaluate(()=>window.__lastToast)});
 // 正常关闭开关
 await page.locator('#swCharge').click();await sleep(450);
 assert(await page.locator('#swCharge').getAttribute('aria-checked')==='false','switch off after successful POST');
 assert((await text('chargeStatusLabel'))==='原厂充电管理','factory after disable');
 assert((await text('chargeConfigState'))==='已关闭','config off');
 rec('disable_ok',{switch:await page.locator('#swCharge').getAttribute('aria-checked'),status:await text('chargeStatusLabel'),config:await text('chargeConfigState')});
 // 9) 截图状态：主状态（开启+CPE+正常充电）、暂停、无权限
 await page.evaluate(()=>{if(window.__origToast)window.toast=window.__origToast;});
 await setMock({enabled:true,modeActive:true,authorized:true,unsupported:false,error:false,externalPower:true,level:75,resetDecision:true,tempC:31.0,currentMA:173.0,voltageV:4.301,chargingStatus:2});
 assert((await text('chargeStatusLabel'))==='正常充电','main screenshot normal charging');
 await snap('p72-charge-main-430x932.png');
 await page.screenshot({path:path.join(SHOTS,'p72-charge-main-full.png'),fullPage:true});
 results.screenshots.push({file:'P7/screenshots/p72-charge-main-full.png',mock:true,fullPage:true});
 await page.evaluate(()=>window.scrollTo(0,document.documentElement.scrollHeight));await sleep(250);
 await snap('p72-charge-control-430x932.png');
 await page.evaluate(()=>window.scrollTo(0,0));await sleep(150);
 await setMock({level:80,resetDecision:true,currentMA:-3.7,chargingStatus:3});
 assert((await text('chargeStatusLabel'))==='已暂停充电','paused screenshot state');
 await snap('p72-charge-paused-430x932.png');
 await setMock({authorized:false,level:75,currentMA:173.0,chargingStatus:2});
 assert((await text('chargeStatusLabel'))==='未获得控制权限','no-permission screenshot state');
 await snap('p72-charge-no-permission-430x932.png');
 // 10) 三档视口无横向溢出 + 截图
 const overflows=[];
 for(const [w,h] of [[430,932],[393,852],[375,812]]){
  await page.setViewportSize({width:w,height:h});
  await setMock({enabled:true,modeActive:true,authorized:true,level:75,resetDecision:true,currentMA:173.0,chargingStatus:2,tempC:31.0,voltageV:4.301});
  await sleep(250);
  const o=await page.evaluate(()=>({sw:document.documentElement.scrollWidth,cw:document.documentElement.clientWidth,sh:document.documentElement.scrollHeight}));
  overflows.push({viewport:w+'x'+h,...o,ok:o.sw<=o.cw});
  if(w!==430){await snap('p72-charge-'+w+'x'+h+'.png');}
 }
 assert(overflows.every(o=>o.ok),'no horizontal overflow: '+JSON.stringify(overflows));
 rec('viewports',overflows);
 // 11) 浏览器返回/前进
 await page.setViewportSize({width:430,height:932});
 await page.locator('.page.active [data-back]').click();await sleep(300);
 assert((await page.evaluate(()=>location.hash))==='#/settings','back to settings');
 await page.locator('#rowSetCharge').click();await sleep(300);
 assert((await page.evaluate(()=>location.hash))==='#/settings/charge','forward charge');
 // 12) 无全局错误
 results.consoleErrors=consoleErrors;results.pageErrors=pageErrors;
 assert(consoleErrors.length===0,'console errors: '+JSON.stringify(consoleErrors));
 assert(pageErrors.length===0,'page errors: '+JSON.stringify(pageErrors));
 rec('no_errors',{consoleErrors:consoleErrors.length,pageErrors:pageErrors.length});
 // 复制主截图简名
 const mainShot=path.join(SHOTS,'p72-charge-main-430x932.png');
 if(fs.existsSync(mainShot))fs.copyFileSync(mainShot,path.join(SHOTS,'p72-charge.png'));
 results.ok=true;
 fs.writeFileSync(path.join(VERIFY,'p72-web-test.json'),JSON.stringify(results,null,2));
 console.log('P72_WEB_TEST_OK checks='+Object.keys(results.checks).length+' screenshots='+results.screenshots.length);
 await browser.close();
 server.close();
}catch(e){
 results.ok=false;results.errors.push(String(e&&e.stack||e));
 results.consoleErrors=consoleErrors;results.pageErrors=pageErrors;
 try{fs.writeFileSync(path.join(VERIFY,'p72-web-test.json'),JSON.stringify(results,null,2));}catch(_){}
 console.error('P72_WEB_TEST_FAIL',e);
 try{await browser.close();}catch(_){}
 try{server.close();}catch(_){}
 process.exit(1);
}
