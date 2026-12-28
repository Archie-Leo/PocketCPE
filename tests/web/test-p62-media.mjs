// P6.2 离线前端媒体测试与 Mock 截图：本地 HTTP 服务 + Mock WebRTC/getUserMedia，
// 不连接红米、不调用真实 /intercom/start、不访问真实摄像头/麦克风/扬声器，不发起任何真实音视频会话。
import { chromium } from './node_modules/playwright-core/index.mjs';
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const DIR=path.dirname(fileURLToPath(import.meta.url));
const ROOT=path.resolve(DIR,'../..');
const ASSETS=path.join(ROOT,'P3','src','assets');
const SHOTS=path.join(ROOT,'P6','screenshots');
const VERIFY=path.join(ROOT,'P6','verify');
fs.mkdirSync(SHOTS,{recursive:true});fs.mkdirSync(VERIFY,{recursive:true});
const results={startedAt:new Date().toISOString(),checks:{},screenshots:[],errors:[],console:[],pageErrors:[],requests:[]};
function rec(k,v){results.checks[k]=v;console.log('RESULT',k,JSON.stringify(v).slice(0,900));}
function assert(c,m){if(!c)throw new Error('ASSERT: '+m);}
const sleep=ms=>new Promise(r=>setTimeout(r,ms));

let session=null,startCalls=[],signalCalls=[],actionCalls=[],pollCount=0,diagCalls=0;
function resetMock(){session=null;startCalls=[];signalCalls=[];actionCalls=[];pollCount=0;diagCalls=0;}
const baseStatus=JSON.parse(fs.readFileSync(path.join(VERIFY,'p61-final-status.json'),'utf8'));
function mockStatus(){
 const s=JSON.parse(JSON.stringify(baseStatus));
 s.https=true;s.intercomEnabled=true;
 s.capabilities={remoteVideo:true,remoteAudio:true,localMicrophone:true,localCamera:true,cameraFlip:true,bidirectionalVideo:true,remotePlaybackSupported:true,localPreview:true,recording:false};
 s.intercom=session?{
  state:session.state,label:session.mode==='VIDEO'?'视频对讲中':(session.mode==='VOICE'?'语音通话中':'实时查看中'),mode:session.mode,
  muted:false,videoEnabled:true,peerCameraEnabled:!!session.peerCamera,startedAt:session.startedAt,connectedAt:session.startedAt,
  elapsedMs:Date.now()-session.startedAt,stats:{video:{cameraRunning:true,displayFrameWidth:640,displayFrameHeight:360,framesSent:10,outKbps:300,codec:'video/H264',encoderImplementation:'mock',remoteVideoActive:false},audio:{expected:true,audioRecordStarted:true,playoutAllowed:session.mode!=='VIEW',speakerMuted:session.mode==='VIEW',outKbps:28,outPackets:100,captureLevel:0.03,captureLevelDb:-30},process:{pid:0,rssMb:0,cpuTicks:0}}
 }: {state:'IDLE',label:'待机中',mode:null,muted:false,videoEnabled:false,peerCameraEnabled:false,stats:{}};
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
  if(p==='/intercom/start'&&req.method==='POST'){
   const b=await readBody(req);startCalls.push(b);
   const mode=String(b.mode||'').toUpperCase();
   if(!['VIEW','VOICE','VIDEO'].includes(mode))return sendJson(res,{ok:false,error:'BAD_MODE'});
   const sid='mock-'+Date.now()+'-'+startCalls.length;
   session={sid,mode,state:mode==='VIEW'?'VIEWING':mode==='VOICE'?'VOICE_CALL':'VIDEO_CALL',peerCamera:false,startedAt:Date.now()};
   return sendJson(res,{ok:true,sid,mode,state:session.state,iceServers:[]});
  }
  if(p==='/intercom/signal'&&req.method==='POST'){
   const b=await readBody(req);signalCalls.push(b);return sendJson(res,{ok:true});
  }
  if(p==='/intercom/action'&&req.method==='POST'){
   const b=await readBody(req);actionCalls.push(b);
   if(b.action==='stop'){if(session)session.state='IDLE';return sendJson(res,{ok:true,state:'IDLE'});}
   if(!session)return sendJson(res,{ok:false,error:'STALE_SESSION'});
   if(b.action==='peer_camera_on')session.peerCamera=true;
   else if(b.action==='peer_camera_off')session.peerCamera=false;
   return sendJson(res,{ok:true,state:session.state});
  }
  if(p==='/intercom/poll'){
   pollCount++;
   if(!session)return sendJson(res,{ok:true,state:'IDLE',label:'待机中',mode:null,muted:false,videoEnabled:false,peerCameraEnabled:false,answer:null,answerSeq:0,candidates:[],stats:{}});
   const started=session.startedAt,now=Date.now();
   return sendJson(res,{ok:true,state:session.state,label:session.mode==='VIDEO'?'视频对讲中':(session.mode==='VOICE'?'语音通话中':'实时查看中'),mode:session.mode,muted:false,videoEnabled:true,peerCameraEnabled:!!session.peerCamera,
    startedAt:started,connectedAt:started,elapsedMs:Math.max(0,now-started),now,answer:'v=0\r\n',answerSeq:1,candidates:[],stats:{video:{expected:true,cameraRunning:true,displayFrameWidth:640,displayFrameHeight:360,framesSent:10,outKbps:300,codec:'video/H264',encoderImplementation:'mock',remoteVideoActive:false},audio:{expected:true,audioRecordStarted:true,playoutAllowed:session.mode!=='VIEW',speakerMuted:session.mode==='VIEW',outKbps:28,outPackets:100},process:{pid:0,rssMb:0,cpuTicks:0}}});
  }
  if(p==='/intercom/browserdiag'&&req.method==='POST'){diagCalls++;return sendJson(res,{ok:true});}
  if(p==='/intercom/state')return sendJson(res,session?{state:session.state,mode:session.mode}:{state:'IDLE'});
  if(p==='/logs'){res.writeHead(200,{'Content-Type':'text/plain; charset=utf-8'});return res.end('');}
  if(p==='/diagnostics'){res.writeHead(200,{'Content-Type':'text/plain; charset=utf-8'});return res.end('');}
  // 静态资源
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

const mockInit=()=>{
 window.__mock={gum:[],audioTracks:[],videoTracks:[],pcs:[],videoTransceivers:[],addTracks:[],offers:0,localDescriptions:0,remoteDescriptions:0,replaceLog:[],fail:{audio:false,video:false,videoNext:false,replace:false},remoteTracks:[],requests:[]};
 try{Object.defineProperty(window,'isSecureContext',{value:true,configurable:true});}catch(e){}
 const drawMock=(canvas,label,from,to)=>{
  const c=canvas.getContext('2d');let n=0;
  const draw=()=>{
   n++;const g=c.createLinearGradient(0,0,canvas.width,canvas.height);g.addColorStop(0,from);g.addColorStop(1,to);c.fillStyle=g;c.fillRect(0,0,canvas.width,canvas.height);
   c.fillStyle='rgba(255,255,255,.12)';for(let i=0;i<7;i++){c.beginPath();c.arc((i*97+n*3)%canvas.width,(i*61+40)%canvas.height,18+i*5,0,Math.PI*2);c.fill();}
   c.fillStyle='rgba(255,255,255,.9)';c.font='bold '+Math.round(canvas.width/16)+'px -apple-system,Arial';c.textAlign='center';c.fillText(label,canvas.width/2,canvas.height/2);
   if(n<3000)setTimeout(draw,100);
  };draw();return canvas;
 };
 window.__attachRemoteVideo=function(){
  const c=drawMock(document.createElement('canvas'),'Redmi 画面（Mock）','#1b4d5a','#10202a');c.width=960;c.height=540;
  const real=document.createElement('canvas');real.width=960;real.height=540;const rc=real.getContext('2d');
  const g=rc.createLinearGradient(0,0,960,540);g.addColorStop(0,'#214f63');g.addColorStop(1,'#12232e');rc.fillStyle=g;rc.fillRect(0,0,960,540);
  rc.fillStyle='rgba(255,255,255,.14)';rc.beginPath();rc.arc(250,180,95,0,Math.PI*2);rc.fill();rc.fillStyle='rgba(255,255,255,.1)';rc.fillRect(480,90,340,300);
  rc.fillStyle='#fff';rc.font='bold 52px -apple-system,Arial';rc.textAlign='center';rc.fillText('红米实时画面（Mock）',480,490);
  const s=real.captureStream(10);const t=s.getVideoTracks()[0];window.__mock.remoteTracks.push(t);
  if(typeof icPc!=='undefined'&&icPc&&typeof icPc.ontrack==='function')icPc.ontrack({track:t,streams:[s],transceiver:{mid:'0',direction:'recvonly'}});
  return {w:960,h:540};
 };
 const md=navigator.mediaDevices||{};
 md.getUserMedia=async(constraints)=>{
  const audio=!!(constraints&&constraints.audio),video=!!(constraints&&constraints.video);
  window.__mock.gum.push({constraints,at:Date.now()});
  if(audio&&window.__mock.fail.audio){const e=new Error('Permission denied');e.name='NotAllowedError';throw e;}
  if(video&&(window.__mock.fail.video||window.__mock.fail.videoNext)){if(window.__mock.fail.videoNext)window.__mock.fail.videoNext=false;const e=new Error('Camera permission denied');e.name='NotAllowedError';throw e;}
  const tracks=[];
  if(audio){
   const tr={id:'mock-mic-'+(window.__mock.audioTracks.length+1),kind:'audio',label:'Mock 麦克风',enabled:true,readyState:'live',stopped:false,muted:false,
    stop(){this.stopped=true;this.readyState='ended';},clone(){return Object.assign({},this,{stop(){}});},addEventListener(){},removeEventListener(){},getSettings(){return{}}};
   window.__mock.audioTracks.push(tr);tracks.push(tr);
  }
  if(video){
   const facing=(constraints.video&&constraints.video.facingMode&&constraints.video.facingMode.ideal)||'user';
   const c=document.createElement('canvas');c.width=360;c.height=480;
   const ctx=c.getContext('2d');let n=0;
   const draw=()=>{n++;const g=ctx.createLinearGradient(0,0,360,480);g.addColorStop(0,facing==='user'?'#3a4f7a':'#6a4a3a');g.addColorStop(1,'#14161d');ctx.fillStyle=g;ctx.fillRect(0,0,360,480);
    ctx.fillStyle='rgba(255,255,255,.22)';ctx.beginPath();ctx.arc(180,160+n%10,70,0,Math.PI*2);ctx.fill();ctx.fillRect(70,260,220,160);
    ctx.fillStyle='#fff';ctx.font='bold 24px -apple-system,Arial';ctx.textAlign='center';ctx.fillText(facing==='user'?'iPhone 前置（Mock）':'iPhone 后置（Mock）',180,450);
    if(n<3000)setTimeout(draw,100);};draw();
   const s=c.captureStream(10);const t=s.getVideoTracks()[0];
   try{t.__mockFacing=facing;t.__mockStream=s;}catch(e){}
   window.__mock.videoTracks.push(t);tracks.push(t);
  }
  const stream={id:'mock-stream-'+Date.now(),getTracks:()=>tracks.slice(),getAudioTracks:()=>tracks.filter(t=>t.kind==='audio'),getVideoTracks:()=>tracks.filter(t=>t.kind==='video')};
  tracks.forEach(t=>{try{t.__stream=stream;}catch(e){}});
  return stream;
 };
 try{Object.defineProperty(navigator,'mediaDevices',{value:md,configurable:true});}catch(e){}
 class MockSender{
  constructor(kind,tr){this.kind=kind;this.transceiver=tr;this.track=null;}
  async replaceTrack(t){
   window.__mock.replaceLog.push({kind:this.kind,kindTrack:t?t.kind:null,id:t?t.id:null,facing:t&&t.__mockFacing||null,at:Date.now()});
   if(window.__mock.fail.replace){const e=new Error('replaceTrack failed');e.name='NotSupportedError';throw e;}
   this.track=t;this.transceiver.currentDirection=this.transceiver.direction;
  }
  getParameters(){return{encodings:[{}],degradationPreference:null};}
  async setParameters(){return true;}
  getStreams(){return[];}
 }
 class MockTransceiver{
  constructor(kind,direction,mid){this.kind=kind;this.direction=direction;this.currentDirection=direction;this.mid=String(mid);this.sender=new MockSender(kind,this);this.receiver={track:()=>null};this.stopped=false;}
  setDirection(d){this.direction=d;return true;} getMediaType(){return this.kind==='audio'?'MEDIA_TYPE_AUDIO':'MEDIA_TYPE_VIDEO';}
  getMid(){return this.mid;} getSender(){return this.sender;} getReceiver(){return this.receiver;} isStopped(){return this.stopped;} stop(){this.stopped=true;}
  setCodecPreferences(){}
 }
 class MockRTCPeerConnection{
  constructor(cfg){this.cfg=cfg;this.connectionState='new';this.iceConnectionState='new';this.signalingState='stable';this.transceivers=[];this.closed=false;this.ontrack=null;this.localDescription=null;this.remoteDescription=null;window.__mock.pcs.push(this);}
  addTrack(track,stream){const tr=new MockTransceiver(track.kind,'sendrecv',this.transceivers.length);tr.sender.track=track;this.transceivers.push(tr);window.__mock.addTracks.push({kind:track.kind,id:track.id});return tr.sender;}
  addTransceiver(kindOrTrack,direction){const kind=typeof kindOrTrack==='string'?kindOrTrack:kindOrTrack.kind;const dir=direction&&direction.direction||direction||'sendrecv';const tr=new MockTransceiver(kind,dir,this.transceivers.length);this.transceivers.push(tr);if(kind==='video')window.__mock.videoTransceivers.push(tr);return tr;}
  async createOffer(opts){window.__mock.offers++;this.lastOfferOpts=opts;return{type:'offer',sdp:'v=0\r\no=mock 1 1 IN IP4 127.0.0.1\r\n'};}
  async setLocalDescription(d){window.__mock.localDescriptions++;this.localDescription=d;this.signalingState='have-local-offer';}
  async setRemoteDescription(d){window.__mock.remoteDescriptions++;this.remoteDescription=d;this.signalingState='stable';this.connectionState='connected';this.iceConnectionState='connected';try{if(this.oniceconnectionstatechange)this.oniceconnectionstatechange();if(this.onconnectionstatechange)this.onconnectionstatechange();}catch(e){}}
  async addIceCandidate(){return true;}
  async getStats(){return new Map();}
  close(){this.closed=true;this.connectionState='closed';}
 }
 window.RTCPeerConnection=MockRTCPeerConnection;
 window.__mockSnapshot=()=>({
  gum:window.__mock.gum.map(x=>x.constraints),audioTracks:window.__mock.audioTracks.map(t=>({id:t.id,enabled:t.enabled,stopped:t.stopped,readyState:t.readyState})),
  videoTracks:window.__mock.videoTracks.map(t=>({id:t.id,facing:t.__mockFacing||'',stopped:t.stopped!==true&&t.readyState!=='ended'?false:true,readyState:t.readyState})),
  addTracks:window.__mock.addTracks.slice(),videoTransceivers:window.__mock.videoTransceivers.map(t=>({direction:t.direction,currentDirection:t.currentDirection,track:t.sender.track?t.sender.track.id:null,senderKind:t.sender.track?t.sender.track.kind:null})),
  offers:window.__mock.offers,localDescriptions:window.__mock.localDescriptions,remoteDescriptions:window.__mock.remoteDescriptions,replaceLog:window.__mock.replaceLog.slice(),
  pcs:window.__mock.pcs.map(p=>({closed:p.closed,connectionState:p.connectionState,iceConnectionState:p.iceConnectionState,transceivers:p.transceivers.map(t=>({kind:t.kind,direction:t.direction,currentDirection:t.currentDirection,track:t.sender.track?t.sender.track.id:null}))})),
  icSid:typeof icSid!=='undefined'?icSid:null,icMode:typeof icMode!=='undefined'?icMode:null,icLocalCameraOn:typeof icLocalCameraOn!=='undefined'&&!!icLocalCameraOn,icMuted:typeof icMuted!=='undefined'&&!!icMuted,icLocalMuted:typeof icLocalMuted!=='undefined'&&!!icLocalMuted,icSwappedMain:typeof icSwappedMain!=='undefined'&&!!icSwappedMain,icLocalCamFacing:typeof icLocalCamFacing!=='undefined'?icLocalCamFacing:'',icPip:typeof icPip!=='undefined'?{x:icPip.x,y:icPip.y}:{},
  stateText:(document.getElementById('icState')||{}).textContent||''
 });
};

const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true,args:['--no-sandbox','--autoplay-policy=no-user-gesture-required']});
async function openFamily(){
 resetMock();
 const ctx=await browser.newContext({viewport:{width:430,height:932},deviceScaleFactor:2,isMobile:true,hasTouch:true,userAgent:'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1'});
 await ctx.addInitScript(mockInit);
 const page=await ctx.newPage();
 page.on('request',r=>{if(!r.url().startsWith(ORIGIN))results.requests.push(r.url());});
 page.on('pageerror',e=>{results.pageErrors.push(String(e));results.errors.push(String(e));});
 page.on('console',m=>{if(m.type()==='error'||m.type()==='warning')results.console.push(m.type()+': '+m.text());});
 await page.goto(ORIGIN+'/',{waitUntil:'domcontentloaded',timeout:20000});
 await page.waitForTimeout(700);
 await page.locator('.dock-item[data-tab=family]').click();
 await page.waitForTimeout(450);
 return {ctx,page};
}
async function waitConnected(page){
 try{
  await page.waitForFunction(()=>typeof icSid!=='undefined'&&icSid&&typeof icPc!=='undefined'&&icPc&&icPc.connectionState==='connected'&&icAnswerApplied,null,{timeout:8000});
 }catch(e){
  const dbg=await page.evaluate(()=>({sid:typeof icSid!=='undefined'?icSid:null,mode:typeof icMode!=='undefined'?icMode:null,starting:typeof icStarting!=='undefined'?icStarting:null,pcs:window.__mock?window.__mock.pcs.map(p=>({cs:p.connectionState,ice:p.iceConnectionState})):null,state:(document.getElementById('icState')||{}).textContent,toast:(document.getElementById('toast')||{}).textContent,mock:window.__mockSnapshot?window.__mockSnapshot():null}));
  throw new Error(e.message+' DEBUG='+JSON.stringify(dbg));
 }
 await page.waitForTimeout(400);
}
async function snap(page,name){await page.screenshot({path:path.join(SHOTS,name)});results.screenshots.push({file:'P6/screenshots/'+name,mock:true});console.log('SHOT',name);}
const mock=page=>page.evaluate(()=>window.__mockSnapshot());

try{
 // ---------- 1) VIDEO：默认仅麦克风、摄像头关闭、五键控制、独立控制与 PIP ----------
 {
  const {ctx,page}=await openFamily();
  await page.locator('[data-ic-start=video]').click();
  await waitConnected(page);
  await page.evaluate(()=>window.__attachRemoteVideo());
  await page.waitForTimeout(500);
  let s=await mock(page);
  assert(s.icSid&&s.icMode==='video','video session active');
  assert(s.gum.length===1&&!!s.gum[0].audio&&!s.gum[0].video,'VIDEO start must request microphone only (camera off by default): '+JSON.stringify(s.gum));
  assert(s.audioTracks.length===1&&s.audioTracks[0].enabled&&!s.audioTracks[0].stopped,'mic track live');
  assert(s.videoTracks.length===0&&s.replaceLog.length===0,'no camera captured at start');
  assert(s.addTracks.some(x=>x.kind==='audio')&&!s.addTracks.some(x=>x.kind==='video'),'only audio addTrack at start');
  const trV=s.videoTransceivers[0];
  assert(trV&&trV.direction==='sendrecv'&&!trV.senderKind,'video transceiver pre-negotiated sendrecv without local track');
  assert(await page.locator('#icWrapSound').isVisible(),'sound visible');
  assert(await page.locator('#icWrapMic').isVisible(),'mic visible');
  assert(await page.locator('#icWrapCam').isVisible(),'camera visible');
  assert(await page.locator('#icWrapFlip').isVisible(),'flip visible');
  assert(await page.locator('#icHangupBtn').isVisible(),'hangup visible');
  assert(await page.locator('#icFlipBtn').isDisabled(),'flip disabled while camera off');
  assert(await page.locator('#localPreviewWrap').isHidden(),'local preview hidden while camera off');
  assert(await page.evaluate(()=>!!document.getElementById('remoteVideo').srcObject),'remote video stream attached');
  rec('video_start_default_camera_off',{gum:s.gum,addTracks:s.addTracks,videoTransceiver:trV,flipDisabled:true,previewHidden:true});

  // 开启摄像头：仅申请 video，replaceTrack 不重新协商；前台镜像预览
  await page.locator('#icCameraBtn').click();
  await page.waitForFunction(()=>typeof icLocalCameraOn!=='undefined'&&icLocalCameraOn&&typeof icLocalCamTrack!=='undefined'&&icLocalCamTrack,null,{timeout:5000});
  await page.waitForTimeout(600);
  s=await mock(page);
  const gv=s.gum[s.gum.length-1];
  assert(gv&&!gv.audio&&gv.video&&gv.video.facingMode.ideal==='user','camera on requests front video only: '+JSON.stringify(gv));
  assert(s.videoTracks.length===1&&!s.videoTracks[0].stopped,'camera track live');
  assert(s.replaceLog.length===1&&s.replaceLog[0].kind==='video'&&s.replaceLog[0].facing==='user','replaceTrack bound front camera track: '+JSON.stringify(s.replaceLog));
  assert(s.offers===1&&s.localDescriptions===1,'camera enable must not renegotiate');
  assert(s.videoTransceivers[0].track===s.videoTracks[0].id,'video transceiver sender has camera track');
  assert(await page.locator('#localPreviewWrap').isVisible(),'local preview visible');
  assert(await page.locator('#localPreview').evaluate(e=>e.classList.contains('mirror')&&e.muted),'front preview mirrored and muted');
  assert(!(await page.locator('#icFlipBtn').isDisabled()),'flip enabled after camera on');
  assert(actionCalls.some(a=>a.action==='peer_camera_on'),'backend notified peer_camera_on');
  await page.waitForTimeout(1400);
  await snap(page,'p62-iphone-video-call-mock.png');
  rec('video_camera_on',{gum:gv,replace:s.replaceLog,videoTransceivers:s.videoTransceivers,offers:s.offers,peerCameraAction:true});

  // 麦克风静音：只影响 iPhone 音频 track，不影响摄像头与本地接收声音
  await page.locator('#icMicBtn').click();await page.waitForTimeout(250);
  s=await mock(page);
  assert(s.icMuted&&s.audioTracks[0].enabled===false,'iPhone mic disabled');
  assert(s.videoTracks[0].stopped===false&&s.icLocalCameraOn&&s.icLocalMuted===false,'mic mute must not affect camera or local sound');
  assert(await page.locator('#remoteVideo').evaluate(e=>e.muted===false),'local playback of Redmi audio stays enabled while iPhone mic muted');
  assert(!actionCalls.some(a=>a.action==='mute'),'iPhone mic mute must not mute Redmi mic');
  rec('video_mic_mute_independent',{micMuted:s.icMuted,micTrackEnabled:s.audioTracks[0].enabled,cameraOn:s.icLocalCameraOn,localMuted:s.icLocalMuted,backendMuteAction:false});
  await page.locator('#icMicBtn').click();await page.waitForTimeout(200);
  s=await mock(page);assert(!s.icMuted&&s.audioTracks[0].enabled===true,'mic unmuted');

  // 本地声音开关：只影响 remoteVideo.muted，不影响麦克风与摄像头
  await page.locator('#icSoundBtn').click();await page.waitForTimeout(250);
  s=await mock(page);
  assert(s.icLocalMuted&&await page.locator('#remoteVideo').evaluate(e=>e.muted===true),'local receive sound muted');
  assert(s.audioTracks[0].enabled===true&&s.videoTracks[0].stopped===false&&s.icLocalCameraOn,'local sound mute must not affect mic/camera');
  rec('video_local_sound_independent',{localMuted:s.icLocalMuted,micEnabled:s.audioTracks[0].enabled,cameraOn:s.icLocalCameraOn});
  await page.locator('#icSoundBtn').click();await page.waitForTimeout(250);
  s=await mock(page);assert(!s.icLocalMuted&&await page.locator('#remoteVideo').evaluate(e=>e.muted===false),'local sound restored');

  // 翻转摄像头：前后镜头切换只替换视频轨，语音/麦克风/连接不中断；镜像随镜头改变
  const audioIdBefore=s.audioTracks[0].id;
  await page.locator('#icFlipBtn').click();
  await page.waitForFunction(()=>typeof icLocalCamFacing!=='undefined'&&icLocalCamFacing==='environment',null,{timeout:5000});
  await page.waitForTimeout(500);
  s=await mock(page);
  const gf=s.gum[s.gum.length-1];
  assert(gf&&!gf.audio&&gf.video&&gf.video.facingMode.ideal==='environment','flip requests back camera only');
  assert(s.videoTracks.length===2&&s.videoTracks[0].stopped===true&&s.videoTracks[1].stopped===false,'old camera stopped, new camera live');
  assert(s.replaceLog.length===2&&s.replaceLog[1].facing==='environment','replaceTrack switched to back camera: '+JSON.stringify(s.replaceLog));
  assert(s.audioTracks[0].id===audioIdBefore&&s.audioTracks[0].enabled&&!s.audioTracks[0].stopped,'audio track untouched by flip');
  assert(s.offers===1&&s.pcs[0].closed===false,'flip did not renegotiate or disconnect');
  assert(!(await page.locator('#localPreview').evaluate(e=>e.classList.contains('mirror'))),'back preview not mirrored');
  rec('video_flip_camera',{gum:gf,replace:s.replaceLog,videoTracks:s.videoTracks,audioTrackId:s.audioTracks[0].id,offers:s.offers,pcClosed:s.pcs[0].closed});

  // 翻转失败：保留旧摄像头与语音通话
  await page.evaluate(()=>{window.__mock.fail.videoNext=true;});
  const beforeFail=await mock(page);
  await page.locator('#icFlipBtn').click();
  await page.waitForTimeout(650);
  s=await mock(page);
  assert(s.icLocalCamFacing==='environment'&&s.icLocalCameraOn&&s.videoTracks[1].stopped===false&&s.videoTracks.length===2,'failed flip keeps current camera');
  assert(s.audioTracks[0].enabled&&!s.audioTracks[0].stopped&&!s.pcs[0].closed,'failed flip keeps audio/call');
  assert(/切换摄像头失败/.test(await page.locator('#toast').textContent()),'flip failure explicit toast');
  rec('video_flip_failure_keeps_call',{facing:s.icLocalCamFacing,cameraOn:s.icLocalCameraOn,videoTracks:s.videoTracks,audioEnabled:s.audioTracks[0].enabled,pcClosed:s.pcs[0].closed,toast:await page.locator('#toast').textContent()});

  // PIP 点击交换主副画面；拖动与边缘吸附
  await page.locator('#localPreviewWrap').click();
  await page.waitForTimeout(350);
  s=await mock(page);
  assert(s.icSwappedMain===true&&await page.locator('#videoCard').evaluate(e=>e.classList.contains('swapped')),'tap PIP swaps main/sub');
  const box=await page.locator('#remoteVideo').boundingBox();
  assert(box&&box.width<200,'remote video becomes PIP after swap: '+JSON.stringify(box));
  rec('video_pip_tap_swap',{swapped:s.icSwappedMain,remotePipBox:box});
  // 拖动当前 PIP（remoteVideo）到左侧并吸附
  await page.mouse.move(box.x+box.width/2,box.y+box.height/2);
  await page.mouse.down();
  await page.mouse.move(box.x-120,box.y+box.height/2+40,{steps:8});
  await page.mouse.up();
  await page.waitForTimeout(350);
  s=await mock(page);
  assert(s.icSwappedMain===true&&s.icPip.x!==null&&Math.abs(s.icPip.x-10)<=1,'PIP drag snaps to nearest edge: '+JSON.stringify(s.icPip));
  rec('video_pip_drag_snap',{swapped:s.icSwappedMain,pip:s.icPip,style:await page.locator('#remoteVideo').getAttribute('style')});
  // 再次点击 PIP 交换回来
  const box2=await page.locator('#remoteVideo').boundingBox();
  await page.mouse.click(box2.x+box2.width/2,box2.y+box2.height/2);
  await page.waitForTimeout(350);
  s=await mock(page);assert(s.icSwappedMain===false&&!(await page.locator('#videoCard').evaluate(e=>e.classList.contains('swapped'))),'tap PIP swaps back');
  rec('video_pip_tap_swap_back',{swapped:s.icSwappedMain});

  // 关闭自己的摄像头：停止采集并释放设备，音频/远端画面继续，隐藏小窗；后端通知 peer_camera_off
  const audioId=s.audioTracks[0].id;
  await page.locator('#icCameraBtn').click();
  await page.waitForTimeout(600);
  s=await mock(page);
  assert(s.icLocalCameraOn===false&&s.videoTracks.every(v=>v.stopped===true),'camera off stops capture and releases track');
  assert(s.replaceLog[s.replaceLog.length-1].kind==='video'&&s.replaceLog[s.replaceLog.length-1].id===null,'camera off replaceTrack(null)');
  assert(await page.locator('#localPreviewWrap').isHidden(),'PIP hidden camera off');
  assert(await page.locator('#icFlipBtn').isDisabled(),'flip disabled camera off');
  assert(s.audioTracks[0].id===audioId&&s.audioTracks[0].enabled&&!s.audioTracks[0].stopped&&!s.pcs[0].closed,'camera off keeps audio/call');
  assert(await page.evaluate(()=>!!document.getElementById('remoteVideo').srcObject),'remote video remains visible after local camera off');
  assert(actionCalls.some(a=>a.action==='peer_camera_off'),'backend notified peer_camera_off');
  rec('video_camera_off_release',{cameraTracks:s.videoTracks,audioTrack:s.audioTracks[0],previewHidden:true,flipDisabled:true,peerCameraOff:true});

  // 横屏适配（离线 Mock）
  await page.setViewportSize({width:844,height:390});await page.waitForTimeout(350);
  const land=await page.evaluate(()=>({sw:document.documentElement.scrollWidth,cw:document.documentElement.clientWidth,controlsVisible:!document.getElementById('icCallControls').hidden,videoW:document.getElementById('videoCard').getBoundingClientRect().width,videoH:document.getElementById('videoCard').getBoundingClientRect().height}));
  assert(land.sw<=land.cw&&land.controlsVisible&&land.videoW>0&&land.videoH>0,'landscape layout fits: '+JSON.stringify(land));
  rec('video_landscape_layout',land);
  await page.setViewportSize({width:430,height:932});await page.waitForTimeout(350);

  // 挂断：释放所有本地轨道/PC/小窗
  await page.locator('#icHangupBtn').click();await page.waitForTimeout(500);
  s=await mock(page);
  assert(!s.icSid&&s.pcs.every(p=>p.closed),'hangup closes PC and clears session');
  assert(s.audioTracks.every(t=>t.stopped)&&s.videoTracks.every(t=>t.stopped),'hangup stops local tracks');
  assert(await page.locator('#localPreviewWrap').isHidden(),'preview hidden after hangup');
  assert(actionCalls.some(a=>a.action==='stop'),'hangup posted stop');
  rec('video_hangup_cleanup',{pcClosed:s.pcs[0].closed,audioTracks:s.audioTracks,videoTracks:s.videoTracks,stopPosted:true});
  await ctx.close();
 }

 // ---------- 2) 摄像头权限拒绝：语音继续 ----------
 {
  const {ctx,page}=await openFamily();
  await page.locator('[data-ic-start=video]').click();await waitConnected(page);
  await page.evaluate(()=>{window.__mock.fail.video=true;});
  await page.locator('#icCameraBtn').click();await page.waitForTimeout(600);
  const s=await mock(page);
  assert(s.icSid&&!s.icLocalCameraOn&&s.audioTracks[0].enabled&&!s.pcs[0].closed,'camera denied keeps voice call');
  assert(/无法开启摄像头/.test(await page.locator('#toast').textContent()),'camera denial explicit');
  assert(await page.locator('#localPreviewWrap').isHidden(),'preview hidden on denial');
  rec('video_camera_permission_denied',{stillActive:!!s.icSid,cameraOn:s.icLocalCameraOn,micEnabled:s.audioTracks[0].enabled,toast:await page.locator('#toast').textContent()});
  await ctx.close();
 }

 // ---------- 3) 麦克风权限拒绝：明确提示且不发起真实会话 ----------
 {
  const {ctx,page}=await openFamily();
  await page.evaluate(()=>{window.__mock.fail.audio=true;});
  await page.locator('[data-ic-start=video]').click();
  await page.waitForTimeout(900);
  const s=await mock(page);
  assert(!s.icSid&&startCalls.length===0,'mic denied must not call /intercom/start: '+JSON.stringify(startCalls));
  assert(/麦克风不可用/.test(s.stateText),'mic denial explicit state: '+s.stateText);
  assert(s.gum.length>=1&&s.gum[0].audio,'mic attempted');
  rec('video_microphone_permission_denied',{stateText:s.stateText,startCalls:startCalls.length,gum:s.gum});
  await ctx.close();
 }

 // ---------- 4) VOICE：仅麦克风、不创建视频能力/不申请摄像头 ----------
 {
  const {ctx,page}=await openFamily();
  await page.locator('[data-ic-start=voice]').click();await waitConnected(page);
  let s=await mock(page);
  assert(s.icMode==='voice'&&s.gum.length===1&&s.gum[0].audio&&!s.gum[0].video,'VOICE requests microphone only');
  assert(s.videoTransceivers.length===0&&!s.addTracks.some(x=>x.kind==='video'),'VOICE creates no video transceiver/track');
  assert(await page.locator('#icWrapCam').isHidden()&&await page.locator('#icWrapFlip').isHidden(),'VOICE hides camera/flip controls');
  assert(await page.locator('#icWrapMic').isVisible()&&await page.locator('#icWrapSound').isVisible()&&await page.locator('#icHangupBtn').isVisible(),'VOICE controls');
  assert(await page.locator('#icWrapSound').isVisible(),'sound visible');
  await page.waitForTimeout(1800);
  await snap(page,'p62-iphone-voice-call-mock.png');
  await page.locator('#icMicBtn').click();await page.waitForTimeout(200);
  s=await mock(page);assert(s.icMuted&&s.audioTracks[0].enabled===false&&!s.icLocalMuted,'voice mic mute independent');
  await page.locator('#icSoundBtn').click();await page.waitForTimeout(200);
  s=await mock(page);assert(s.icLocalMuted&&s.audioTracks[0].enabled===false,'voice sound mute independent');
  rec('voice_mode',{gum:s.gum,videoTransceivers:s.videoTransceivers.length,addTracks:s.addTracks,micMuted:s.icMuted,localMuted:s.icLocalMuted});
  await page.locator('#icHangupBtn').click();await page.waitForTimeout(400);
  s=await mock(page);assert(!s.icSid&&s.audioTracks.every(t=>t.stopped),'voice hangup cleanup');
  await ctx.close();
 }

 // ---------- 5) VIEW：保持原有 P4.3 语义（不申请麦克风/摄像头；仅 sound/hangup） ----------
 {
  const {ctx,page}=await openFamily();
  await page.locator('[data-ic-start=view]').click();await waitConnected(page);
  let s=await mock(page);
  assert(s.icMode==='view'&&s.gum.length===0,'VIEW requests no microphone/camera');
  assert(s.audioTracks.length===0&&s.videoTracks.length===0,'VIEW has no local tracks');
  assert(s.pcs[0].transceivers.some(t=>t.kind==='video'&&t.direction==='recvonly')&&s.pcs[0].transceivers.some(t=>t.kind==='audio'&&t.direction==='recvonly'),'VIEW remains recvonly video+audio: '+JSON.stringify(s.pcs[0].transceivers));
  assert(await page.locator('#icWrapMic').isHidden()&&await page.locator('#icWrapCam').isHidden()&&await page.locator('#icWrapFlip').isHidden(),'VIEW hides mic/camera/flip');
  assert(await page.locator('#icWrapSound').isVisible()&&await page.locator('#icHangupBtn').isVisible(),'VIEW sound+hangup only');
  await page.waitForTimeout(1600);
  await snap(page,'p62-iphone-view-mock.png');
  await page.locator('#icSoundBtn').click();await page.waitForTimeout(200);
  s=await mock(page);assert(s.icLocalMuted,'VIEW local mute still works');
  rec('view_mode_regression',{gum:s.gum.length,transceivers:s.pcs[0].transceivers,localMuted:s.icLocalMuted});
  await page.locator('#icHangupBtn').click();await page.waitForTimeout(400);
  await ctx.close();
 }

 // ---------- 6) Redmi 通话界面 Mock 截图（与 CallOverlayView 设计一致，不代表真实通话） ----------
 {
  const ctx=await browser.newContext({viewport:{width:1600,height:720},deviceScaleFactor:1});
  const page=await ctx.newPage();
  async function redmiMock(kind){
   await page.setContent(`<!doctype html><html><head><meta charset="utf-8"><style>
    html,body{margin:0;width:1600px;height:720px;background:#08080a;overflow:hidden;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
    .stage{position:relative;width:1600px;height:720px;background:#08080a;overflow:hidden}
    .remote{position:absolute;top:0;height:720px;width:405px;left:597px;background:#000;display:flex;align-items:center;justify-content:center}
    .phone{width:405px;height:720px;background:linear-gradient(160deg,#4a5f8a,#171a24);position:relative;overflow:hidden}
    .phone:before{content:"";position:absolute;width:210px;height:210px;border-radius:50%;background:rgba(255,255,255,.18);left:98px;top:160px}
    .phone:after{content:"";position:absolute;width:270px;height:260px;border-radius:48px;background:rgba(255,255,255,.12);left:68px;top:350px}
    .phone span{position:absolute;bottom:48px;width:100%;text-align:center;color:rgba(255,255,255,.85);font-size:22px;font-weight:600}
    .avatar{position:absolute;left:50%;top:300px;transform:translate(-50%,-50%);width:224px;height:224px;border-radius:50%;background:#2C2C2E;display:flex;align-items:center;justify-content:center}
    .avatar svg{width:112px;height:112px;fill:#E5E5EA}
    .msg{position:absolute;left:0;width:100%;top:438px;text-align:center;color:#F5F5F7;font-size:34px;font-weight:500}
    .sub{position:absolute;left:0;width:100%;top:490px;text-align:center;color:#8E8E93;font-size:24px;font-weight:500}
    .pill{position:absolute;left:48px;top:32px;height:52px;border-radius:26px;background:rgba(0,0,0,.67);color:#F5F5F7;font-size:26px;font-weight:500;display:flex;align-items:center;padding:0 26px 0 20px;gap:12px}
    .dot{width:12px;height:12px;border-radius:50%;background:#30D158}
    .hang{position:absolute;left:680px;top:606px;width:240px;height:78px;border-radius:39px;background:#FF3B30;display:flex;align-items:center;justify-content:center;gap:12px;color:#fff;font-size:31px;font-weight:700}
    .hang svg{width:38px;height:38px;stroke:#fff;stroke-width:2.6;fill:none;stroke-linecap:round;stroke-linejoin:round}
    .voice-title{position:absolute;left:0;width:100%;top:398px;text-align:center;color:#F5F5F7;font-size:42px;font-weight:700}
    .voice-time{position:absolute;left:0;width:100%;top:456px;text-align:center;color:#8E8E93;font-size:38px;font-weight:500;font-variant-numeric:tabular-nums}
   </style></head><body><div class="stage">${kind==='voice'?`
     <div class="avatar"><svg viewBox="0 0 24 24"><rect x="8" y="2" width="8" height="12" rx="4"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3M8 21h8" fill="none" stroke="#E5E5EA" stroke-width="2" stroke-linecap="round"/></svg></div>
     <div class="voice-title">语音通话中</div><div class="voice-time">00:12</div>`:kind==='off'?`
     <div class="avatar"><svg viewBox="0 0 24 24"><circle cx="12" cy="7" r="4"/><path d="M4 21c0-5 3.6-8 8-8s8 3 8 8z"/></svg></div>
     <div class="msg">对方已关闭摄像头</div><div class="sub">语音保持连接</div>`:`
     <div class="remote"><div class="phone"><span>iPhone 画面（Mock）</span></div></div>`}
     <div class="pill"><span class="dot"></span>${kind==='voice'?'语音通话中':(kind==='off'?'视频通话中':'视频通话中')} · 00:12</div>
     <div class="hang"><svg viewBox="0 0 24 24"><path d="M5 13c4-4 10-4 14 0"/><path d="M5 13l2 3M19 13l-2 3"/></svg>挂断</div>
    </div></body></html>`);
   await page.waitForTimeout(150);
  }
  await redmiMock('video');await snap(page,'p62-redmi-video-call-mock.png');
  await redmiMock('off');await snap(page,'p62-redmi-video-peer-camera-off-mock.png');
  await redmiMock('voice');await snap(page,'p62-redmi-voice-call-mock.png');
  await ctx.close();
 }

 rec('done',{ok:true,errors:results.errors,externalRequests:results.requests});
 results.finishedAt=new Date().toISOString();
} catch(e){
 results.errors.push(String(e&&e.stack||e));console.error('FAILED',e);process.exitCode=1;
} finally {
 fs.writeFileSync(path.join(VERIFY,'p62-offline-media-test.json'),JSON.stringify(results,null,2));
 await browser.close();server.close();
}
