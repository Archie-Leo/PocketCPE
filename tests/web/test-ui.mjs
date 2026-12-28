// P6.0 前端交互与真实接口回归（只做 UI/配置验证；不发起任何真实音视频会话，不开关热点/CPE）
import { chromium } from './node_modules/playwright-core/index.mjs';
import dns from 'node:dns/promises';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const DIR=path.dirname(fileURLToPath(import.meta.url));
const ROOT=path.resolve(DIR,'../..');
const ORIGIN=process.env.P6_URL||'https://your-device.example.org:8787';
const ip=(await dns.lookup('your-device.example.org')).address;
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const results={startedAt:new Date().toISOString(),checks:{},errors:[],requests:[]};
function rec(k,v){results.checks[k]=v;console.log('RESULT',k,JSON.stringify(v).slice(0,900));}
function assert(c,m){if(!c)throw new Error('ASSERT: '+m);}
const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true,args:['--no-sandbox','--ignore-certificate-errors','--no-proxy-server','--disable-quic','--host-resolver-rules=MAP your-device.example.org '+ip]});
const ctx=await browser.newContext({viewport:{width:430,height:932},deviceScaleFactor:2,isMobile:true,hasTouch:true,ignoreHTTPSErrors:true,userAgent:'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1'});
const page=await ctx.newPage();
const consoleErrors=[],pageErrors=[];
page.on('console',m=>{if(m.type()==='error')consoleErrors.push(m.text());});
page.on('pageerror',e=>pageErrors.push(e.message));
page.on('request',r=>{if(r.url().includes('/intercom/'))results.requests.push({method:r.method(),url:r.url().replace(ORIGIN,'')});});
const status=()=>page.evaluate(()=>fetch('/status',{cache:'no-store'}).then(r=>r.json()));
const waitStatus=async(pred,ms=12000,label='')=>{
 const t0=Date.now();let last=null;
 while(Date.now()-t0<ms){try{last=await status();if(pred(last))return last;}catch(e){}await sleep(350);}
 throw new Error('waitStatus timeout '+label+' last='+JSON.stringify(last&&{display:last.display,wallpaper:last.wallpaper&&{active:last.wallpaper.active,mode:last.wallpaper.weather&&last.wallpaper.weather.mode},mode:last.mode}));
};
const hash=()=>page.evaluate(()=>location.hash);
const text=id=>page.locator('#'+id).textContent();
const waitUntil=async(fn,ms=12000,label='')=>{const t0=Date.now();while(Date.now()-t0<ms){try{if(await page.evaluate(fn))return;}catch(e){}await sleep(220);}throw new Error('waitUntil timeout '+label);};

try{
 await page.goto(ORIGIN+'/',{waitUntil:'domcontentloaded',timeout:30000});
 await sleep(2600);
 const S0=await status();
 results.initial={wallpaperActive:S0.wallpaper.active,screenMode:S0.display.screenMode,day:S0.display.dayBrightness,night:S0.display.nightBrightness,mode:S0.wallpaper.weather.mode};
 // 1) 首页
 assert((await text('homeRemain'))!=='—','home remain shown');
 assert((await text('homeStatusText')).includes('中国电信'),'carrier localized: '+await text('homeStatusText'));
 assert(/GB$/.test((await text('homeUsedPlan')).trim())||(await text('homeUsedPlan')).includes('GB'),'used plan shown');
 rec('home',{status:await text('homeStatusText'),remain:await text('homeRemain'),used:await text('homeUsedPlan'),today:await text('homeToday'),bat:await text('homeBat'),temp:await text('homeTemp'),power:await text('homePower')});
 // 2) 网络页 + 实时速率
 await page.locator('#rowNetwork').click();await sleep(3200);
 assert((await hash())==='#/home/network','network route');
 const down=await text('netDown'),up=await text('netUp');
 rec('network',{hash:await hash(),hotspot:await text('netHotspot'),mobile:await text('netMobile'),internet:await text('netInternet'),tailscale:await text('netTailscale'),down,up,uptime:await text('netUptime')});
 await page.locator('.page.active [data-back]').click();await sleep(350);
 assert((await hash())==='#/home','back to home');
 // 3) 弹窗取消：热点 / CPE 不得改变真实状态
 const beforeHot=await status();
 await page.locator('#swHotspot').click();await sleep(250);
 assert(await page.locator('#modalBackdrop').isVisible(),'hotspot confirm modal visible');
 await page.locator('#modalCancel').click();await sleep(250);
 assert(!(await page.locator('#modalBackdrop').isVisible()),'hotspot modal closed');
 const afterHot=await status();
 assert(afterHot.ap===beforeHot.ap&&afterHot.hotspotUserOff===beforeHot.hotspotUserOff,'hotspot unchanged after cancel');
 rec('hotspot_confirm_cancel',{ap:afterHot.ap,userOff:afterHot.hotspotUserOff});
 await page.locator('#swCpe').click();await sleep(250);
 assert(await page.locator('#modalBackdrop').isVisible(),'cpe confirm modal visible');
 await page.locator('#modalCancel').click();await sleep(250);
 const afterCpe=await status();
 assert(afterCpe.mode.active===beforeHot.mode.active,'cpe unchanged after cancel');
 rec('cpe_confirm_cancel',{active:afterCpe.mode.active});
 // 4) 设置页
 await page.locator('.dock-item[data-tab=settings]').click();await sleep(400);
 assert((await hash())==='#/settings','settings route');
 assert((await text('setWeatherVal'))==='佛山','weather place short: '+await text('setWeatherVal'));
 assert((await text('setPlanVal')).includes('40'),'plan value');
 rec('settings',{device:await text('setDeviceName'),uptime:await text('setUptime'),plan:await text('setPlanVal'),display:await text('setDisplayVal'),weather:await text('setWeatherVal'),remote:await text('setRemoteVal')});
 // 设备 / 套餐 / 远程 / 关于
 await page.locator('#rowDevice').click();await sleep(350);assert((await hash())==='#/settings/device','device route');assert((await text('devModel')).length>0,'model shown');
 await page.locator('.page.active [data-back]').click();await sleep(300);
 await page.locator('#rowSetPlan').click();await sleep(350);assert((await text('planGbInput').catch(()=>''))!==null,'plan route');
 const gbVal=await page.locator('#planGbInput').inputValue();const dtVal=await page.locator('#planDateInput').inputValue();
 rec('plan',{gb:gbVal,date:dtVal,used:await text('planUsed'),remain:await text('planRemain'),pct:await text('planPercent'),alert:await text('planAlert')});
 await page.locator('.page.active [data-back]').click();await sleep(300);
 await page.locator('#rowSetRemote').click();await sleep(350);rec('remote',{tailscale:await text('remoteTailscale'),https:await text('remoteHttps'),guard:await text('remoteGuard'),host:await text('remoteHost')});
 await page.locator('.page.active [data-back]').click();await sleep(300);
 await page.locator('#rowSetLogs').click();await waitUntil(()=>{const e=document.getElementById('logs');return e&&e.textContent&&e.textContent.length>10&&e.textContent.indexOf('点击刷新日志')<0;},15000,'logs');assert((await text('logs')).length>10,'logs loaded');rec('logs',{chars:(await text('logs')).length});
 await page.locator('.page.active [data-back]').click();await sleep(300);
 await page.locator('#rowSetAbout').click();await sleep(350);assert((await page.locator('#page-about').textContent()).includes('双向视频'),'about reserved capabilities');rec('about',{ok:true});
 await page.locator('.page.active [data-back]').click();await sleep(300);
 // 5) 显示与亮度
 await page.locator('#rowSetDisplay').click();await sleep(500);
 assert((await hash())==='#/settings/display','display route');
 assert(await page.locator('#page-display').isVisible(),'display visible');
 const segInitial=await page.locator('#segAlwaysOn .seg-item.active').getAttribute('data-policy');
 rec('display_initial',{wallpaper:await page.locator('#swWallpaper').getAttribute('aria-checked'),alwaysOnSeg:segInitial,nightAuto:await page.locator('#swNightAuto').getAttribute('aria-checked'),day:await page.locator('#dayBVal').textContent(),night:await page.locator('#nightBVal').textContent()});
 // 5a) 亮度滑块：本地实时反馈 + 松手提交 + 恢复
 const origDay=60,origNight=12;
 async function setSliders(day,night,fireChange=true){
  await page.locator('#daySlider').evaluate((e,v)=>{e.value=String(v);e.dispatchEvent(new Event('input',{bubbles:true}));},day);
  await page.locator('#nightSlider').evaluate((e,v)=>{e.value=String(v);e.dispatchEvent(new Event('input',{bubbles:true}));},night);
  if(fireChange)await page.locator('#nightSlider').evaluate(e=>{e.dispatchEvent(new Event('change',{bubbles:true}));});
 }
 await setSliders(65,15,true);await sleep(300);
 assert((await text('dayBVal'))==='65%'&&(await text('nightBVal'))==='15%','slider local feedback: '+await text('dayBVal')+'/'+await text('nightBVal'));
 let s=await waitStatus(x=>Math.abs(x.display.dayBrightness-0.65)<0.01&&Math.abs(x.display.nightBrightness-0.15)<0.01,12000,'brightness 65/15');
 rec('brightness_commit',{day:s.display.dayBrightness,night:s.display.nightBrightness});
 await setSliders(origDay,origNight,true);
 await waitStatus(x=>Math.abs(x.display.dayBrightness-origDay/100)<0.01&&Math.abs(x.display.nightBrightness-origNight/100)<0.01,12000,'brightness restore');
 rec('brightness_restore',{day:origDay,night:origNight});
 // 5b) 亮屏策略 switched + 恢复
 await page.locator('#segAlwaysOn .seg-item[data-policy=always]').click();await sleep(250);
 s=await waitStatus(x=>x.display.alwaysOnPolicy===true,8000,'alwaysOn true');await waitUntil(()=>!switchBusy.alwaysOn,9000,'alwaysOn idle');
 assert(await page.locator('#segAlwaysOn .seg-item[data-policy=always]').evaluate(e=>e.classList.contains('active')),'alwaysOn segmented active');
 rec('always_on_true',{policy:s.display.alwaysOnPolicy});
 await page.locator('#segAlwaysOn .seg-item[data-policy=default]').click();await sleep(250);
 s=await waitStatus(x=>x.display.alwaysOnPolicy===false,8000,'alwaysOn false');await waitUntil(()=>!switchBusy.alwaysOn,9000,'alwaysOn idle');
 rec('always_on_false',{policy:s.display.alwaysOnPolicy});
 // 5c) 夜间自动软熄屏 switched（当前非 00:00-06:00，持久化但不立即黑屏）+ 恢复
 await page.locator('#swNightAuto').click();await sleep(250);
 s=await waitStatus(x=>x.display.nightAutoOff===true,8000,'nightAuto true');await waitUntil(()=>!switchBusy.nightAuto,9000,'nightAuto idle');
 rec('night_auto_true',{nightAutoOff:s.display.nightAutoOff,policy:s.display.displayPolicy,screenMode:s.display.screenMode});
 await page.locator('#swNightAuto').click();await sleep(250);
 s=await waitStatus(x=>x.display.nightAutoOff===false,8000,'nightAuto false');await waitUntil(()=>!switchBusy.nightAuto,9000,'nightAuto idle');
 rec('night_auto_false',{nightAutoOff:s.display.nightAutoOff});
 // 5d) 远程壁纸模式开关（退出再进入，主题应保留）
 const beforeWp=await status();
 rec('wallpaper_before',{active:beforeWp.wallpaper.active,theme:beforeWp.wallpaper.theme,id:beforeWp.wallpaper.currentId,screenMode:beforeWp.display.screenMode});
 if(beforeWp.wallpaper.active){
  await page.locator('#swWallpaper').click();await sleep(300);
  s=await waitStatus(x=>x.wallpaper.active===false&&!x.wallpaper.remotePending,12000,'wallpaper exit');await waitUntil(()=>!switchBusy.wallpaper,9000,'wallpaper idle');
  rec('wallpaper_remote_exit',{active:s.wallpaper.active,screenMode:s.display.screenMode,screenModeLabel:s.display.screenModeLabel,modeActive:s.mode.active});
  assert(await page.locator('#swWallpaper').getAttribute('aria-checked')==='false','wallpaper switch off');
  await page.locator('#swWallpaper').click();await sleep(300);
  const t0=Date.now();let ok=false,last=null;
  while(Date.now()-t0<15000){last=await status();if(last.wallpaper.active&&!last.wallpaper.remotePending){ok=true;break;}await sleep(500);}
  if(!ok){console.log('ALERT',await page.locator('#modalTitle').textContent().catch(()=>''),await page.locator('#modalText').textContent().catch(()=>''));}
  assert(ok,'wallpaper remote enter succeeded');
  assert(last.wallpaper.currentId===beforeWp.wallpaper.currentId,'wallpaper theme/id preserved: '+last.wallpaper.currentId+' vs '+beforeWp.wallpaper.currentId);
  rec('wallpaper_remote_enter',{active:last.wallpaper.active,theme:last.wallpaper.theme,id:last.wallpaper.currentId,screenMode:last.display.screenMode});
 }else{rec('wallpaper_remote_enter',{skipped:'initial inactive'});}
 // 6) 天气页：自动/手动切换 + 中文搜索 + 恢复自动
 await page.locator('.page.active [data-back]').click();await sleep(300);
 await page.locator('#rowSetWeather').click();await sleep(500);
 assert((await hash())==='#/settings/weather','weather route');
 const modeAutoActive=await page.locator('#wpModeSeg .seg-item[data-wp-mode=auto]').evaluate(e=>e.classList.contains('active'));
 assert(modeAutoActive,'auto segmented active');
 rec('weather_auto',{place:await text('wpAutoPlace'),source:await text('wpAutoSource'),weather:await text('wpCurrentWeather'),status:await text('wpStatus')});
 await page.locator('#wpModeSeg .seg-item[data-wp-mode=manual]').click();await sleep(300);
 s=await waitStatus(x=>x.wallpaper.weather.mode==='manual',8000,'weather manual');
 await waitUntil(()=>!document.getElementById('wpManualPanel').hidden,12000,'manual panel');
 assert(await page.locator('#wpManualPanel').isVisible(),'manual panel visible');
 await page.locator('#wpSearch').fill('台山');await page.locator('#wpSearchBtn').click();
 await waitUntil(()=>{const b=document.getElementById('wpSearchResults');if(!b)return false;return b.querySelectorAll('.result-item').length>0||/未找到|失败|请输入/.test(b.textContent||'');},15000,'geocode results');
 const resCount=await page.locator('#wpSearchResults .result-item').count();
 rec('weather_manual',{mode:s.wallpaper.weather.mode,place:s.wallpaper.weather.manual.place,searchResults:resCount});
 if(resCount>0){assert((await page.locator('#wpSearchResults').textContent()).includes('台山'),'search result contains 台山');}
 await page.locator('#wpModeSeg .seg-item[data-wp-mode=auto]').click();await sleep(600);
 await waitStatus(x=>x.wallpaper.weather.mode==='auto',8000,'weather auto restore');
 rec('weather_auto_restore',{mode:(await status()).wallpaper.weather.mode});
 // 7) 家庭页：未发起真实会话、无自动 start，连接详情不中断
 await page.locator('.dock-item[data-tab=family]').click();await sleep(500);
 assert((await hash())==='#/family','family route');
 assert(await page.locator('#icPlaceholder').isVisible(),'placeholder visible idle');
 assert(!(await page.locator('#icCallControls').isVisible()),'controls hidden idle');
 assert(results.requests.filter(r=>r.url.includes('intercom/start')).length===0,'no intercom start request');
 const mediaState=await page.evaluate(()=>window.P6_MEDIA&&({state:window.P6_MEDIA.state,cap:window.P6_MEDIA.capabilities}));
 assert(mediaState&&mediaState.state.localCameraEnabled===false&&mediaState.state.localPreviewVisible===false&&mediaState.cap.localCamera===true&&mediaState.cap.cameraFlip===true&&mediaState.cap.bidirectionalVideo===true&&mediaState.cap.recording===false,'P6.2 capabilities model');
 assert(mediaState.state.localPreviewVisible===false&&await page.locator('#localPreviewWrap').isHidden(),'local preview hidden');
 rec('family_idle',{subtitle:await text('icFamilySub'),mediaState:mediaState.state,capabilities:mediaState.cap});
 await page.locator('#rowFamilyDetails').click();await sleep(450);
 assert((await hash())==='#/family/details','details route');
 assert(await page.locator('#page-family-details').isVisible(),'details visible');
 const detailRows=await page.locator('#page-family-details .row').count();
 rec('family_details',{rows:detailRows,quality:await text('fdQuality')});
 await page.locator('.page.active [data-back]').click();await sleep(350);
 assert((await hash())==='#/family','back family');
 // 8) 浏览器返回/前进与 Dock 选中态
 await page.locator('.dock-item[data-tab=settings]').click();await sleep(350);
 await page.locator('#rowSetDisplay').click();await sleep(350);
 assert((await hash())==='#/settings/display','display again');
 await page.goBack();await sleep(350);
 assert((await hash())==='#/settings','browser back works');
 await page.goForward();await sleep(350);
 assert((await hash())==='#/settings/display','browser forward works');
 // 9) 三档视口无横向溢出
 const overflow=[];
 for(const w of [430,393,375]){
  await page.setViewportSize({width:w,height:w===430?932:w===393?852:812});
  await sleep(250);
  for(const route of ['#/home','#/family','#/settings','#/settings/display']){
   await page.evaluate(r=>{location.hash=r;},route);await sleep(300);
   const o=await page.evaluate(()=>({sw:document.documentElement.scrollWidth,cw:document.documentElement.clientWidth}));
   overflow.push({w,route,...o,ok:o.sw<=o.cw});
  }
 }
 assert(overflow.every(o=>o.ok),'horizontal overflow detected');
 rec('viewport_overflow',{allOk:true,count:overflow.length});
 // 10) 离开家庭范围不会残留会话（无会话）
 results.consoleErrors=consoleErrors;results.pageErrors=pageErrors;
 assert(pageErrors.length===0,'page errors: '+pageErrors.join(' | '));
 assert(results.requests.length===0,'unexpected intercom requests: '+JSON.stringify(results.requests));
 rec('done',{ok:true,consoleErrors,pageErrors,requests:results.requests});
}catch(e){
 results.errors.push(String(e&&e.stack||e));
 results.consoleErrors=consoleErrors;results.pageErrors=pageErrors;
 console.error('FAILED',e);
}finally{
 const out=path.join(ROOT,'P6','verify','p6-ui-test-'+new Date().toISOString().replace(/[:.]/g,'-').slice(0,19)+'.json');
 fs.writeFileSync(out,JSON.stringify(results,null,2));
 console.log('REPORT',out);
 await browser.close();
 if(results.errors.length)process.exit(1);
}

