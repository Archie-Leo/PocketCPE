// ===== P4/P6 家庭实时对讲（沿用既有 WebRTC 信令、自适应画质、ICE Restart 与资源释放；P6 仅重构 UI/状态模型） =====
const el=id=>document.getElementById(id);
let icSid=null,icMode=null,icPc=null,icLocal=null,icPollTimer=null,icPollBusy=false,icStarting=false;
let icAnswerApplied=false,icMuted=false,icVideoOn=true,icLastStatsAt=0;
let icDiag=null,icStatsBusy=false,icDiagSentAt=0;
let icServerCandSeen=new Set(),icCandQueue=[],icCandSending=false,icPendingLocalCands=[];
let icRemoteTracks=new Map(),icRemoteStream=null,icVideoTrack=null,icAudioTrack=null;
let icPlayOk=false,icPlayBlocked=false,icPlayError='',icPlayAttempts=0;
let icPrevRedmi=null,icPrevBrowserStats=null,icPrevBrowserAt=0;
let icChain=[],icDiagnosis=[];
let icStableTimer=null,icLastAnswerSdp='';
let icAnswerSeq=0,icAwaitingAnswer=false,icBundlingOffer=false,icPollGen=0;
let icQualityMode='auto',icQualityTier=2,icQualityCap=4,icQualityLabel='标清',icQualityReason='init',icQualityPaused=false,icQualityTargetKbps=600;
let icUserStopped=false,icIceRestartInFlight=false,icIceRestartTimer=null,icIceRestartCount=0,icIceRestartMax=2;
let icReconnect={attempt:0,timer:null,active:false,reason:'',nextAt:0,max:3};
let icFreeze={count:0,totalMs:0,active:false,startAt:0,lastDecoded:-1,lastChangeAt:0,lastSampleAt:0};
let icPollActiveMs=750,icPollConnectingMs=120;
let icUrlCodec=(typeof location!=='undefined'&&((new URLSearchParams(location.search||'').get('vcodec'))||(location.hash&&location.hash.indexOf('vcodec=')>=0?(new URLSearchParams(location.hash.slice(1)).get('vcodec')||''):'')||'')).toLowerCase();
let icH264Blocked=false;
function icPreferredCodec(){if(icUrlCodec)return icUrlCodec;if(icH264Blocked)return 'vp8';return 'h264';}
let icForcedCodec=icPreferredCodec();
let icLocalMuted=false,icAttachTimer=null;
const icVideoEl=el('remoteVideo');
// P6.2 双向视频通话：iPhone 本地摄像头（默认关闭，用户主动开启）、预览小窗拖动/吸附/交换主副画面
let icLocalCamTrack=null,icLocalCameraOn=false,icLocalCamFacing='user',icLocalPreviewVisible=false;
let icVideoTransceiver=null,icCamBusy=false,icFlipBusy=false,icSwappedMain=false;
let icCamError='',icFlipError='',icPip={x:null,y:null,dragging:false,moved:false,startX:0,startY:0,left:0,top:0,pointerId:null};

// ---------- P6.2 媒体状态与能力模型 ----------
const icCapabilities={
  remoteVideo:true,       // 红米摄像头 -> iPhone
  remoteAudio:true,       // 红米现场声音 -> iPhone
  localMicrophone:true,   // iPhone 麦克风 -> 红米（VOICE/VIDEO）
  localCamera:true,       // iPhone 摄像头 -> 红米（P6.2 VIDEO 双向视频）
  cameraFlip:true,        // iPhone 前后镜头翻转
  bidirectionalVideo:true,// 双向视频通话
  remotePlaybackSupported:true, // P6.2：仅 VIDEO/VOICE 真实通话期间红米扬声器播放 iPhone 声音；VIEW 永远禁播
  localPreview:true,      // iPhone 本地预览悬浮小窗
  recording:false         // 不提供录音/录像/回放
};
const icMediaState={
  remoteVideoEnabled:false,       // 红米摄像头画面是否开启
  remoteAudioEnabled:false,       // iPhone 是否正在播放红米现场声音
  localCameraEnabled:false,       // iPhone 是否向红米发送摄像头画面
  localMicrophoneEnabled:false,   // iPhone 是否向红米发送麦克风声音
  cameraFacing:'front',           // front/back
  localPreviewVisible:false,      // iPhone 本地预览小窗可见
  remotePlaybackSupported:true,   // 红米是否支持播放远端声音（仅 VIDEO/VOICE）
  bidirectionalVideoSupported:true // 是否支持双向视频
};
function icMergeCapabilities(server){
  if(!server)return;
  ['remoteVideo','remoteAudio','localMicrophone','localCamera','cameraFlip','bidirectionalVideo','remotePlaybackSupported','localPreview','recording'].forEach(k=>{
    if(typeof server[k]==='boolean')icCapabilities[k]=server[k];
  });
  icUpdateMediaState();
}
function icUpdateMediaState(){
  icMediaState.remoteVideoEnabled=!!icSid&&icVideoMode()&&!!icVideoOn;
  icMediaState.remoteAudioEnabled=!!icSid&&icPlaysRemoteAudio()&&!icLocalMuted&&!icPlayBlocked;
  icMediaState.localCameraEnabled=!!(icSid&&icMode==='video'&&icLocalCameraOn&&icLocalCamTrack&&icLocalCamTrack.readyState==='live');
  icMediaState.localMicrophoneEnabled=!!icSid&&icAudioMode()&&!icMuted&&!!icLocal;
  icMediaState.cameraFacing=icLocalCamFacing==='environment'?'back':'front';
  icMediaState.localPreviewVisible=!!(icSid&&icMode==='video'&&icLocalCameraOn&&icLocalPreviewVisible);
  icMediaState.remotePlaybackSupported=icCapabilities.remotePlaybackSupported===true;
  icMediaState.bidirectionalVideoSupported=icCapabilities.bidirectionalVideo===true;
  if(typeof icRenderChrome==='function')icRenderChrome();
}
window.P6_MEDIA={state:icMediaState,capabilities:icCapabilities,mergeCapabilities:icMergeCapabilities};

function icDiagInit(){
 return {startedAt:Date.now(),offerAt:0,answerAt:0,gatheringState:'',iceConnectionState:'',connectionState:'',signalingState:'',
  localCandidates:[],localTypes:{},localTotal:0,localEnd:false,candidateErrors:[],
  serverCandidatesReceived:0,serverCandidatesAdded:0,serverCandidatesFailed:0,addErrors:[],answerError:'',pollErrors:[],
  serverTypes:{},serverCandidates:[],
  pair:null,pairs:[],pairCount:0,selectedCandidatePairId:'',transport:{},
  statsLocalCandidates:0,statsRemoteCandidates:0,statsError:'',diagPosts:0,diagPostFail:0,lastStatsAt:0,
  trackEvents:[],playOk:false,playBlocked:false,playError:'',playAttempts:0,
  inbound:{video:null,audio:null},outbound:{audio:null},remoteInbound:{video:null,audio:null},codecs:[],
  browserDelta:{},redmiSummary:null,redmiDelta:{},redmiSamples:0,redmiTs:0,
  progress:{},stages:[],diagnosis:[],sessionState:null,lastPayloadBytes:0,
  timings:{}, freeze:{count:0,totalMs:0,currentMs:0,active:false}, iceRestartCount:0, reconnectAttempts:0, codecPref:'',localMuted:false};
}
function icVideoMode(){return icMode==='view'||icMode==='video';}
function icAudioMode(){return icMode==='voice'||icMode==='video';} // 浏览器麦克风采集/发送模式（VIEW 不申请麦克风）
function icPlaysRemoteAudio(){return icMode==='view'||icMode==='voice'||icMode==='video';}
function icSafeErr(e){return (e&&e.name?e.name+':':'')+(e&&e.message?e.message:String(e||''));}
function icSetState(text,cls){const s=el('icState');if(s){s.textContent=text;s.className='sr-only';s.setAttribute('data-cls',cls||'');}if(typeof icRenderChrome==='function')icRenderChrome();}
function icSetBanner(text){const b=el('icBanner');if(b){b.textContent=text;b.className=(arguments[1]||'dim');}}
function icQueueLocalCandidate(sid,cand){
 if(!icDiag||!sid||!cand)return;
 icCandQueue.push({sid,candidate:cand});
 icPumpCandQueue();
}
async function icPumpCandQueue(){
 if(icCandSending)return;icCandSending=true;
 let first=true;
 while(icCandQueue.length){
  await new Promise(r=>setTimeout(r,first?40:120));first=false;
  const batch=icCandQueue.splice(0,16);if(!batch.length)break;
  let ok=false,lastErr='';
  for(let n=0;n<3&&!ok;n++){
   try{
    const r=await icPost('intercom/signal',{sid:batch[0].sid,type:'candidates',candidates:batch.map(x=>x.candidate)});
    ok=!!(r&&r.ok);if(!ok)lastErr=(r&&r.error)||'fail';
    if(ok&&icDiag){if(!icDiag.timings.firstCandidateSentAt)icDiag.timings.firstCandidateSentAt=Date.now();}
   }catch(e){lastErr=icSafeErr(e);}
   if(!ok)await new Promise(r=>setTimeout(r,400));
  }
  if(!ok&&icDiag&&icDiag.candidateErrors.length<10)icDiag.candidateErrors.push('signal:'+lastErr);
 }
 icCandSending=false;
}
function icCandBrief(c){
 const s=(c&&c.candidate)?c.candidate:((typeof c==='string')?c:'');
 const p=s.trim().split(/\s+/);
 let type='';for(let i=0;i+1<p.length;i++){if(p[i]==='typ')type=p[i+1];}
 return {text:s,proto:p[2]||'',addr:p[4]||'',port:p[5]||'',type:type||'?',sdpMid:(c&&c.sdpMid!==undefined&&c.sdpMid!==null)?c.sdpMid:'',sdpMLineIndex:(c&&c.sdpMLineIndex!==undefined&&c.sdpMLineIndex!==null)?c.sdpMLineIndex:null};
}
function icCandSummary(b){return b.proto+' '+b.addr+':'+b.port+' typ='+b.type;}
async function icFetch(url,opts,timeoutMs){
 const ctl=(typeof AbortController!=='undefined')?new AbortController():null;
 let timer=null;
 if(ctl)timer=setTimeout(()=>{try{ctl.abort();}catch(e){}},timeoutMs||10000);
 try{
  const o=Object.assign({},opts||{});
  if(ctl)o.signal=ctl.signal;
  return await fetch(url,o);
 }finally{if(timer)clearTimeout(timer);}
}
async function icPost(path,obj){
 const r=await icFetch('/'+path,{method:'POST',headers:{'X-CPE-Action':'1','Content-Type':'application/json'},body:JSON.stringify(obj||{}),cache:'no-store'},12000);
 let j={};try{j=await r.json()}catch(e){}
 if(!r.ok&&!j.error)j.error='HTTP_'+r.status;
 return j;
}
function icStateText(s){return ({new:'新建连接',connecting:'连接中…',connected:'已连接',disconnected:'重连中…',failed:'连接失败',closed:'已关闭'})[s]||s||'—';}
function icUpdateButtons(){
 const sound=el('icSoundBtn');
 if(sound){sound.classList.toggle('muted',icLocalMuted);sound.title=icLocalMuted?'取消本地静音':'本地静音';sound.setAttribute('aria-label',sound.title);}
 const mic=el('icMicBtn');
 if(mic){mic.classList.toggle('muted',!!icMuted);mic.title=icMuted?'解除麦克风静音':'麦克风静音';mic.setAttribute('aria-label',mic.title);}
 const vid=el('icVideoBtn');
 if(vid){
  vid.classList.toggle('off',!icVideoOn);
  vid.title=icVideoOn?'关闭视频':'开启视频';vid.setAttribute('aria-label',vid.title);
  const use=vid.querySelector('use');if(use)use.setAttribute('href',icVideoOn?'#i-camera':'#i-camera-off');
 }
 const cam=el('icCameraBtn');
 if(cam){
  const on=!!(icSid&&icMode==='video'&&icLocalCameraOn);
  cam.classList.toggle('off',!on);
  cam.title=icCamBusy?'正在切换摄像头…':(on?'关闭我的摄像头':'开启我的摄像头');
  cam.setAttribute('aria-label',cam.title);
  cam.setAttribute('aria-pressed',on?'true':'false');
  const use=cam.querySelector('use');if(use)use.setAttribute('href',on?'#i-camera':'#i-camera-off');
 }
 const flip=el('icFlipBtn');
 if(flip){
  const dis=!(icSid&&icMode==='video'&&icLocalCameraOn)||icFlipBusy;
  flip.disabled=dis;flip.classList.toggle('disabled',dis);flip.setAttribute('aria-disabled',dis?'true':'false');
  flip.classList.toggle('busy',icFlipBusy);
  flip.title=!icLocalCameraOn?'开启摄像头后可翻转':(icFlipBusy?'正在切换镜头…':'切换前后摄像头');
  flip.setAttribute('aria-label',flip.title);
 }
 icUpdateQualityUI();
 icUpdatePreviewUI();
 icUpdateMediaState();
}
// ---------- P6.2 iPhone 本地摄像头、预览小窗与主副画面交换 ----------
function icLocalVideoEls(){return {wrap:el('localPreviewWrap'),lp:el('localPreview'),card:el('videoCard'),remote:icVideoEl};}
function icResetPip(){
 icPip.x=null;icPip.y=null;icPip.dragging=false;icPip.moved=false;icPip.pointerId=null;
 const {wrap,card,remote}=icLocalVideoEls();
 if(wrap){wrap.style.left='';wrap.style.top='';wrap.style.right='';wrap.classList.remove('dragging','snapping');}
 if(remote){remote.style.left='';remote.style.top='';remote.style.right='';remote.classList.remove('dragging','snapping');}
 if(card)card.classList.remove('swapped');
}
function icUpdatePreviewUI(){
 const {wrap,lp,card,remote}=icLocalVideoEls();
 if(!wrap||!lp||!card||!remote)return;
 const show=!!(icSid&&icMode==='video'&&icLocalCameraOn&&icLocalCamTrack&&icLocalCamTrack.readyState!=='ended');
 if(!show){
  icLocalPreviewVisible=false;icSwappedMain=false;
  wrap.hidden=true;try{lp.pause();}catch(e){}lp.srcObject=null;lp.classList.remove('mirror');
  wrap.style.left='';wrap.style.top='';wrap.style.right='';wrap.classList.remove('dragging','snapping');
  remote.style.left='';remote.style.top='';remote.style.right='';remote.classList.remove('dragging','snapping');
  card.classList.remove('swapped');
  if(icPip.x!==null){icPip.x=null;icPip.y=null;}
  return;
 }
 icLocalPreviewVisible=true;
 const wantMirror=icLocalCamFacing==='user';
 let stream=lp.srcObject;
 try{
  if(!stream||!stream.getVideoTracks||!stream.getVideoTracks().some(t=>t.id===icLocalCamTrack.id)){
   stream=new MediaStream([icLocalCamTrack]);lp.srcObject=stream;
  }
  lp.muted=true;lp.autoplay=true;lp.playsInline=true;
  try{lp.setAttribute('playsinline','');lp.setAttribute('webkit-playsinline','');}catch(e){}
  const pp=lp.play();if(pp&&pp.catch)pp.catch(()=>{});
 }catch(e){}
 lp.classList.toggle('mirror',wantMirror);
 wrap.hidden=false;
 card.classList.toggle('swapped',icSwappedMain&&icLocalCameraOn);
 const pipEl=icSwappedMain?remote:wrap;
 const otherEl=icSwappedMain?wrap:remote;
 otherEl.style.left='';otherEl.style.top='';otherEl.style.right='';otherEl.classList.remove('dragging','snapping');
 if(icPip.x!==null&&icPip.y!==null){
  pipEl.style.left=icPip.x+'px';pipEl.style.top=icPip.y+'px';pipEl.style.right='auto';
 }else{
  pipEl.style.left='';pipEl.style.top='';pipEl.style.right='';
 }
}
function icCameraConstraints(facing){
 return {audio:false,video:{facingMode:{ideal:facing},width:{ideal:1280},height:{ideal:720},frameRate:{ideal:30,max:30}}};
}
function icBindLocalTrack(track){
 try{
  track.addEventListener('ended',()=>{
   if(icLocalCamTrack!==track)return;
   icLocalCamTrack=null;icLocalCameraOn=false;icLocalPreviewVisible=false;icSwappedMain=false;icResetPip();
   icUpdateButtons();icUpdateMediaState();icComputeAndRenderChain();
  });
 }catch(e){}
}
async function icEnableCamera(){
 if(!icSid||icMode!=='video'||icLocalCameraOn)return;
 icCamBusy=true;icCamError='';icUpdateButtons();
 let track=null;
 try{
  if(!navigator.mediaDevices||!navigator.mediaDevices.getUserMedia)throw Error('浏览器不支持摄像头采集');
  const stream=await navigator.mediaDevices.getUserMedia(icCameraConstraints(icLocalCamFacing));
  track=stream.getVideoTracks&&stream.getVideoTracks()[0];
  if(!track)throw Error('未获取到摄像头画面');
  if(!icPc||icMode!=='video'||!icSid)throw Error('通话已结束');
  if(!icVideoTransceiver){
   try{icVideoTransceiver=icPc.addTransceiver('video',{direction:'sendrecv'});}catch(e){}
  }
  const sender=icVideoTransceiver&&icVideoTransceiver.sender;
  if(!sender||typeof sender.replaceTrack!=='function')throw Error('视频发送通道不可用');
  await sender.replaceTrack(track);
  icLocalCamTrack=track;icLocalCameraOn=true;icLocalPreviewVisible=true;icSwappedMain=false;icResetPip();icBindLocalTrack(track);
  try{const r=await icPost('intercom/action',{sid:icSid,action:'peer_camera_on'});if(icDiag&&r&&r.ok===false)icDiag.camSignalError=r.error||'peer_camera_on_failed';}catch(e){}
  if(typeof toast==='function')toast('摄像头已开启',1200);
 }catch(err){
  if(track){try{track.stop();}catch(e){}}
  icCamError=icSafeErr(err);
  if(typeof toast==='function')toast('无法开启摄像头，语音通话继续：'+icCamError,2800);
 }finally{icCamBusy=false;icUpdateButtons();icUpdateMediaState();icComputeAndRenderChain();}
}
async function icDisableCamera(){
 if(!icLocalCameraOn&&!icLocalCamTrack)return;
 icCamBusy=true;
 const track=icLocalCamTrack;
 icLocalCameraOn=false;icLocalCamTrack=null;icLocalPreviewVisible=false;icSwappedMain=false;icResetPip();
 try{if(icVideoTransceiver&&icVideoTransceiver.sender&&typeof icVideoTransceiver.sender.replaceTrack==='function')await icVideoTransceiver.sender.replaceTrack(null);}catch(e){}
 try{if(track)track.stop();}catch(e){}
 try{if(icSid)await icPost('intercom/action',{sid:icSid,action:'peer_camera_off'});}catch(e){}
 icCamBusy=false;icUpdateButtons();icUpdateMediaState();icComputeAndRenderChain();
}
async function icToggleCamera(){
 if(!icSid||icMode!=='video'||icCamBusy||icFlipBusy)return;
 if(icLocalCameraOn)await icDisableCamera();else await icEnableCamera();
}
async function icFlipCamera(){
 if(!icSid||icMode!=='video'||!icLocalCameraOn||icFlipBusy||icCamBusy)return;
 icFlipBusy=true;const oldTrack=icLocalCamTrack,oldFacing=icLocalCamFacing;const nextFacing=oldFacing==='user'?'environment':'user';
 icFlipError='';icUpdateButtons();
 let nt=null,replaced=false;
 try{
  if(!navigator.mediaDevices||!navigator.mediaDevices.getUserMedia)throw Error('浏览器不支持摄像头采集');
  const stream=await navigator.mediaDevices.getUserMedia(icCameraConstraints(nextFacing));
  nt=stream.getVideoTracks&&stream.getVideoTracks()[0];
  if(!nt)throw Error('未获取到摄像头画面');
  const sender=icVideoTransceiver&&icVideoTransceiver.sender;
  if(!sender||typeof sender.replaceTrack!=='function')throw Error('视频发送通道不可用');
  await sender.replaceTrack(nt);replaced=true;
  icLocalCamFacing=nextFacing;icLocalCamTrack=nt;icLocalCameraOn=true;icBindLocalTrack(nt);
  try{if(oldTrack&&oldTrack!==nt)oldTrack.stop();}catch(e){}
  if(typeof toast==='function')toast(nextFacing==='environment'?'已切换后置摄像头':'已切换前置摄像头',1200);
 }catch(err){
  if(nt&&!replaced){try{nt.stop();}catch(e){}}
  // 失败时保持原摄像头与双向语音通话继续，不中断音频
  icLocalCamFacing=oldFacing;icLocalCamTrack=oldTrack;icLocalCameraOn=!!oldTrack&&oldTrack.readyState!=='ended';
  icFlipError=icSafeErr(err);
  if(typeof toast==='function')toast('切换摄像头失败，当前通话继续：'+icFlipError,2800);
 }finally{icFlipBusy=false;icUpdateButtons();icUpdateMediaState();icComputeAndRenderChain();}
}
function icPipElement(){return icSwappedMain?icVideoEl:el('localPreviewWrap');}
function icIsPipNode(node){
 if(!node||!icSid||icMode!=='video'||!icLocalCameraOn||!icLocalPreviewVisible)return false;
 return node===icPipElement();
}
function icPipDown(e){
 const node=e.currentTarget;
 if(!icIsPipNode(node))return;
 if(e.pointerType==='mouse'&&e.button!==0)return;
 const {card}=icLocalVideoEls();if(!card)return;
 const cr=card.getBoundingClientRect(),pr=node.getBoundingClientRect();
 icPip.pointerId=e.pointerId;icPip.startX=e.clientX;icPip.startY=e.clientY;icPip.moved=false;icPip.dragging=true;
 icPip.left=pr.left-cr.left;icPip.top=pr.top-cr.top;icPip.w=pr.width;icPip.h=pr.height;icPip.cw=cr.width;icPip.ch=cr.height;
 try{node.setPointerCapture(e.pointerId);}catch(_){}
 e.preventDefault();e.stopPropagation();
}
function icPipMove(e){
 if(!icPip.dragging||e.pointerId!==icPip.pointerId)return;
 const dx=e.clientX-icPip.startX,dy=e.clientY-icPip.startY;
 if(!icPip.moved&&Math.hypot(dx,dy)<6)return;
 const node=icPipElement();if(!node)return;
 if(!icPip.moved){icPip.moved=true;node.classList.add('dragging');node.classList.remove('snapping');try{node.setPointerCapture(e.pointerId);}catch(_){}}
 const margin=6;
 const left=Math.max(margin,Math.min(icPip.cw-icPip.w-margin,icPip.left+dx));
 const top=Math.max(margin,Math.min(icPip.ch-icPip.h-margin,icPip.top+dy));
 node.style.left=left+'px';node.style.top=top+'px';node.style.right='auto';
 icPip.curLeft=left;icPip.curTop=top;
 e.preventDefault();e.stopPropagation();
}
function icPipUp(e){
 if(!icPip.dragging||(icPip.pointerId!==null&&e.pointerId!==icPip.pointerId))return;
 const node=icPipElement();
 const moved=icPip.moved;
 const pid=icPip.pointerId;
 icPip.dragging=false;icPip.pointerId=null;
 if(node){node.classList.remove('dragging');try{if(pid!==null)node.releasePointerCapture(pid);}catch(_){}}
 if(moved&&node){
  const margin=10;
  const left=(icPip.curLeft+icPip.w/2<icPip.cw/2)?margin:(icPip.cw-icPip.w-margin);
  const top=Math.max(margin,Math.min(icPip.ch-icPip.h-margin,icPip.curTop));
  icPip.x=left;icPip.y=top;
  node.classList.add('snapping');node.style.left=left+'px';node.style.top=top+'px';node.style.right='auto';
  setTimeout(()=>{try{node.classList.remove('snapping');}catch(_){}} ,200);
 }else if(node){
  // 点击小窗交换主副画面
  icSwappedMain=!icSwappedMain;icResetPip();icUpdatePreviewUI();icUpdateButtons();
 }
 e.preventDefault();e.stopPropagation();
}
function icInitPip(){
 const {wrap,remote}=icLocalVideoEls();
 [wrap,remote].forEach(n=>{
  if(!n)return;
  n.addEventListener('pointerdown',icPipDown,{passive:false});
  n.addEventListener('pointermove',icPipMove,{passive:false});
  n.addEventListener('pointerup',icPipUp,{passive:false});
  n.addEventListener('pointercancel',icPipUp,{passive:false});
 });
}

function icReasonText(r){
 return ({init:'初始化',stable:'稳定',manual:'手动选择',manual_cap:'手动上限',auto:'自动',
  bandwidth:'带宽不足',bandwidth_loss:'带宽不足且丢包',bandwidth_actual:'实际码率偏低',packet_loss:'丢包升高',
  jitter:'抖动升高',rtt_congestion:'RTT与拥塞组合',rtt_and_loss:'RTT与丢包',cpu:'CPU性能限制',encode_time:'编码耗时偏高',
  freeze:'画面冻结',thermal:'设备温度',thermal_status:'系统热状态',thermal_temp:'电池温度',
  thermal_pause:'过热暂停视频',weak_network_pause:'极端弱网暂停视频（语音优先）',resumed:'网络/温度恢复',
  upgrade:'网络良好升级',network_severe:'弱网快速降级',at_min_tier:'已到最低档',network:'网络波动',fixed:'固定档位'}[r]||r||'—');
}
function icUpdateQualityUI(){
 const sel=el('icQualitySel');if(!sel)return;
 sel.disabled=!icSid||icMode==='voice';
 if(icQualityMode==='manual')sel.value=String(icQualityCap);else sel.value='auto';
 const row=el('icQualityRowVal');
 if(row){
  const label=({1:'流畅',2:'标清',3:'清晰',4:'高清'})[icQualityCap]||'标清';
  row.textContent=!icSid?'自动':(icQualityMode==='manual'?label:'自动');
 }
 const now=el('icQualityNow');
 if(!now)return;
 if(!icSid){now.textContent='尚未建立会话';return;}
 let txt=icQualityPaused?'已暂停':(icQualityLabel||'标清');
 const modeTxt=icQualityMode==='manual'?('手动上限 '+icQualityLabel):'自动';
 now.textContent='当前: '+txt+' · '+modeTxt+(icQualityReason&&icQualityReason!=='init'?(' · '+icReasonText(icQualityReason)):'')+(icQualityTargetKbps>0?(' · 上限'+icQualityTargetKbps+'kbps'):'');
}
function icTimingMark(key){
 if(!icDiag)return;
 if(!icDiag.timings)icDiag.timings={};
 if(!icDiag.timings[key])icDiag.timings[key]=Date.now();
}

// ---------- 远端轨道/播放器（Safari 兼容：不依赖 event.streams[0]，不使用 muted 属性） ----------
function icTrackEvent(kind,action,t,extra){
 if(!icDiag)return;
 const arr=icDiag.trackEvents||(icDiag.trackEvents=[]);
 const ev=Object.assign({at:Date.now(),kind,action},extra||{});
 if(t){
  ev.id=t.id||'';ev.readyState=t.readyState||'';ev.muted=!!t.muted;ev.enabled=t.enabled!==false;
 }
 arr.push(ev);while(arr.length>16)arr.shift();
}
function icPlayerSnapshot(){
 const v=icVideoEl;
 let tracks=[];
 try{if(v&&v.srcObject&&v.srcObject.getTracks)tracks=v.srcObject.getTracks().map(t=>({id:t.id,kind:t.kind,readyState:t.readyState,enabled:t.enabled,muted:!!t.muted}));}catch(e){}
 return {hasSrc:!!(v&&v.srcObject),srcTrackCount:tracks.length,srcTracks:tracks,
  videoWidth:v?v.videoWidth:0,videoHeight:v?v.videoHeight:0,readyState:v?v.readyState:0,networkState:v?v.networkState:0,
  paused:v?v.paused:true,ended:v?v.ended:false,currentTime:v&&isFinite(v.currentTime)?v.currentTime:0,
  duration:(v&&typeof v.duration==='number'&&isFinite(v.duration))?v.duration:null,
  muted:v?v.muted:true,defaultMuted:v?v.defaultMuted:true,volume:v?v.volume:1,
  autoplay:v?v.autoplay:false,playsInline:v?v.playsInline:false,localMuted:icLocalMuted,
  playOk:icPlayOk,playBlocked:icPlayBlocked,playError:icPlayError,playAttempts:icPlayAttempts,
  error:v&&v.error?{code:v.error.code,message:v.error.message||''}:null};
}
function icShowPlayBtn(label){
 const b=el('icPlayBtn');if(!b)return;
 if(label){b.hidden=false;b.textContent=label;}else b.hidden=true;
}
function icUpdateMediaStateLabel(){
 if(!icPc||!icSid)return;
 if(icPc.connectionState==='disconnected'){icSetState('重连中…','warnc');return;}
 if(icPc.connectionState!=='connected'){icSetState(icStateText(icPc.connectionState),'warnc');return;}
 const p=icPlayerSnapshot();
 let txt=icMode==='view'?'实时查看中':(icMode==='voice'?'语音通话中':'视频通话中');
 let cls='ok';
 if(icVideoMode()&&!p.hasSrc){txt+=' · 等待远端媒体轨道';cls='warnc';}
 else if(icVideoMode()&&p.videoWidth<=0){txt+=' · 等待视频帧';cls='warnc';}
 else if(icAudioMode()&&icPlayBlocked){txt+=' · 请点击“开启声音/播放”';cls='warnc';}
 else if(icVideoMode()&&icPlayBlocked){txt+=' · 画面已播放，点击开启声音';cls='warnc';}
 icSetState(txt,cls);
}
function icAfterPlaySuccess(){
 icPlayOk=true;
 if(!icVideoEl.muted){icPlayBlocked=false;icPlayError='';icShowPlayBtn('');}
 if(icDiag){icDiag.playOk=true;icDiag.playBlocked=icPlayBlocked;if(!icVideoEl.muted)icDiag.playError='';icDiag.localMuted=icLocalMuted;if(!icDiag.timings.playSuccessAt)icDiag.timings.playSuccessAt=Date.now();}
 icArmFirstRender();icUpdateButtons();
 icUpdateMediaStateLabel();icRenderDiag();icComputeAndRenderChain();
}
function icAfterPlayFailure(err,allowMutedFallback){
 const nm=err&&err.name;
 if(nm==='AbortError'&&icVideoEl.srcObject&&!icVideoEl.paused&&icVideoEl.readyState>=2){icAfterPlaySuccess();return;}
 icPlayOk=false;icPlayError=icSafeErr(err);
 if(icDiag){icDiag.playOk=false;icDiag.playError=icPlayError;}
 // Safari 阻止带声音自动播放时，先静音起画面/保持连接，再由用户点击开启声音
 if(allowMutedFallback&&icVideoMode()&&icVideoEl.srcObject&&!icVideoEl.muted){
  try{icVideoEl.muted=true;icLocalMuted=true;if(icDiag)icDiag.localMuted=true;icUpdateButtons();const p=icVideoEl.play();if(p&&p.catch)p.catch(()=>{});}catch(e){}
 }
 icPlayBlocked=true;
 if(icDiag)icDiag.playBlocked=true;
 icShowPlayBtn('开启声音/播放');
 icUpdateMediaStateLabel();icRenderDiag();icComputeAndRenderChain();
}
function icAttemptPlay(why,allowMutedFallback){
 if(!icVideoEl.srcObject){icPlayError='no_srcObject';return;}
 icPlayAttempts++;
 if(icDiag)icDiag.playAttempts=icPlayAttempts;
 icVideoEl.muted=icLocalMuted;
 icVideoEl.volume=1;
 let p=null;
 try{p=icVideoEl.play();}catch(e){icAfterPlayFailure(e,allowMutedFallback);return;}
 if(p&&typeof p.then==='function'){
  p.then(()=>icAfterPlaySuccess()).catch(e=>icAfterPlayFailure(e,allowMutedFallback));
 }else icAfterPlaySuccess();
}
async function icManualPlay(){
 if(!icVideoEl.srcObject){icPlayError='no_srcObject';icRenderDiag();return;}
 icPlayAttempts++;if(icDiag)icDiag.playAttempts=icPlayAttempts;
 el('icPlayBtn').textContent='正在开启…';
 try{
  icLocalMuted=false;icVideoEl.muted=false;
  icVideoEl.volume=1;icUpdateButtons();
  await icVideoEl.play();
  icAfterPlaySuccess();
 }catch(e){
  icAfterPlayFailure(e,false);
  el('icPlayBtn').textContent='重试播放/开启声音';
 }
}
async function icToggleLocalMute(){
 if(!icSid)return;
 const target=!icLocalMuted;
 icLocalMuted=target;
 if(icDiag)icDiag.localMuted=target;
 icVideoEl.muted=target;
 if(!target){
  // 取消本地静音必须由用户手势触发 play()
  icVideoEl.volume=1;
  try{
   await icVideoEl.play();
   icAfterPlaySuccess();
  }catch(e){icAfterPlayFailure(e,false);}
 }else{
  if(icPlayOk){icPlayBlocked=false;if(icDiag)icDiag.playBlocked=false;icShowPlayBtn('');}
  if(icDiag)icDiag.localMuted=true;
  icUpdateButtons();icUpdateMediaStateLabel();icRenderDiag();icComputeAndRenderChain();
 }
}
function icScheduleAttachRemoteTracks(){
 if(icAttachTimer)return;
 icAttachTimer=setTimeout(()=>{icAttachTimer=null;icAttachRemoteTracks();},40);
}
function icAttachRemoteTracks(){
 const tracks=[];
 icRemoteTracks.forEach(t=>{if(t&&t.readyState!=='ended')tracks.push(t);});
 if(!tracks.length)return;
 if(!icRemoteStream){
  try{icRemoteStream=new MediaStream(tracks);}
  catch(e){
   icRemoteStream=new MediaStream();
   for(const t of tracks){try{icRemoteStream.addTrack(t);}catch(_){}}
  }
  icVideoEl.srcObject=icRemoteStream;
  icVideoEl.autoplay=true;icVideoEl.playsInline=true;
  try{icVideoEl.setAttribute('playsinline','');icVideoEl.setAttribute('webkit-playsinline','');}catch(e){}
  // 不使用 srcObject=e.streams[0]；streamless track 由自身 MediaStream 承载
  icAttemptPlay('ontrack',true);
 }else{
  // 同一 MediaStream 追加后到达的音频/视频轨，不重设 srcObject，避免 AbortError/播放中断
  let added=false;
  for(const t of tracks){try{if(!icRemoteStream.getTracks().some(x=>x.id===t.id)){icRemoteStream.addTrack(t);added=true;}}catch(_){}}
  if(icVideoEl.srcObject!==icRemoteStream)icVideoEl.srcObject=icRemoteStream;
  if(added||icVideoEl.paused||!icPlayOk||icVideoEl.readyState<2)icAttemptPlay('track_added',true);
 }
}
function icHandleTrack(e){
 if(!icDiag)return;
 const t=e.track;
 if(!t)return;
 const kind=t.kind||'?';
 const streams=e.streams||[];
 const tr=e.transceiver||null;
 let trInfo=null;
 try{trInfo=tr?{mid:tr.mid,direction:tr.direction,currentDirection:tr.currentDirection}:null;}catch(_){}
 icTrackEvent(kind,'ontrack',t,{streams:streams.length,streamIds:streams.map(s=>s.id),transceiver:trInfo});
 if(kind==='video'){icVideoTrack=t;icTimingMark('firstVideoTrackAt');}
 else if(kind==='audio')icAudioTrack=t;
 icRemoteTracks.set(t.id,t);
 try{t.addEventListener('ended',()=>{icTrackEvent(kind,'ended',t);icComputeAndRenderChain();});}catch(_){}
 icScheduleAttachRemoteTracks();
 if(kind==='video')icArmFirstRender();
 icRenderDiag();
}
(function(){
 const evs=['loadedmetadata','loadeddata','canplay','playing','pause','waiting','stalled','ended','error','resize','volumechange','timeupdate'];
 evs.forEach(ev=>{
  try{
   icVideoEl.addEventListener(ev,()=>{
    if(ev==='error'&&icVideoEl.error){icPlayError='video.error '+icVideoEl.error.code+' '+(icVideoEl.error.message||'');}
    if(ev==='playing'){icPlayOk=true;icPlayBlocked=false;}
    if(icDiag){icDiag.playback=icPlayerSnapshot();}
    if((ev==='loadedmetadata'||ev==='canplay')&&icSid&&icVideoEl.srcObject&&icVideoEl.paused&&!icVideoEl.ended&&icPlayAttempts<6)icAttemptPlay('event_'+ev,true);
    if(ev!=='timeupdate'){icRenderDiag();icComputeAndRenderChain();}
   });
  }catch(_){}
 });
})();
function icArmFirstRender(){
 const v=icVideoEl;if(!v)return;
 if(typeof v.requestVideoFrameCallback==='function'){
  try{
   v.requestVideoFrameCallback(()=>{
    if(!icDiag)return;
    if(!icDiag.timings.firstRenderAt){
     icDiag.timings.firstRenderAt=Date.now();
     icDiag.timings.firstRenderFromClickMs=icDiag.timings.firstRenderAt-(icDiag.timings.clickAt||icDiag.startedAt);
     icRenderDiag();icComputeAndRenderChain();icTimingMark('firstRenderAt');
    }
   });return;
  }catch(e){}
 }
 const loop=()=>{
  if(!icSid||!icDiag||icDiag.timings.firstRenderAt)return;
  if(v.videoWidth>0&&v.readyState>=2&&v.currentTime>0&&!v.paused){
   icDiag.timings.firstRenderAt=Date.now();
   icDiag.timings.firstRenderFromClickMs=icDiag.timings.firstRenderAt-(icDiag.timings.clickAt||icDiag.startedAt);
   icRenderDiag();icComputeAndRenderChain();return;
  }
  requestAnimationFrame(loop);
 };
 requestAnimationFrame(loop);
}
function icH264Score(c){
 const s=(((c&&c.sdpFmtpLine)||'')+' '+((c&&c.parameters)?JSON.stringify(c.parameters):'')).toLowerCase();
 let n=0;
 if(s.includes('packetization-mode=1'))n+=10;
 if(s.includes('profile-level-id=42e01f'))n+=20;
 else if(s.includes('profile-level-id=42001f'))n+=8;
 else if(s.includes('profile-level-id=42e0'))n+=6;
 return n;
}
function icApplyCodecPreference(transceiver){
 const pref=(icForcedCodec||icPreferredCodec()||'').toLowerCase();
 if(!pref||!transceiver||typeof RTCRtpSender==='undefined'||!RTCRtpSender.getCapabilities)return;
 try{
  const caps=RTCRtpSender.getCapabilities('video');
  if(!caps||!caps.codecs)return;
  const codecs=caps.codecs.slice();
  const matches=c=>pref==='h264'?/^video\/h264$/i.test(c.mimeType||''):pref==='vp8'?/^video\/vp8$/i.test(c.mimeType||''):false;
  if(pref==='h264')codecs.sort((a,b)=>icH264Score(b)-icH264Score(a));
  const target=codecs.filter(matches);const rest=codecs.filter(c=>!matches(c));
  if(!target.length)return;
  transceiver.setCodecPreferences(target.concat(rest));
  if(icDiag){
   icDiag.codecPref=pref;
   icDiag.codecPreferences=target.slice(0,5).map(c=>(c.mimeType||'')+(c.sdpFmtpLine?(' '+c.sdpFmtpLine):''));
   if(icDiag.timings&&!icDiag.timings.codecPrefAt)icDiag.timings.codecPrefAt=Date.now();
  }
 }catch(e){
  if(icDiag&&icDiag.candidateErrors.length<10)icDiag.candidateErrors.push('codecPref:'+icSafeErr(e));
 }
}
function icUpdatePlaybackProgress(g){
 const now=Date.now();const v=icVideoEl;
 if(!v)return;
 if(typeof v.currentTime==='number'&&isFinite(v.currentTime)&&v.currentTime>0)icProgress(g,'player.currentTime',v.currentTime,now);
 if(typeof v.videoWidth==='number'&&v.videoWidth>0)icProgress(g,'player.videoWidth',v.videoWidth,now);
}

// ---------- 诊断渲染/上报 ----------
function icProgress(g,key,value,now){
 if(!g.progress)g.progress={};
 if(typeof value!=='number'||!isFinite(value))return;
 let p=g.progress[key];
 if(!p){p={v:value,at:now,firstAt:now,changes:0};g.progress[key]=p;return;}
 if(value>p.v){p.changes++;p.v=value;p.at=now;}
}
function icProgressAge(g,key){const p=g&&g.progress&&g.progress[key];return p?Math.max(0,Date.now()-p.at):null;}
function icProgressChanges(g,key){const p=g&&g.progress&&g.progress[key];return p?p.changes:0;}
function icProgressCompact(g){
 const out={};if(!g||!g.progress)return out;
 const now=Date.now();
 Object.keys(g.progress).forEach(k=>{const p=g.progress[k];out[k]={v:p.v,changes:p.changes,ageMs:Math.max(0,now-p.at)};});
 return out;
}
function icRenderDiag(){
 const elD=el('icDiag');if(!elD)return;
 const g=icDiag;if(!g){elD.textContent='—';return;}
 const lines=[];
 lines.push('浏览器状态: gather='+(g.gatheringState||'—')+' ice='+(g.iceConnectionState||'—')+' conn='+(g.connectionState||'—')+' signal='+(g.signalingState||'—'));
 lines.push('本地候选: total='+g.localTotal+' types='+JSON.stringify(g.localTypes||{})+' endOfCandidates='+!!g.localEnd);
 if(g.localCandidates.length)lines.push('本地候选样本:\n  '+g.localCandidates.join('\n  '));
 if(g.candidateErrors.length)lines.push('candidate错误:\n  '+g.candidateErrors.join('\n  '));
 lines.push('服务端候选(红米): recv='+g.serverCandidatesReceived+' added='+g.serverCandidatesAdded+' failed='+g.serverCandidatesFailed+' types='+JSON.stringify(g.serverTypes||{}));
 if(g.serverCandidates&&g.serverCandidates.length)lines.push('服务端候选样本:\n  '+g.serverCandidates.join('\n  '));
 if(g.addErrors.length)lines.push('addIceCandidate错误:\n  '+g.addErrors.join('\n  '));
 if(g.answerError)lines.push('应答处理错误: '+g.answerError);
 if(g.pollErrors&&g.pollErrors.length)lines.push('轮询错误:\n  '+g.pollErrors.join('\n  '));
 lines.push('候选对: pairCount='+g.pairCount+' selectedId='+(g.selectedCandidatePairId||'—')+' state='+(g.pair?g.pair.state+' nominated='+!!g.pair.nominated:'—'));
 if(g.pair){
  lines.push('选中路径: '+(g.pair.local||'—')+' → '+(g.pair.remote||'—')+' rtt='+(g.pair.rttMs!==undefined?g.pair.rttMs+'ms':'—'));
  lines.push('选中对计数: req S/R='+g.pair.requestsSent+'/'+g.pair.requestsReceived+' resp S/R='+g.pair.responsesSent+'/'+g.pair.responsesReceived+' bytes S/R='+g.pair.bytesSent+'/'+g.pair.bytesReceived);
 }
 if(g.pairs.length){
  lines.push('候选对明细:\n  '+g.pairs.map(p=>(p.selected?'* ':'  ')+p.id+' '+p.state+(p.nominated?' nominated':'')+' req='+p.requestsSent+'/'+p.requestsReceived+' resp='+p.responsesSent+'/'+p.responsesReceived+' '+(p.local||'')+' -> '+(p.remote||'')).join('\n  '));
 }
 lines.push('transport: '+JSON.stringify(g.transport||{})+' statsLocal='+g.statsLocalCandidates+' statsRemote='+g.statsRemoteCandidates+(g.statsError?(' statsErr='+g.statsError):''));
 const p=icPlayerSnapshot();
 lines.push('播放器: hasSrc='+p.hasSrc+' srcTracks='+JSON.stringify(p.srcTracks||[])+' video='+p.videoWidth+'x'+p.videoHeight+' readyState='+p.readyState+' paused='+p.paused+' currentTime='+(p.currentTime||0).toFixed(2)+' muted='+p.muted+' localMuted='+icLocalMuted+' defaultMuted='+p.defaultMuted+' volume='+p.volume+' playOk='+p.playOk+' playBlocked='+p.playBlocked+' playErr='+(p.playError||'—')+(p.error?(' videoErr='+p.error.code+':'+p.error.message):''));
 lines.push('轨道事件: '+JSON.stringify((g.trackEvents||[]).slice(-6)));
 const iv=(g.inbound&&g.inbound.video)||null,ia=(g.inbound&&g.inbound.audio)||null,oa=(g.outbound&&g.outbound.audio)||null;
 lines.push('浏览器接收视频: '+JSON.stringify(iv||null));
 lines.push('浏览器接收音频: '+JSON.stringify(ia||null));
 lines.push('浏览器发送音频: '+JSON.stringify(oa||null));
 lines.push('浏览器增量: '+JSON.stringify(g.browserDelta||{})+' diag上报: ok='+g.diagPosts+' fail='+g.diagPostFail+' bytes='+(g.lastPayloadBytes||0));
 lines.push('首帧耗时: '+JSON.stringify(g.timings||{}));
 lines.push('冻结/重连: '+JSON.stringify(g.freeze||{})+' iceRestart='+(g.iceRestartCount||0)+' autoReconnect='+(g.reconnectAttempts||0)+' codecPref='+(g.codecPref||'default')+' layout='+JSON.stringify(icPlayerLayout()));
 elD.textContent=lines.join('\n');
}
function icPlayerLayout(){
 try{const r=icVideoEl.getBoundingClientRect();return {w:Math.round(r.width),h:Math.round(r.height),vw:icVideoEl.videoWidth,vh:icVideoEl.videoHeight};}catch(e){return null;}
}
async function icSendDiag(force){
 if(!icSid||!icDiag)return;
 const now=Date.now();if(!force&&now-icDiagSentAt<1500)return;icDiagSentAt=now;
 const g=icDiag;
 icUpdateFreezeUI(g);
 const payload={sid:icSid,at:now,mode:icMode,muted:icMuted,videoOn:icVideoOn,localMuted:icLocalMuted,
  qualityMode:icQualityMode,qualityTier:icQualityTier,qualityCap:icQualityCap,qualityLabel:icQualityLabel,qualityReason:icQualityReason,qualityPaused:icQualityPaused,
  gathering:g.gatheringState,ice:g.iceConnectionState,conn:g.connectionState,signaling:g.signalingState,
  localTotal:g.localTotal,localTypes:g.localTypes,localEnd:g.localEnd,localCandidates:g.localCandidates.slice(0,8),
  candidateErrors:g.candidateErrors.slice(0,5),serverReceived:g.serverCandidatesReceived,serverAdded:g.serverCandidatesAdded,serverFailed:g.serverCandidatesFailed,serverTypes:g.serverTypes,serverCandidates:g.serverCandidates.slice(0,8),addErrors:g.addErrors.slice(0,5),
  answerError:g.answerError,pollErrors:(g.pollErrors||[]).slice(0,5),
  pair:g.pair,pairs:g.pairs.slice(0,6),pairCount:g.pairCount,selectedCandidatePairId:g.selectedCandidatePairId,transport:g.transport,
  statsLocalCandidates:g.statsLocalCandidates,statsRemoteCandidates:g.statsRemoteCandidates,statsError:g.statsError,
  trackEvents:(g.trackEvents||[]).slice(-10),playback:icPlayerSnapshot(),playerLayout:icPlayerLayout(),
  inbound:g.inbound,outbound:g.outbound,remoteInbound:g.remoteInbound,codecs:(g.codecs||[]).slice(0,8),
  timings:g.timings,freeze:g.freeze,iceRestartCount:g.iceRestartCount||0,reconnectAttempts:g.reconnectAttempts||0,codecPref:g.codecPref||'',
  browserDelta:g.browserDelta,redmiDelta:g.redmiDelta,redmi:g.redmiSummary,
  progress:icProgressCompact(g),stages:g.stages,diagnosis:g.diagnosis};
 let body=payload;
 if(JSON.stringify(body).length>23000){
  body=Object.assign({},payload);
  body.trackEvents=(body.trackEvents||[]).slice(-4);body.pairs=(body.pairs||[]).slice(0,2);
  body.localCandidates=(body.localCandidates||[]).slice(0,4);body.serverCandidates=(body.serverCandidates||[]).slice(0,4);
  body.codecs=(body.codecs||[]).slice(0,4);delete body.progress;
  if(body.redmi){body.redmi=JSON.parse(JSON.stringify(body.redmi));if(body.redmi.video)delete body.redmi.video.outUnavailable;}
 }
 try{
  g.lastPayloadBytes=JSON.stringify(body).length;
  const r=await icPost('intercom/browserdiag',body);if(r&&r.ok)g.diagPosts++;else g.diagPostFail++;
 }catch(e){g.diagPostFail++;}
}

// ---------- 统计采集 ----------
function icNum(v,k){return (v&&typeof v[k]==='number'&&isFinite(v[k]))?v[k]:null;}
function icStr(v,k){return (v&&typeof v[k]==='string')?v[k]:null;}
function icBool(v,k){return (v&&typeof v[k]==='boolean')?v[k]:null;}
function icCodecOf(map,v){
 const c=v&&v.codecId?map.get(v.codecId):null;
 return {codec:c&&c.mimeType?c.mimeType:null,fmtp:c&&c.sdpFmtpLine?c.sdpFmtpLine:null};
}
function icFmtU(v,suffix){return (v===null||v===undefined)?'unavailable':(v+(suffix||''));}
function icUpdateFreeze(g,now){
 const iv=g&&g.inbound&&g.inbound.video;
 const activeSession=!!(icPc&&icPc.connectionState==='connected'&&icPc.iceConnectionState==='connected'&&icVideoMode()&&icVideoOn&&!icVideoEl.paused&&icVideoEl.readyState>=2);
 if(!activeSession||!iv||!iv.available||typeof iv.framesDecoded!=='number'){
  if(icFreeze.active){const dur=Math.max(0,now-icFreeze.startAt);if(dur>=500){icFreeze.count++;icFreeze.totalMs+=dur;}icFreeze.active=false;}
  icFreeze.lastDecoded=-1;icFreeze.lastChangeAt=now;
  if(g)g.freeze={count:icFreeze.count,totalMs:Math.round(icFreeze.totalMs),currentMs:0,active:false};
  return;
 }
 const dec=iv.framesDecoded;
 if(icFreeze.lastSampleAt&&(now-icFreeze.lastSampleAt)>2200)icFreeze.lastChangeAt=now; // 采样间隔过长时不误判冻结
 icFreeze.lastSampleAt=now;
 if(icFreeze.lastDecoded<0){icFreeze.lastDecoded=dec;icFreeze.lastChangeAt=now;icFreeze.active=false;}
 else if(dec>icFreeze.lastDecoded){
  if(icFreeze.active){
   const dur=Math.max(0,now-icFreeze.startAt);
   if(dur>=500){icFreeze.count++;icFreeze.totalMs+=dur;}
   icFreeze.active=false;
  }
  icFreeze.lastDecoded=dec;icFreeze.lastChangeAt=now;
 }else if(!icFreeze.active&&(now-icFreeze.lastChangeAt)>1600){
  icFreeze.active=true;icFreeze.startAt=now;
 }
 const cur=icFreeze.active?Math.max(0,now-icFreeze.startAt):0;
 if(g)g.freeze={count:icFreeze.count,totalMs:Math.round(icFreeze.totalMs+cur),currentMs:Math.round(cur),active:icFreeze.active};
}
function icUpdateFreezeUI(g){
 if(icDiag){
  const now=Date.now();const cur=icFreeze.active?Math.max(0,now-icFreeze.startAt):0;
  icDiag.freeze={count:icFreeze.count,totalMs:Math.round(icFreeze.totalMs+cur),currentMs:Math.round(cur),active:icFreeze.active};
 }
}
async function icCollectStats(){
 if(!icPc||!icDiag||icStatsBusy)return;icStatsBusy=true;
 const g=icDiag;
 try{
  const rep=await icPc.getStats();
  const map=new Map();rep.forEach(v=>{if(v&&v.id)map.set(v.id,v);});
  let transport=null;const pairs=[];
  map.forEach(v=>{if(v.type==='transport'){if(!transport||v.selectedCandidatePairId)transport=v;}else if(v.type==='candidate-pair')pairs.push(v);});
  let sel=null,selId='';
  if(transport&&transport.selectedCandidatePairId){selId=transport.selectedCandidatePairId;sel=map.get(selId)||null;}
  if(!sel){for(const s of pairs){if(s.state==='succeeded'||s.nominated){sel=s;selId=s.id;break;}}}
  g.pairCount=pairs.length;g.selectedCandidatePairId=selId;
  g.transport=transport?{dtlsState:icStr(transport,'dtlsState'),dtlsRole:icStr(transport,'dtlsRole'),dtlsCipher:icStr(transport,'dtlsCipher'),srtpCipher:icStr(transport,'srtpCipher'),tlsVersion:icStr(transport,'tlsVersion'),iceRole:icStr(transport,'iceRole'),iceState:icStr(transport,'iceState'),selectedCandidatePairId:icStr(transport,'selectedCandidatePairId')||'',selectedCandidatePairChanges:icNum(transport,'selectedCandidatePairChanges'),bytesSent:icNum(transport,'bytesSent'),bytesReceived:icNum(transport,'bytesReceived'),packetsSent:icNum(transport,'packetsSent'),packetsReceived:icNum(transport,'packetsReceived')}:{};
  if(g.transport.dtlsState==='connected')icTimingMark('dtlsConnectedAt');
  const fmtCand=c=>c?((c.candidateType||'?')+'/'+(c.protocol||'?')+'/'+(c.address||'?')+':'+(c.port!==undefined?c.port:'?')):'—';
  g.pairs=pairs.slice(0,12).map(s=>{const l=map.get(s.localCandidateId),r=map.get(s.remoteCandidateId);return {id:s.id,selected:s.id===selId,state:s.state,nominated:!!s.nominated,requestsSent:s.requestsSent||0,requestsReceived:s.requestsReceived||0,responsesSent:s.responsesSent||0,responsesReceived:s.responsesReceived||0,bytesSent:icNum(s,'bytesSent'),bytesReceived:icNum(s,'bytesReceived'),packetsSent:icNum(s,'packetsSent'),packetsReceived:icNum(s,'packetsReceived'),local:fmtCand(l),remote:fmtCand(r),rttMs:s.currentRoundTripTime!==undefined?Math.round(s.currentRoundTripTime*1000):null};});
  if(sel){const l=map.get(sel.localCandidateId),r=map.get(sel.remoteCandidateId);g.pair={id:selId,state:sel.state,nominated:!!sel.nominated,requestsSent:sel.requestsSent||0,requestsReceived:sel.requestsReceived||0,responsesSent:sel.responsesSent||0,responsesReceived:sel.responsesReceived||0,bytesSent:sel.bytesSent||0,bytesReceived:sel.bytesReceived||0,packetsSent:icNum(sel,'packetsSent'),packetsReceived:icNum(sel,'packetsReceived'),rttMs:sel.currentRoundTripTime!==undefined?Math.round(sel.currentRoundTripTime*1000):null,local:fmtCand(l),remote:fmtCand(r)};}else g.pair=null;
  let sl=0,sr=0;map.forEach(v=>{if(v.type==='local-candidate')sl++;else if(v.type==='remote-candidate')sr++;});
  g.statsLocalCandidates=sl;g.statsRemoteCandidates=sr;

  let inV=null,inA=null,outV=null,outA=null,remInV=null,remInA=null;
  map.forEach(v=>{
   const kind=(v.kind||v.mediaType||'');
   if(v.type==='inbound-rtp'){
    if(kind==='video'&&(!inV||(v.bytesReceived||0)>=(inV.bytesReceived||0)))inV=v;
    else if(kind==='audio'&&(!inA||(v.bytesReceived||0)>=(inA.bytesReceived||0)))inA=v;
   }else if(v.type==='outbound-rtp'){
    if(kind==='video'&&(!outV||(v.bytesSent||0)>=(outV.bytesSent||0)))outV=v;
    else if(kind==='audio'&&(!outA||(v.bytesSent||0)>=(outA.bytesSent||0)))outA=v;
   }else if(v.type==='remote-inbound-rtp'){
    if(kind==='video')remInV=v;else if(kind==='audio')remInA=v;
   }
  });
  let iv=null;
  if(inV){
   const ci=icCodecOf(map,inV);
   const jbd=icNum(inV,'jitterBufferDelay'),jbe=icNum(inV,'jitterBufferEmittedCount');
   const framesDec=icNum(inV,'framesDecoded'),tdt=icNum(inV,'totalDecodeTime');
   const received=icNum(inV,'framesReceived');
   iv={available:true,codec:ci.codec,decoderImplementation:icStr(inV,'decoderImplementation'),
    bytesReceived:icNum(inV,'bytesReceived'),packetsReceived:icNum(inV,'packetsReceived'),packetsLost:icNum(inV,'packetsLost'),jitter:icNum(inV,'jitter'),
    framesReceived:received,framesDecoded:framesDec,framesDropped:icNum(inV,'framesDropped'),framesPerSecond:icNum(inV,'framesPerSecond'),keyFramesDecoded:icNum(inV,'keyFramesDecoded'),
    frameWidth:icNum(inV,'frameWidth'),frameHeight:icNum(inV,'frameHeight'),
    jitterBufferDelay:jbd,jitterBufferEmittedCount:jbe,jitterBufferMs:(jbd!==null&&jbe&&jbe>0)?Math.round(jbd/jbe*1000*100)/100:null,
    totalDecodeTime:tdt,avgDecodeMs:(tdt!==null&&framesDec&&framesDec>0)?Math.round(tdt/framesDec*1000*100)/100:null,
    pliCount:icNum(inV,'pliCount'),nackCount:icNum(inV,'nackCount'),firCount:icNum(inV,'firCount'),freezeCount:icNum(inV,'freezeCount'),pauseCount:icNum(inV,'pauseCount'),
    lastPacketReceivedTimestamp:icNum(inV,'lastPacketReceivedTimestamp')};
  }else if(icVideoMode()){iv={available:false};}
  let ia=null;
  if(inA){
   const ci=icCodecOf(map,inA);
   const jbd=icNum(inA,'jitterBufferDelay'),jbe=icNum(inA,'jitterBufferEmittedCount');
   const concealed=icNum(inA,'concealedSamples'),totalSamples=icNum(inA,'totalSamplesReceived');
   ia={available:true,codec:ci.codec,decoderImplementation:icStr(inA,'decoderImplementation'),
    bytesReceived:icNum(inA,'bytesReceived'),packetsReceived:icNum(inA,'packetsReceived'),packetsLost:icNum(inA,'packetsLost'),jitter:icNum(inA,'jitter'),
    audioLevel:icNum(inA,'audioLevel'),totalAudioEnergy:icNum(inA,'totalAudioEnergy'),totalSamplesReceived:totalSamples,
    concealedSamples:concealed,concealedSamplesRatio:(concealed!==null&&totalSamples&&totalSamples>0)?Math.round(concealed/totalSamples*10000)/10000:null,
    jitterBufferDelay:jbd,jitterBufferEmittedCount:jbe,jitterBufferMs:(jbd!==null&&jbe&&jbe>0)?Math.round(jbd/jbe*1000*100)/100:null,
    packetsDiscarded:icNum(inA,'packetsDiscarded')};
  }else if(icAudioMode()){ia={available:false};}
  let oa=null;
  if(outA){
   const ci=icCodecOf(map,outA);
   oa={available:true,codec:ci.codec,encoderImplementation:icStr(outA,'encoderImplementation'),
    bytesSent:icNum(outA,'bytesSent'),packetsSent:icNum(outA,'packetsSent'),audioLevel:icNum(outA,'audioLevel'),
    totalAudioEnergy:icNum(outA,'totalAudioEnergy'),totalSampleDuration:icNum(outA,'totalSampleDuration'),targetBitrate:icNum(outA,'targetBitrate')};
  }else if(icAudioMode()){oa={available:false};}
  let ov=null;
  if(outV){const ci=icCodecOf(map,outV);ov={available:true,codec:ci.codec,bytesSent:icNum(outV,'bytesSent'),packetsSent:icNum(outV,'packetsSent'),framesEncoded:icNum(outV,'framesEncoded'),framesSent:icNum(outV,'framesSent')};}
  const fmtRem=(v)=>{if(!v)return null;return {fractionLost:icNum(v,'fractionLost'),packetsLost:icNum(v,'packetsLost'),roundTripTime:icNum(v,'roundTripTime'),jitter:icNum(v,'jitter'),totalRoundTripTime:icNum(v,'totalRoundTripTime')};};
  const codecs=[];map.forEach(v=>{if(v.type==='codec')codecs.push({mimeType:icStr(v,'mimeType'),payloadType:icNum(v,'payloadType'),clockRate:icNum(v,'clockRate'),channels:icNum(v,'channels'),sdpFmtpLine:icStr(v,'sdpFmtpLine')});});
  g.inbound={video:iv,audio:ia};g.outbound={audio:oa,video:ov};g.remoteInbound={video:fmtRem(remInV),audio:fmtRem(remInA)};g.codecs=codecs.slice(0,12);

  const now=Date.now();
  if(iv&&iv.available){
   if(iv.bytesReceived>0)icTimingMark('firstInboundBytesAt');
   if(iv.framesReceived>0)icTimingMark('firstFrameReceivedAt');
   if(iv.framesDecoded>0)icTimingMark('firstFrameDecodedAt');
  }
  icUpdateFreeze(g,now);
  if(icPrevBrowserStats&&icPrevBrowserAt>0&&now>icPrevBrowserAt){
   const dt=(now-icPrevBrowserAt)/1000;const prev=icPrevBrowserStats;const d={dtSec:Math.round(dt*1000)/1000};
   const diff=(a,b)=>(typeof a==='number'&&typeof b==='number'&&a>=b)?a-b:null;
   let x;
   if(iv){x=diff(iv.bytesReceived,prev.videoBytes);if(x!==null)d.videoRecvKbps=Math.round(x*8/dt/1000);
    x=diff(iv.framesDecoded,prev.videoFramesDecoded);if(x!==null)d.videoDecodedFps=Math.round(x/dt*10)/10;
    x=diff(iv.framesReceived,prev.videoFramesReceived);if(x!==null)d.videoReceivedFps=Math.round(x/dt*10)/10;}
   if(ia){x=diff(ia.bytesReceived,prev.audioBytes);if(x!==null)d.audioRecvKbps=Math.round(x*8/dt/1000);
    x=diff(ia.totalAudioEnergy,prev.audioEnergy);if(x!==null)d.audioEnergyDelta=Math.round(x*1000000)/1000000;}
   if(oa){x=diff(oa.bytesSent,prev.outAudioBytes);if(x!==null)d.outAudioKbps=Math.round(x*8/dt/1000);
    x=diff(oa.totalAudioEnergy,prev.outAudioEnergy);if(x!==null)d.outAudioEnergyDelta=Math.round(x*1000000)/1000000;}
   g.browserDelta=d;
  }
  icPrevBrowserStats={videoBytes:iv?iv.bytesReceived:null,videoFramesDecoded:iv?iv.framesDecoded:null,videoFramesReceived:iv?iv.framesReceived:null,audioBytes:ia?ia.bytesReceived:null,audioEnergy:ia?ia.totalAudioEnergy:null,outAudioBytes:oa?oa.bytesSent:null,outAudioEnergy:oa?oa.totalAudioEnergy:null};
  icPrevBrowserAt=now;
  if(iv){
   if(iv.bytesReceived!==null)icProgress(g,'browser.video.bytes',iv.bytesReceived,now);
   if(iv.framesReceived!==null)icProgress(g,'browser.video.framesReceived',iv.framesReceived,now);
   if(iv.framesDecoded!==null)icProgress(g,'browser.video.framesDecoded',iv.framesDecoded,now);
  }
  if(ia){
   if(ia.bytesReceived!==null)icProgress(g,'browser.audio.bytes',ia.bytesReceived,now);
   if(ia.totalAudioEnergy!==null)icProgress(g,'browser.audio.energy',ia.totalAudioEnergy,now);
  }
  if(oa&&oa.bytesSent!==null)icProgress(g,'browser.outAudio.bytes',oa.bytesSent,now);
  if(ov&&ov.bytesSent!==null)icProgress(g,'browser.outVideo.bytes',ov.bytesSent,now);
  g.statsError='';
 }catch(e){g.statsError=icSafeErr(e);}
 finally{icStatsBusy=false;icRenderDiag();icComputeAndRenderChain();}
}

// ---------- 红米侧统计与增量 ----------
function icUpdateRedmi(st,d){
 const g=icDiag;if(!g||!st)return;
 const v=st.video||{},a=st.audio||{};
 const ts=st.timestampMs||0;
 if(st.qualityMode){icQualityMode=st.qualityMode;}
 if(st.qualityCap!==undefined)icQualityCap=Number(st.qualityCap);
 if(st.qualityTier!==undefined)icQualityTier=Number(st.qualityTier);
 if(st.qualityLabel)icQualityLabel=st.qualityLabel;
 if(st.qualityReason!==undefined)icQualityReason=st.qualityReason;
 if(st.qualityPaused!==undefined)icQualityPaused=!!st.qualityPaused;
 if(st.qualityTargetKbps!==undefined)icQualityTargetKbps=Number(st.qualityTargetKbps);
 g.sessionState=d?{state:d.state,label:d.label,mode:d.mode,muted:d.muted,videoEnabled:d.videoEnabled,peerCameraEnabled:d.peerCameraEnabled,error:d.error,lastStopReason:d.lastStopReason,elapsedMs:d.elapsedMs}:g.sessionState;
 const pick=(o,ks)=>{const r={};ks.forEach(k=>{if(k in o)r[k]=o[k];});return r;};
 const summary={ts,
  videoTier:st.videoTier,qualityTier:st.qualityTier,qualityLabel:st.qualityLabel,qualityMode:st.qualityMode,qualityCap:st.qualityCap,qualityReason:st.qualityReason,qualityPaused:st.qualityPaused,qualityTargetKbps:st.qualityTargetKbps,batteryTempC:st.batteryTempC,thermalStatus:st.thermalStatus,
  iceState:st.iceState,iceGatheringState:st.iceGatheringState,connectionState:st.connectionState,signalingState:st.signalingState,
  dtlsState:st.dtlsState,pairState:st.pairState,pairCount:st.pairCount,selectedCandidatePairId:st.selectedCandidatePairId,
  localCandidateType:st.localCandidateType,remoteCandidateType:st.remoteCandidateType,protocol:st.protocol,rttMs:st.rttMs,availableOutgoingKbps:st.availableOutgoingKbps,
  candidateDiag:pick((st.candidateDiag||{}),['localRaw','localAccepted','localRejected','remoteReceived','remoteQueued','remoteAdded','remoteFailed','remotePending']),
  timings:st.timings||null,freeze:g.freeze||null,
  video:pick(v,['expected','remoteExpected','peerCameraEnabled','userVideoEnabled','cameraRunning','cameraFirstFrame','captureFrames','captureFps','captureWidth','captureHeight','captureLastFrameAgeMs','trackEnabled','trackState','outRtpAvailable','bytesSent','packetsSent','outKbps','framesEncoded','framesSent','keyFramesEncoded','framesPerSecond','frameWidth','frameHeight','frameRotation','displayFrameWidth','displayFrameHeight','scaleMode','scaleSource','scaleUpright','scaleCrop','codec','codecFmtp','encoderImplementation','qualityLimitationReason','avgEncodeMs','encodedFpsDelta','sentFpsDelta','remoteFractionLost','lossPct','remoteRttMs','remoteJitterMs','pausedByTier','outUnavailable','remoteInRtpAvailable','remoteVideoFrames','remoteVideoWidth','remoteVideoHeight','remoteVideoRotation','remoteVideoLastFrameAgeMs','remoteVideoActive','remoteFramesReceived','remoteFramesDecoded','remoteFramesPerSecond','remoteFrameWidth','remoteFrameHeight','remoteFrameRotation','remoteInBytes','remoteInPackets','remoteInPacketsLost','remoteJitterBufferMs','remoteTrackState','remoteTrackEnabled']),
  audio:pick(a,['expected','audioRecordStarted','audioPlayoutStarted','playoutAllowed','speakerMuted','speakerMutedForView','localPlayoutDisabled','viewOnlySend','note','trackEnabled','trackState','outRtpAvailable','outPackets','bytesSent','outKbps','captureLevel','capturePeak','captureEnergy','captureSamples','captureLevelDb','outAudioLevel','outAudioEnergy','encoderImplementation','codec','codecFmtp','inRtpAvailable','inPackets','inKbps','inAudioLevel','inAudioEnergy','jitterBufferMs','jitterMs','packetsLost','lossPct','remoteFractionLost','remoteRttMs','recordError','trackError','codecIn','audioMode','speakerphoneOn','audioFocusRequested']),
  transceivers:st.transceivers||[],sdpDiag:st.sdpDiag||null};
 g.redmiSummary=summary;
 if(ts&&ts===g.redmiTs)return;
 if(ts){g.redmiTs=ts;g.redmiSamples=(g.redmiSamples||0)+1;}
 const now=Date.now();
 if(typeof v.captureFrames==='number')icProgress(g,'redmi.captureFrames',v.captureFrames,now);
 if(typeof v.framesEncoded==='number')icProgress(g,'redmi.framesEncoded',v.framesEncoded,now);
 if(typeof v.framesSent==='number')icProgress(g,'redmi.framesSent',v.framesSent,now);
 if(typeof v.bytesSent==='number')icProgress(g,'redmi.videoBytes',v.bytesSent,now);
 if(typeof a.outPackets==='number')icProgress(g,'redmi.audioPackets',a.outPackets,now);
 if(typeof a.bytesSent==='number')icProgress(g,'redmi.audioBytes',a.bytesSent,now);
 if(typeof a.inPackets==='number')icProgress(g,'redmi.audioInPackets',a.inPackets,now);
 const prev=icPrevRedmi;
 if(prev&&ts&&prev.ts&&ts>prev.ts){
  const dt=(ts-prev.ts)/1000;const delta={dtSec:Math.round(dt*1000)/1000};
  const diff=(x,y)=>(typeof x==='number'&&typeof y==='number'&&x>=y)?x-y:null;
  let x;
  x=diff(v.bytesSent,prev.vBytes);if(x!==null)delta.videoOutKbps=Math.round(x*8/dt/1000);
  x=diff(v.framesEncoded,prev.vFramesEncoded);if(x!==null)delta.videoEncodedFps=Math.round(x/dt*10)/10;
  x=diff(v.framesSent,prev.vFramesSent);if(x!==null)delta.videoSentFps=Math.round(x/dt*10)/10;
  x=diff(v.captureFrames,prev.capFrames);if(x!==null)delta.captureFpsDelta=Math.round(x/dt*10)/10;
  x=diff(a.bytesSent,prev.aBytes);if(x!==null)delta.audioOutKbps=Math.round(x*8/dt/1000);
  x=diff(a.outPackets,prev.aPackets);if(x!==null)delta.audioOutPps=Math.round(x/dt*10)/10;
  x=diff(a.inPackets,prev.aInPackets);if(x!==null)delta.audioInPps=Math.round(x/dt*10)/10;
  g.redmiDelta=delta;
 }
 icPrevRedmi={ts,vBytes:v.bytesSent,vFramesEncoded:v.framesEncoded,vFramesSent:v.framesSent,capFrames:v.captureFrames,aBytes:a.bytesSent,aPackets:a.outPackets,aInPackets:a.inPackets};
}

// ---------- 媒体链路 11 阶段诊断 ----------
function icStage(id,label,status,detail){return {id,label,status,detail};}
function icComputeChain(){
 const g=icDiag;if(!g)return [];
 const st=g.redmiSummary||null;const v=(st&&st.video)||{};const a=(st&&st.audio)||{};
 const mode=icMode||'view';
 const videoExpected=(mode==='view'||mode==='video');
 const audioExpected=!!mode; // P4.3: VIEW/VIDEO/VOICE 均包含红米采集发送音频
 const iceState=icPc?icPc.iceConnectionState:(g.iceConnectionState||'');
 const connState=icPc?icPc.connectionState:(g.connectionState||'');
 const sigState=icPc?icPc.signalingState:(g.signalingState||'');
 const answerOk=icAnswerApplied&&sigState==='stable';
 const iceOk=(iceState==='connected'||iceState==='completed');
 const play=icPlayerSnapshot();
 const iv=(g.inbound&&g.inbound.video)||null,ia=(g.inbound&&g.inbound.audio)||null,oa=(g.outbound&&g.outbound.audio)||null;
 const now=Date.now();
 const sinceAnswer=g.answerAt?now-g.answerAt:0;
 const sinceStart=now-(g.startedAt||now);
 const redmiStale=!!(st&&typeof st.ts==='number'&&st.ts>0&&(now-st.ts)>6000);
 const staleNote=redmiStale?('红米统计延迟 '+(now-st.ts)+'ms；'):'';
 const age=k=>icProgressAge(g,k);
 const videoPaused=(v.userVideoEnabled===false||v.trackEnabled===false||(g.sessionState&&g.sessionState.videoEnabled===false&&icVideoMode()));
 const out=[];
 // 1 信令
 if(g.answerError)out.push(icStage('signaling','信令协商','bad','应答处理失败: '+g.answerError));
 else if(answerOk)out.push(icStage('signaling','信令协商','ok','Answer已应用，signaling=stable，远端候选已添加 '+g.serverCandidatesAdded));
 else if(g.offerAt)out.push(icStage('signaling','信令协商','wait','Offer已发送，等待Answer/轮询'));
 else out.push(icStage('signaling','信令协商','wait','尚未发送Offer'));
 // 2 ICE
 if(iceOk)out.push(icStage('ice','ICE 连接','ok','ice='+iceState+' conn='+connState+' pair='+((st&&st.pairState)||(g.pair&&g.pair.state)||'—')+' rtt='+((st&&st.rttMs)||(g.pair&&g.pair.rttMs)||'—')+'ms'));
 else if(iceState==='failed'||iceState==='disconnected')out.push(icStage('ice','ICE 连接','bad','ice='+iceState+' conn='+connState));
 else if(iceState==='checking'||iceState==='new'||connState==='connecting'||connState==='new')out.push(icStage('ice','ICE 连接','wait','ice='+iceState+' conn='+connState));
 else out.push(icStage('ice','ICE 连接','unknown','ice='+iceState+' conn='+connState));
 // 3 DTLS
 const dtls=(g.transport&&g.transport.dtlsState)||(st&&st.dtlsState)||'';
 if(dtls==='connected')out.push(icStage('dtls','DTLS 加密连接','ok','dtls=connected role='+((g.transport&&g.transport.iceRole)||'—')));
 else if(dtls==='new'||dtls==='connecting')out.push(icStage('dtls','DTLS 加密连接','wait','dtls='+dtls));
 else if(dtls==='failed'||dtls==='closed')out.push(icStage('dtls','DTLS 加密连接','bad','dtls='+dtls));
 else out.push(icStage('dtls','DTLS 加密连接','unknown','dtls='+(dtls||'unavailable')));
 // 4 红米视频采集
 if(!videoExpected)out.push(icStage('redmi_capture_video','红米视频采集','ok','本模式不采集视频'));
 else if(!st)out.push(icStage('redmi_capture_video','红米视频采集','wait','等待红米统计'));
 else if(videoPaused)out.push(icStage('redmi_capture_video','红米视频采集','ok','视频已关闭/暂停（用户操作或档位暂停）'));
 else if(v.cameraRunning===true&&typeof v.captureFrames==='number'&&v.captureFrames>0){
  const aCap=age('redmi.captureFrames');
  if(aCap!==null&&aCap>3000)out.push(icStage('redmi_capture_video','红米视频采集',redmiStale?'wait':'bad',staleNote+'captureFrames 停滞 '+aCap+'ms，最近帧间隔='+icFmtU(v.captureLastFrameAgeMs,'ms')));
  else out.push(icStage('redmi_capture_video','红米视频采集','ok',staleNote+'cameraRunning=true captureFrames='+v.captureFrames+' captureFps='+icFmtU(v.captureFps)+' '+icFmtU(v.captureWidth,'')+'x'+icFmtU(v.captureHeight,'')+' 最近帧='+icFmtU(v.captureLastFrameAgeMs,'ms')));
 }else if(v.cameraRunning===true)out.push(icStage('redmi_capture_video','红米视频采集',(sinceAnswer>3000&&!redmiStale)?'bad':'wait',staleNote+'摄像头已打开但未输出帧 captureFrames='+icFmtU(v.captureFrames)));
 else out.push(icStage('redmi_capture_video','红米视频采集',(sinceStart>3000&&!redmiStale)?'bad':'wait',staleNote+'cameraRunning=false'));
 // 5 红米视频编码
 if(!videoExpected)out.push(icStage('redmi_encode_video','红米视频编码','ok','本模式不编码视频'));
 else if(!st)out.push(icStage('redmi_encode_video','红米视频编码','wait','等待红米统计'));
 else if(videoPaused)out.push(icStage('redmi_encode_video','红米视频编码','ok','视频已关闭/暂停'));
 else if(v.outRtpAvailable!==true)out.push(icStage('redmi_encode_video','红米视频编码',(sinceAnswer>3000&&!redmiStale)?'bad':'wait',staleNote+'尚无 outbound-rtp 统计'+(v.outUnavailable?(' unavailable='+JSON.stringify(v.outUnavailable)):'')));
 else if(typeof v.framesEncoded!=='number')out.push(icStage('redmi_encode_video','红米视频编码','unknown','framesEncoded unavailable'));
 else if(v.framesEncoded===0&&(v.captureFrames||0)>10)out.push(icStage('redmi_encode_video','红米视频编码',redmiStale?'wait':'bad',staleNote+'已采集 '+(v.captureFrames)+' 帧但 framesEncoded=0（编码器未输出） codec='+(v.codec||'—')+' encoder='+(v.encoderImplementation||'—')));
 else if(v.framesEncoded>0){
  const aEnc=age('redmi.framesEncoded'),aSent=age('redmi.framesSent');
  if(aEnc!==null&&aEnc>3000)out.push(icStage('redmi_encode_video','红米视频编码',redmiStale?'wait':'bad',staleNote+'framesEncoded 停滞 '+aEnc+'ms'));
  else if(v.framesSent!==undefined&&aSent!==null&&aSent>3000)out.push(icStage('redmi_encode_video','红米视频编码',redmiStale?'wait':'bad',staleNote+'framesSent 停滞 '+aSent+'ms'));
  else out.push(icStage('redmi_encode_video','红米视频编码','ok','codec='+(v.codec||'—')+' encoder='+(v.encoderImplementation||'unavailable')+' framesEncoded='+v.framesEncoded+' framesSent='+icFmtU(v.framesSent)+' keyFrames='+icFmtU(v.keyFramesEncoded)+' fps='+icFmtU(v.framesPerSecond)+' outKbps='+icFmtU(v.outKbps)+' '+icFmtU(v.displayFrameWidth||v.frameWidth,'')+'x'+icFmtU(v.displayFrameHeight||v.frameHeight,'')+(v.displayFrameWidth&&v.displayFrameWidth!==v.frameWidth?'(raw='+icFmtU(v.frameWidth,'')+'x'+icFmtU(v.frameHeight,'')+' rot='+icFmtU(v.frameRotation,'')+')':'')+' qlim='+(v.qualityLimitationReason||'unavailable')+' avgEncMs='+icFmtU(v.avgEncodeMs)));
 }else out.push(icStage('redmi_encode_video','红米视频编码','wait','等待首批编码帧'));
 // 6 红米音频采集
 if(!audioExpected)out.push(icStage('redmi_capture_audio','红米音频采集','ok','本模式不采集音频'));
 else if(!st)out.push(icStage('redmi_capture_audio','红米音频采集','wait','等待红米统计'));
 else if(a.audioRecordStarted===true&&a.outRtpAvailable===true&&typeof a.outPackets==='number'&&a.outPackets>0){
  const aAud=age('redmi.audioPackets');
  if(aAud!==null&&aAud>3000)out.push(icStage('redmi_capture_audio','红米音频采集','bad','outPackets 停滞 '+aAud+'ms'));
  else out.push(icStage('redmi_capture_audio','红米音频采集','ok','AudioRecord已启动 outPackets='+a.outPackets+' outKbps='+icFmtU(a.outKbps)+' micLevel='+icFmtU(a.captureLevel)+' micDb='+icFmtU(a.captureLevelDb)+' micEnergy='+icFmtU(a.captureEnergy)+' codec='+(a.codec||'—')+' speakerMuted='+a.speakerMutedForView));
 }else if(a.audioRecordStarted===false)out.push(icStage('redmi_capture_audio','红米音频采集',sinceAnswer>3000?'bad':'wait','AudioRecord未启动'+(a.recordError?(' err='+a.recordError):'')));
 else out.push(icStage('redmi_capture_audio','红米音频采集',sinceAnswer>3000?'bad':'wait','AudioRecord已启动但尚未发送RTP outPackets='+icFmtU(a.outPackets)));
 // 7 RTP 媒体发送
 if(!st)out.push(icStage('redmi_send_rtp','RTP 媒体发送','wait','等待红米统计'));
 else{
  const parts=[];let anyBad=false,anyWait=false,sentCount=0,expectedCount=0;
  if(videoExpected&&!videoPaused){
   expectedCount++;
   if(v.outRtpAvailable!==true){anyWait=true;parts.push('视频:等待outbound统计');}
   else if(!(typeof v.bytesSent==='number'&&v.bytesSent>0&&typeof v.packetsSent==='number'&&v.packetsSent>0)){
    if((v.framesEncoded||0)>0){anyBad=true;parts.push('视频:framesEncoded='+v.framesEncoded+'但未发送RTP');}else anyWait=true;
    parts.push('视频 bytesSent='+icFmtU(v.bytesSent)+' packetsSent='+icFmtU(v.packetsSent));
   }else{
    const aV=age('redmi.videoBytes');
    if(aV!==null&&aV>3000){anyBad=true;parts.push('视频RTP停滞 '+aV+'ms');}
    else{sentCount++;parts.push('视频 '+icFmtU(v.outKbps,'kbps')+' packetsSent='+v.packetsSent+' framesSent='+icFmtU(v.framesSent)+' bytesSent='+v.bytesSent);}
   }
  }else if(videoExpected)parts.push('视频:已暂停');
  if(audioExpected&&!icMuted){
   expectedCount++;
   if(a.outRtpAvailable!==true){anyWait=true;parts.push('音频:等待outbound统计');}
   else if(!(typeof a.bytesSent==='number'&&a.bytesSent>0&&typeof a.outPackets==='number'&&a.outPackets>0)){
    if(a.audioRecordStarted)anyBad=true;else anyWait=true;parts.push('音频 bytesSent='+icFmtU(a.bytesSent)+' outPackets='+icFmtU(a.outPackets));
   }else{
    const aA=age('redmi.audioPackets');
    if(aA!==null&&aA>3000){anyBad=true;parts.push('音频RTP停滞 '+aA+'ms');}
    else{sentCount++;parts.push('音频 '+icFmtU(a.outKbps,'kbps')+' outPackets='+a.outPackets+' bytesSent='+a.bytesSent+' audioLevel='+icFmtU(a.outAudioLevel));}
   }
  }else if(audioExpected)parts.push('音频:已静音（不发送）');
  if(expectedCount===0)out.push(icStage('redmi_send_rtp','RTP 媒体发送','ok','本模式无需要检查的发送轨道（'+parts.join('；')+'）'));
  else out.push(icStage('redmi_send_rtp','RTP 媒体发送',anyBad?(redmiStale?'wait':'bad'):(sentCount>0?'ok':(anyWait?'wait':'bad')),staleNote+(parts.join('；')||'—')));
 }
 // 8 浏览器媒体接收
 if(!icPc)out.push(icStage('browser_receive','浏览器媒体接收','wait','PeerConnection 未建立'));
 else{
  const parts=[];let anyBad=false,anyWait=false,receivedCount=0,expectedCount=0;
  if(videoExpected&&!videoPaused){
   expectedCount++;
   if(!iv||iv.available===false){anyWait=true;parts.push('视频:等待浏览器getStats');}
   else if(!(typeof iv.bytesReceived==='number'&&iv.bytesReceived>0)){
    const redmiSending=(v.outRtpAvailable===true&&(v.bytesSent||0)>0)&&!redmiStale;
    if(redmiSending&&sinceAnswer>3000){anyBad=true;parts.push('视频:红米已发送RTP但浏览器bytesReceived=0');}else{anyWait=true;parts.push('视频:尚未收到媒体');}
   }else{
    const aB=age('browser.video.bytes');
    if(aB!==null&&aB>3000){anyBad=true;parts.push('视频接收停滞 '+aB+'ms');}
    else{receivedCount++;parts.push('视频 bytesReceived='+iv.bytesReceived+' packetsReceived='+icFmtU(iv.packetsReceived)+' kbps='+icFmtU((g.browserDelta||{}).videoRecvKbps)+' loss='+icFmtU(iv.packetsLost));}
   }
  }else if(videoExpected)parts.push('视频:已暂停');
  if(audioExpected&&!icMuted){
   expectedCount++;
   if(!ia||ia.available===false){anyWait=true;parts.push('音频:等待浏览器getStats');}
   else if(!(typeof ia.bytesReceived==='number'&&ia.bytesReceived>0)){
    const redmiSending=(a.outRtpAvailable===true&&(a.bytesSent||0)>0)&&!redmiStale;
    if(redmiSending&&sinceAnswer>3000){anyBad=true;parts.push('音频:红米已发送RTP但浏览器bytesReceived=0');}else{anyWait=true;parts.push('音频:尚未收到媒体');}
   }else{
    const aA=age('browser.audio.bytes');
    if(aA!==null&&aA>3000){anyBad=true;parts.push('音频接收停滞 '+aA+'ms');}
    else{receivedCount++;parts.push('音频 bytesReceived='+ia.bytesReceived+' packetsReceived='+icFmtU(ia.packetsReceived)+' kbps='+icFmtU((g.browserDelta||{}).audioRecvKbps)+' audioLevel='+icFmtU(ia.audioLevel));}
   }
  }else if(audioExpected)parts.push('音频:已静音（不发送）');
  if(expectedCount===0)out.push(icStage('browser_receive','浏览器媒体接收','ok','本模式无需要检查的接收轨道（'+parts.join('；')+'）'));
  else out.push(icStage('browser_receive','浏览器媒体接收',anyBad?'bad':(receivedCount>0?'ok':(anyWait?'wait':'bad')),parts.join('；')||'—'));
 }
 // 9 浏览器视频解码
 if(!videoExpected)out.push(icStage('browser_decode_video','浏览器视频解码','ok','本模式不接收视频'));
 else if(videoPaused)out.push(icStage('browser_decode_video','浏览器视频解码','ok','视频已关闭/暂停'));
 else if(!iv||iv.available===false)out.push(icStage('browser_decode_video','浏览器视频解码','wait','等待浏览器视频统计'));
 else if(typeof iv.framesDecoded==='number'&&iv.framesDecoded>0){
  const aD=age('browser.video.framesDecoded');
  if(aD!==null&&aD>3000)out.push(icStage('browser_decode_video','浏览器视频解码','bad','framesDecoded 停滞 '+aD+'ms'));
  else out.push(icStage('browser_decode_video','浏览器视频解码','ok','codec='+(iv.codec||'—')+' decoder='+(iv.decoderImplementation||'unavailable')+' framesDecoded='+iv.framesDecoded+' framesReceived='+icFmtU(iv.framesReceived)+' keyFramesDecoded='+icFmtU(iv.keyFramesDecoded)+' framesDropped='+icFmtU(iv.framesDropped)+' fps='+icFmtU(iv.framesPerSecond)+' raw='+icFmtU(iv.frameWidth,'')+'x'+icFmtU(iv.frameHeight,'')+' 显示='+icFmtU(play.videoWidth,'')+'x'+icFmtU(play.videoHeight,'')+' jitterBuf='+icFmtU(iv.jitterBufferMs,'ms')+' avgDecMs='+icFmtU(iv.avgDecodeMs)));
 }else if(typeof iv.framesReceived==='number'&&iv.framesReceived>0)out.push(icStage('browser_decode_video','浏览器视频解码','bad','已收到 '+iv.framesReceived+' 帧但 framesDecoded='+icFmtU(iv.framesDecoded)));
 else if(typeof iv.bytesReceived==='number'&&iv.bytesReceived>0)out.push(icStage('browser_decode_video','浏览器视频解码','bad','已收到RTP字节但未组装/解码出视频帧 framesReceived='+icFmtU(iv.framesReceived)));
 else out.push(icStage('browser_decode_video','浏览器视频解码','wait','等待视频数据'));
 // 10 浏览器画面播放
 if(!videoExpected)out.push(icStage('browser_play_video','浏览器画面播放','ok','本模式无远端视频画面'));
 else if(videoPaused)out.push(icStage('browser_play_video','浏览器画面播放','ok','视频已关闭/暂停'));
 else{
  const decoded=(iv&&typeof iv.framesDecoded==='number')?iv.framesDecoded:0;
  if(!play.hasSrc){
   if(decoded>0)out.push(icStage('browser_play_video','浏览器画面播放','bad','已解码 '+decoded+' 帧但播放器未绑定MediaStream（srcObject为空）'));
   else out.push(icStage('browser_play_video','浏览器画面播放','wait','等待远端视频轨道绑定播放器'));
  }else if(decoded===0)out.push(icStage('browser_play_video','浏览器画面播放','wait','播放器已绑定，等待解码帧'));
  else if(play.videoWidth<=0||play.readyState<2)out.push(icStage('browser_play_video','浏览器画面播放','wait','等待首帧渲染 videoWidth='+play.videoWidth+' readyState='+play.readyState+' paused='+play.paused));
  else if(play.paused||play.ended)out.push(icStage('browser_play_video','浏览器画面播放','bad','播放器未播放 paused='+play.paused+' ended='+play.ended+' err='+(play.playError||'—')));
  else{
   const aP=age('player.currentTime');
   if(aP!==null&&aP>3000)out.push(icStage('browser_play_video','浏览器画面播放','bad','播放进度停滞 '+aP+'ms'));
   else if(play.playBlocked)out.push(icStage('browser_play_video','浏览器画面播放','wait','画面可能以静音自动播放，声音被浏览器阻止；请点击“开启声音/播放”'));
   else out.push(icStage('browser_play_video','浏览器画面播放','ok','video='+play.videoWidth+'x'+play.videoHeight+' readyState='+play.readyState+' currentTime='+Number(play.currentTime||0).toFixed(2)+' paused='+play.paused+' muted='+play.muted+' playErr='+(play.playError||'—')));
  }
 }
 // 11 浏览器声音播放
 if(!icPlaysRemoteAudio())out.push(icStage('browser_play_audio','浏览器声音播放','ok','本模式不播放远端音频'));
 else{
  const hasAudio=ia&&typeof ia.bytesReceived==='number'&&ia.bytesReceived>0;
  const hasLiveAudio=(play.srcTracks||[]).some(t=>t.kind==='audio'&&t.readyState==='live');
  if(!hasAudio)out.push(icStage('browser_play_audio','浏览器声音播放','wait','等待远端音频数据'));
  else if(!play.hasSrc)out.push(icStage('browser_play_audio','浏览器声音播放','bad','已收到音频RTP但播放器未绑定MediaStream'));
  else if(!hasLiveAudio)out.push(icStage('browser_play_audio','浏览器声音播放','bad','收到音频数据但播放器无 live audio track（ontrack/轨道异常）'));
  else if(play.muted&&icLocalMuted)out.push(icStage('browser_play_audio','浏览器声音播放','ok','本机已静音（用户本地静音），音频仍在接收；点击“取消本地静音”恢复'));
  else if(play.muted)out.push(icStage('browser_play_audio','浏览器声音播放','bad','播放器处于静音状态（muted=true），请点击“开启声音/播放”'));
  else if(play.volume<=0)out.push(icStage('browser_play_audio','浏览器声音播放','bad','播放器音量为0'));
  else if(play.paused||play.ended)out.push(icStage('browser_play_audio','浏览器声音播放',play.playBlocked?'wait':'bad','播放器未播放 paused='+play.paused+' playErr='+(play.playError||'—')));
  else if(play.playBlocked)out.push(icStage('browser_play_audio','浏览器声音播放','wait','浏览器阻止声音自动播放，请点击“开启声音/播放”'));
  else{
   const aP=age('player.currentTime'),aA=age('browser.audio.bytes');
   if(aP!==null&&aP>3000)out.push(icStage('browser_play_audio','浏览器声音播放','bad','播放进度停滞 '+aP+'ms'));
   else if(aA!==null&&aA>3000)out.push(icStage('browser_play_audio','浏览器声音播放','bad','音频接收停滞 '+aA+'ms'));
   else out.push(icStage('browser_play_audio','浏览器声音播放','ok','readyState='+play.readyState+' currentTime='+Number(play.currentTime||0).toFixed(2)+' muted=false volume='+play.volume+' audioLevel='+icFmtU(ia.audioLevel)+' energy='+icFmtU(ia.totalAudioEnergy)+' jitterBuf='+icFmtU(ia.jitterBufferMs,'ms')+' loss='+icFmtU(ia.packetsLost)+' codec='+(ia.codec||'—')));
  }
 }
 return out;
}
function icComputeDiagnosis(stages){
 const map={};stages.forEach(s=>{map[s.id]=s;});
 const out=[];const bad=id=>map[id]&&map[id].status==='bad';const wait=id=>map[id]&&map[id].status==='wait';
 if(bad('signaling'))out.push('信令协商失败：'+map.signaling.detail);
 else if(bad('ice'))out.push('ICE 连接失败或中断：'+map.ice.detail);
 else if(bad('dtls'))out.push('DTLS 加密连接失败：'+map.dtls.detail);
 else if(bad('redmi_capture_video'))out.push('红米摄像头未持续输出视频帧：'+map.redmi_capture_video.detail);
 else if(bad('redmi_encode_video'))out.push('已连接，但红米视频编码异常/未输出帧：'+map.redmi_encode_video.detail);
 else if(bad('redmi_send_rtp'))out.push('已连接，但红米未正常发送媒体 RTP：'+map.redmi_send_rtp.detail);
 else if(bad('browser_receive'))out.push('红米正在发送，但浏览器未收到完整媒体：'+map.browser_receive.detail);
 else if(bad('browser_decode_video'))out.push('浏览器已收到视频，但未成功解码：'+map.browser_decode_video.detail);
 else if(bad('browser_play_video'))out.push('浏览器视频已到达但播放器未正常播放：'+map.browser_play_video.detail);
 else if(bad('browser_play_audio'))out.push('浏览器音频播放异常：'+map.browser_play_audio.detail);
 else if(wait('browser_play_audio')&&icPlaysRemoteAudio())out.push('浏览器声音等待用户操作：'+map.browser_play_audio.detail);
 else if(wait('browser_play_video')&&icVideoMode())out.push('浏览器画面等待启动：'+map.browser_play_video.detail);
 else if(bad('redmi_capture_audio'))out.push('红米音频采集/发送异常：'+map.redmi_capture_audio.detail);
 else{
  const nonOk=stages.filter(s=>s.status!=='ok');
  const audioOk=map.browser_play_audio&&map.browser_play_audio.status==='ok';
  const videoOk=!icVideoMode()||(map.browser_play_video&&map.browser_play_video.status==='ok');
  if(audioOk&&videoOk)out.push('媒体链路各阶段正常：采集→编码→RTP→接收→解码→播放均有进展。');
  else if(nonOk.length)out.push('等待媒体链路数据：'+nonOk.slice(0,3).map(s=>s.label+'['+icStatusName(s.status)+'] '+s.detail).join('；'));
  else out.push('等待媒体统计数据…');
 }
 return out;
}
function icStatusName(s){return ({ok:'正常',bad:'异常',wait:'等待',unknown:'未知'})[s]||s||'未知';}
function icRenderChain(){
 const elC=el('icChain');if(!elC)return;
 const st=icDiag?icDiag.stages:icChain;
 if(!st||!st.length){elC.textContent='—';return;}
 const lines=st.map(s=>'['+icStatusName(s.status)+'] '+s.label+': '+s.detail);
 if(icDiagnosis&&icDiagnosis.length)lines.push('', '可能原因/结论:', icDiagnosis.map(x=>'- '+x).join('\n'));
 elC.textContent=lines.join('\n');
}
function icComputeAndRenderChain(){
 if(!icDiag){icChain=[];icDiagnosis=[];icRenderChain();return;}
 // 已挂断/会话结束后保留最后一次诊断快照，不让 cleanup 后的 DOM 状态覆盖历史结论
 if(!icPc&&!icSid&&icDiag.stages&&icDiag.stages.length){icRenderChain();return;}
 icUpdatePlaybackProgress(icDiag);
 icChain=icComputeChain();
 icDiag.stages=icChain.map(s=>({id:s.id,label:s.label,status:s.status,detail:s.detail}));
 icDiagnosis=icComputeDiagnosis(icChain);
 icDiag.diagnosis=icDiagnosis;
 icRenderChain();
}

// ---------- 脱敏报告 ----------
function icMaskText(s){
 return String(s||'')
  .replace(/\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b/g,'$1.***.***.$4')
  .replace(/\b([0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{0,4}){2,7})\b/g,m=>m.length>10?m.slice(0,6)+'…':m);
}
function icBuildReport(){
 const g=icDiag||icDiagInit();
 const p=icPlayerSnapshot(),st=g.redmiSummary||{},v=st.video||{},a=st.audio||{};
 const iv=g.inbound&&g.inbound.video,ia=g.inbound&&g.inbound.audio,oa=g.outbound&&g.outbound.audio;
 const L=[];
 L.push('PocketCPE 脱敏诊断报告 '+new Date().toISOString());
 L.push('模式='+(icMode||'-')+' state='+(icPc?icPc.connectionState:'-')+' sidPrefix='+(icSid?icSid.slice(0,6):'-')+' HTTPS='+window.isSecureContext);
 L.push('UA='+navigator.userAgent);
 L.push('','--- 媒体链路诊断 ---');
 (g.stages||[]).forEach(s=>L.push('['+icStatusName(s.status)+'] '+s.label+': '+s.detail));
 L.push('结论: '+((g.diagnosis&&g.diagnosis.length)?g.diagnosis.join(' | '):'-'));
 L.push('','--- 信令与 ICE ---');
 L.push('gather='+g.gatheringState+' ice='+g.iceConnectionState+' conn='+g.connectionState+' signaling='+g.signalingState);
 L.push('localCandidates total='+g.localTotal+' types='+JSON.stringify(g.localTypes||{})+' end='+!!g.localEnd);
 L.push('serverCandidates recv='+g.serverCandidatesReceived+' added='+g.serverCandidatesAdded+' failed='+g.serverCandidatesFailed+' types='+JSON.stringify(g.serverTypes||{})+' redmiLocal='+JSON.stringify((st.candidateDiag)||{}));
 if(g.pair)L.push('selectedPair state='+g.pair.state+' nominated='+!!g.pair.nominated+' req='+g.pair.requestsSent+'/'+g.pair.requestsReceived+' resp='+g.pair.responsesSent+'/'+g.pair.responsesReceived+' bytes='+g.pair.bytesSent+'/'+g.pair.bytesReceived+' rtt='+icFmtU(g.pair.rttMs,'ms')+' localType='+String(g.pair.local||'').split('/').slice(0,2).join('/')+' remoteType='+String(g.pair.remote||'').split('/').slice(0,2).join('/'));
 L.push('transport dtls='+(g.transport&&g.transport.dtlsState||'-')+' dtlsRole='+(g.transport&&g.transport.dtlsRole||'-')+' iceRole='+(g.transport&&g.transport.iceRole||'-'));
 L.push('answerError='+(g.answerError||'-')+' addErrors='+JSON.stringify(g.addErrors||[]));
 L.push('trackEvents='+JSON.stringify(g.trackEvents||[]));
 L.push('playback='+JSON.stringify(p));
 L.push('playerLayout='+JSON.stringify(icPlayerLayout()));
 L.push('quality mode='+icQualityMode+' tier='+icQualityTier+' label='+icQualityLabel+' cap='+icQualityCap+' reason='+icQualityReason+' paused='+icQualityPaused+' localMuted='+icLocalMuted);
 L.push('timings='+JSON.stringify(g.timings||{}));
 L.push('freeze='+JSON.stringify(g.freeze||{})+' iceRestarts='+(g.iceRestartCount||0)+' reconnectAttempts='+(g.reconnectAttempts||0)+' codecPref='+(g.codecPref||'default')+' codecFallback='+(g.codecFallback||'-'));
 L.push('','--- 浏览器 getStats ---');
 L.push('inbound.video='+JSON.stringify(iv||null));
 L.push('inbound.audio='+JSON.stringify(ia||null));
 L.push('outbound.audio='+JSON.stringify(oa||null));
 L.push('remoteInbound='+JSON.stringify(g.remoteInbound||{}));
 L.push('browserDelta='+JSON.stringify(g.browserDelta||{}));
 L.push('codecs='+JSON.stringify(g.codecs||[]));
 L.push('','--- 红米侧摘要 ---');
 L.push('redmiSamples='+g.redmiSamples+' redmiDelta='+JSON.stringify(g.redmiDelta||{}));
 L.push('connection ice='+(st.iceState||'-')+' conn='+(st.connectionState||'-')+' dtls='+(st.dtlsState||'-')+' pair='+(st.pairState||'-')+' rtt='+icFmtU(st.rttMs,'ms')+' avail='+icFmtU(st.availableOutgoingKbps,'kbps')+' tier='+(st.videoTier!==undefined?st.videoTier:'-')+' qualityReason='+(st.qualityReason||'-')+' temp='+icFmtU(st.batteryTempC,'C')+' thermal='+(st.thermalStatus!==undefined?st.thermalStatus:'-'));
 L.push('timings='+JSON.stringify(st.timings||{}));
 L.push('video='+JSON.stringify(v));
 L.push('audio='+JSON.stringify(a));
 L.push('transceivers='+JSON.stringify(st.transceivers||[]));
 L.push('sdp='+JSON.stringify(st.sdpDiag||{}));
 return L.join('\n');
}
async function icCopyReport(){
 const text=icMaskText(icBuildReport());
 let ok=false;
 try{if(navigator.clipboard&&navigator.clipboard.writeText){await navigator.clipboard.writeText(text);ok=true;}}catch(e){}
 if(!ok){
  try{
   const ta=document.createElement('textarea');ta.value=text;ta.setAttribute('readonly','');
   ta.style.position='fixed';ta.style.left='-9999px';document.body.appendChild(ta);
   ta.select();ok=document.execCommand('copy');document.body.removeChild(ta);
  }catch(e){}
 }
 el('icCopyNote').textContent=ok?'已复制脱敏诊断报告':'复制失败，已展开到诊断框';
 if(!ok)el('icChain').textContent=text;
}

// ---------- P4.2 画质 / 重连 / ICE Restart ----------
function icClearReconnect(){
 if(icReconnect.timer){clearTimeout(icReconnect.timer);icReconnect.timer=null;}
 icReconnect.active=false;icReconnect.reason='';icReconnect.nextAt=0;
}
function icClearStableTimer(){
 if(icStableTimer){clearTimeout(icStableTimer);icStableTimer=null;}
}
function icUpdateReconnectUI(){
 const b=el('icConnBanner');if(!b)return;
 if(icReconnect.active){
  const left=Math.max(0,Math.round((icReconnect.nextAt-Date.now())/1000));
  b.textContent='网络异常（'+icReasonText(icReconnect.reason)+'），'+left+' 秒后自动重连（第 '+icReconnect.attempt+'/'+icReconnect.max+' 次）…';
 }else if(icPc&&icPc.iceConnectionState==='disconnected'){
  b.textContent='网络波动，等待自动恢复/ICE 重启…';
 }else{
  b.textContent='';
 }
}
function icScheduleStableReset(){
 icClearStableTimer();
 icStableTimer=setTimeout(()=>{
  icStableTimer=null;
  if(!icPc||icPc.connectionState!=='connected'||icPc.iceConnectionState!=='connected')return;
  icReconnect.attempt=0;icReconnect.active=false;icIceRestartCount=0;
  if(icDiag){icDiag.reconnectAttempts=0;icDiag.iceRestartCount=0;}
  icUpdateReconnectUI();
 },8000);
}
function icSchedulePoll(delayMs){
 if(icPollTimer){clearTimeout(icPollTimer);icPollTimer=null;}
 if(!icSid)return;
 let delay=delayMs;
 if(delay===undefined||delay===null){
  delay=(icPc&&icPc.connectionState==='connected'&&icAnswerApplied)?icPollActiveMs:icPollConnectingMs;
  if(icPc&&icPc.iceConnectionState==='disconnected')delay=300;
 }
 icPollTimer=setTimeout(()=>{icPollTimer=null;if(icSid)icPoll();},delay);
}
function icKickPoll(delay){if(icSid)icSchedulePoll(delay===undefined?0:delay);}
function icScheduleAutoReconnect(reason,mode,delayOverride){
 if(icUserStopped||!mode)return;
 if(icReconnect.timer)return;
 icClearStableTimer();
 if(icReconnect.attempt>=icReconnect.max){
  icReconnect.active=false;icSetState('连接失败，已停止自动重连','bad');icUpdateReconnectUI();return;
 }
 icReconnect.attempt++;
 const delay=delayOverride!==undefined?delayOverride:Math.min(8000,1000*Math.pow(2,icReconnect.attempt-1));
 icReconnect.active=true;icReconnect.reason=reason;icReconnect.nextAt=Date.now()+delay;
 if(icDiag)icDiag.reconnectAttempts=icReconnect.attempt;
 icUpdateReconnectUI();
 const attempt=icReconnect.attempt;
 icReconnect.timer=setTimeout(()=>{
  icReconnect.timer=null;
  if(icUserStopped)return;
  icStart(mode,{auto:true,reason:reason,attempt:attempt});
 },delay);
}
async function icIceRestart(reason){
 if(icIceRestartInFlight||!icPc||!icSid||icUserStopped)return false;
 if(icIceRestartCount>=icIceRestartMax)return false;
 if(!icAnswerApplied&&icPc.signalingState!=='stable')return false;
 icIceRestartInFlight=true;icIceRestartCount++;
 if(icDiag){icDiag.iceRestartCount=icIceRestartCount;}
 el('icNetBanner').textContent='ICE 重启中（第 '+icIceRestartCount+'/'+icIceRestartMax+' 次）…';
 try{
  const offer=await icPc.createOffer({iceRestart:true});
  await icPc.setLocalDescription(offer);
  icAnswerApplied=false;icLastAnswerSdp='';icAwaitingAnswer=true;
  if(icDiag){icDiag.signalingState=icPc.signalingState;icDiag.offerAt=icDiag.offerAt||Date.now();}
  icTimingMark('iceRestart'+icIceRestartCount+'OfferAt');
  const sid=icSid;
  const sig=await icPost('intercom/signal',{sid,type:'offer',sdp:offer.sdp});
  if(!sig.ok)throw Error(sig.error||'ice_restart_offer_failed');
  icKickPoll(0);
  return true;
 }catch(e){
  icAwaitingAnswer=false;
  if(icDiag&&icDiag.pollErrors.length<5)icDiag.pollErrors.push('iceRestart:'+icSafeErr(e));
  return false;
 }finally{icIceRestartInFlight=false;}
}
async function icSetQuality(val){
 if(!icSid||icMode==='voice')return;
 const v=(val==='auto')?'auto':String(Math.max(1,Math.min(4,parseInt(val,10)||2)));
 icQualityMode=(v==='auto')?'auto':'manual';
 if(v!=='auto'){icQualityCap=parseInt(v,10);icQualityTier=icQualityCap;}
 icUpdateQualityUI();
 const act=v==='auto'?'quality_auto':('quality_'+v);
 try{
  const r=await icPost('intercom/action',{sid:icSid,action:act});
  if(!r.ok)throw Error(r.error||'quality_failed');
  icKickPoll(0);
 }catch(e){
  if(icDiag&&icDiag.pollErrors.length<5)icDiag.pollErrors.push('quality:'+icSafeErr(e));
 }
}

// ---------- 会话生命周期 ----------
async function icCleanup(){
 if(icPollTimer){clearTimeout(icPollTimer);icPollTimer=null;}
 if(icIceRestartTimer){clearTimeout(icIceRestartTimer);icIceRestartTimer=null;}
 if(icAttachTimer){clearTimeout(icAttachTimer);icAttachTimer=null;}
 icClearStableTimer();
 icPollBusy=false;icIceRestartInFlight=false;icPollGen++;
 icSid=null;icMode=null;icAnswerApplied=false;icLastAnswerSdp='';icMuted=false;icVideoOn=true;
 icAwaitingAnswer=false;icBundlingOffer=false;
 if(icPc){
  try{icPc.ontrack=null;icPc.onicecandidate=null;icPc.onicegatheringstatechange=null;icPc.oniceconnectionstatechange=null;icPc.onsignalingstatechange=null;icPc.onicecandidateerror=null;icPc.onconnectionstatechange=null;icPc.close();}catch(e){}
  icPc=null;
 }
 if(icVideoTransceiver&&icVideoTransceiver.sender&&typeof icVideoTransceiver.sender.replaceTrack==='function'){try{icVideoTransceiver.sender.replaceTrack(null);}catch(e){}}
 if(icLocalCamTrack){try{icLocalCamTrack.stop();}catch(e){}}
 icLocalCamTrack=null;icLocalCameraOn=false;icLocalCamFacing='user';icLocalPreviewVisible=false;icVideoTransceiver=null;icSwappedMain=false;icCamBusy=false;icFlipBusy=false;icCamError='';icFlipError='';icResetPip();
 const lp0=el('localPreview');if(lp0){try{lp0.pause();}catch(e){}lp0.srcObject=null;lp0.classList.remove('mirror');}
 const lw0=el('localPreviewWrap');if(lw0){lw0.hidden=true;lw0.classList.remove('dragging','snapping');}
 if(icLocal){try{icLocal.getTracks().forEach(t=>t.stop());}catch(e){}icLocal=null;}
 icRemoteTracks.forEach(t=>{try{t.stop&&t.stop();}catch(e){}});
 icRemoteTracks=new Map();icRemoteStream=null;icVideoTrack=null;icAudioTrack=null;
 icPendingLocalCands=[];icCandQueue=[];
 try{icVideoEl.pause();}catch(e){}
 try{icVideoEl.srcObject=null;}catch(e){}
 icVideoEl.classList.remove('off');
 const vc0=el('videoCard');if(vc0)vc0.classList.remove('video-off');
 icLocalMuted=false;
 icPlayOk=false;icPlayBlocked=false;icPlayError='';icPlayAttempts=0;
 icShowPlayBtn('');
 const qn0=el('icQualityNow');if(qn0)qn0.textContent='尚未建立会话';
 icUpdateButtons();
}
function icStop(){
 icUserStopped=true;
 if(icReconnect.timer){clearTimeout(icReconnect.timer);icReconnect.timer=null;}
 icReconnect.active=false;icUpdateReconnectUI();
 const sid=icSid;
 if(icDiag)icComputeAndRenderChain();
 if(sid){icSendDiag(true);icPost('intercom/action',{sid,action:'stop'}).catch(()=>{});}
 icCleanup();icSetState('已挂断','');el('icQuality').textContent='';el('icQualityNow').textContent='';icRenderDiag();icRenderChain();
}
async function icStart(mode,opts){
 opts=opts||{};
 if(icStarting)return;icStarting=true;
 const isAuto=!!opts.auto;
 if(!isAuto){
  icUserStopped=false;icClearReconnect();icReconnect.attempt=0;icForcedCodec=icPreferredCodec();
 }else{
  icClearReconnect();
 }
 const old=icSid;if(old){try{await icPost('intercom/action',{sid:old,action:'stop'});}catch(e){}}
 await icCleanup();
 icSetState(isAuto?('自动重连中（第 '+icReconnect.attempt+'/'+icReconnect.max+' 次）…'):'连接中…','warnc');
 el('icQuality').textContent='';el('icQualityNow').textContent='';
 icUpdateReconnectUI();
 let startP=null;
 try{
  if(mode!=='view'&&!window.isSecureContext)throw Error('需要 HTTPS 才能申请麦克风权限（Safari/浏览器安全要求）');
  if(typeof RTCPeerConnection==='undefined')throw Error('浏览器不支持 WebRTC');
  const clickAt=Date.now();
  icDiag=icDiagInit();
  icDiag.timings={clickAt:clickAt,startRequestedAt:clickAt};
  icDiag.codecPref=icForcedCodec||'';
  icDiagSentAt=0;icStatsBusy=false;icServerCandSeen=new Set();icCandQueue=[];icCandSending=false;icPendingLocalCands=[];
  icRemoteTracks=new Map();icRemoteStream=null;icVideoTrack=null;icAudioTrack=null;
  icPlayOk=false;icPlayBlocked=false;icPlayError='';icPlayAttempts=0;
  icLocalCameraOn=false;icLocalCamTrack=null;icLocalCamFacing='user';icLocalPreviewVisible=false;icVideoTransceiver=null;icSwappedMain=false;icCamBusy=false;icFlipBusy=false;icCamError='';icFlipError='';icResetPip();
  icPrevRedmi=null;icPrevBrowserStats=null;icPrevBrowserAt=0;icChain=[];icDiagnosis=[];
  icFreeze={count:0,totalMs:0,active:false,startAt:0,lastDecoded:-1,lastChangeAt:0,lastSampleAt:0};
  icIceRestartCount=0;icIceRestartInFlight=false;if(icIceRestartTimer){clearTimeout(icIceRestartTimer);icIceRestartTimer=null;}
  icLastAnswerSdp='';icAnswerSeq=0;icAwaitingAnswer=false;icBundlingOffer=true;icLocalMuted=false;icMuted=false;icVideoOn=true;
  icQualityMode='auto';icQualityTier=2;icQualityCap=4;icQualityLabel='标清';icQualityReason='init';icQualityPaused=false;icQualityTargetKbps=600;
  icShowPlayBtn('');
  try{icVideoEl.pause();}catch(e){}
  try{icVideoEl.srcObject=null;}catch(e){}
  const lwStart=el('localPreviewWrap');if(lwStart)lwStart.hidden=true;
  const lpStart=el('localPreview');if(lpStart){try{lpStart.pause();lpStart.srcObject=null;}catch(e){}lpStart.classList.remove('mirror');}
  icVideoEl.classList.remove('off');
  const vc1=el('videoCard');if(vc1){vc1.classList.remove('video-off','swapped');}
  icVideoEl.muted=false;icVideoEl.volume=1;
  icMode=mode;
  icUpdateMediaState();

  // VIEW 无本机权限申请，可立即并行请求红米创建会话；VIDEO/VOICE 先取得麦克风权限，拒绝时不发起真实会话
  if(mode==='view'){startP=icPost('intercom/start',{mode});startP.catch(()=>{});}
  if(mode==='video'||mode==='voice'){
   if(!navigator.mediaDevices||!navigator.mediaDevices.getUserMedia)throw Error('浏览器不支持麦克风采集');
   try{
    icLocal=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:true,noiseSuppression:true,autoGainControl:true},video:false});
   }catch(err){
    throw Error('麦克风不可用（需 HTTPS 且已授权）：'+(err.name||err.message||err));
   }
   icTimingMark('localMediaReadyAt');
   startP=icPost('intercom/start',{mode});startP.catch(()=>{});
  }
  icPc=new RTCPeerConnection({iceServers:[]});
  icTimingMark('pcCreatedAt');
  icPc.onicecandidate=e=>{
   if(!icDiag)return;
   if(!e.candidate){icDiag.localEnd=true;icRenderDiag();return;}
   const b=icCandBrief(e.candidate);
   icDiag.localTotal++;icDiag.localTypes[b.type]=(icDiag.localTypes[b.type]||0)+1;
   icTimingMark('firstLocalCandidateAt');
   if(icDiag.localCandidates.length<12)icDiag.localCandidates.push(b.proto+' '+b.addr+':'+b.port+' typ='+b.type+' mid='+b.sdpMid+' mLine='+b.sdpMLineIndex);
   const cj=e.candidate.toJSON();
   if(icSid&&!icBundlingOffer)icQueueLocalCandidate(icSid,cj);else icPendingLocalCands.push(cj);
   icRenderDiag();
  };
  icPc.onicecandidateerror=e=>{
   if(!icDiag)return;
   if(icDiag.candidateErrors.length<10)icDiag.candidateErrors.push((e.errorCode||'')+' '+(e.errorText||'')+' '+(e.url||'')+' '+(e.address||''));
   icRenderDiag();
  };
  icPc.onicegatheringstatechange=()=>{if(icDiag){icDiag.gatheringState=icPc.iceGatheringState;icRenderDiag();icComputeAndRenderChain();}};
  icPc.oniceconnectionstatechange=()=>{
   if(!icDiag||!icPc)return;
   icDiag.iceConnectionState=icPc.iceConnectionState;
   const s=icPc.iceConnectionState;
   if(s==='connected'||s==='completed'){
    icTimingMark('iceConnectedAt');
    if(icIceRestartTimer){clearTimeout(icIceRestartTimer);icIceRestartTimer=null;}
    icScheduleStableReset();
   }
   icRenderDiag();icComputeAndRenderChain();icUpdateReconnectUI();
   if(s==='disconnected'){
    if(!icUserStopped&&icSid&&!icIceRestartTimer){
     icIceRestartTimer=setTimeout(()=>{
      icIceRestartTimer=null;
      if(icPc&&icSid&&!icUserStopped&&(icPc.iceConnectionState==='disconnected'||icPc.iceConnectionState==='failed'))icIceRestart('disconnected');
     },1500);
    }
   }else if(s==='failed'){
    if(!icUserStopped)icSendDiag(true);
    if(!icUserStopped&&icSid){
     icIceRestart('failed').then(ok=>{
      if(ok&&icIceRestartCount<icIceRestartMax){
       // 等待本轮 ICE Restart 结果；若超时由服务端 reconnect_timeout 触发整体重连
       if(icIceRestartTimer)clearTimeout(icIceRestartTimer);
       icIceRestartTimer=setTimeout(()=>{icIceRestartTimer=null;if(icPc&&icSid&&icPc.iceConnectionState!=='connected'&&icPc.iceConnectionState!=='completed'&&!icUserStopped)icIceRestart('failed_retry');},2000);
      }else if(!ok&&!icUserStopped){
       const m=icMode;icScheduleAutoReconnect('ice_failed',m);
      }
     });
    }
   }
  };
  icPc.onsignalingstatechange=()=>{if(icDiag){icDiag.signalingState=icPc.signalingState;icRenderDiag();icComputeAndRenderChain();}};
  icPc.ontrack=icHandleTrack;
  icPc.onconnectionstatechange=()=>{
   if(icDiag){icDiag.connectionState=icPc.connectionState;icRenderDiag();}
   if(icPc&&icSid)icUpdateMediaStateLabel();
   icComputeAndRenderChain();icUpdateReconnectUI();
   if(icPc&&icPc.connectionState==='connected')icScheduleStableReset();
   if(icPc&&icPc.connectionState==='failed')icSendDiag(true);
  };
  if(mode==='video'||mode==='voice'){
   icLocal.getAudioTracks().forEach(t=>{t.enabled=true;icPc.addTrack(t,icLocal);});
  }
  if(mode==='view'){
   // VIEW 保持 P4.3 语义：仅接收红米画面与现场声音，不申请 iPhone 麦克风/摄像头
   const tr=icPc.addTransceiver('video',{direction:'recvonly'});
   icApplyCodecPreference(tr);
   icPc.addTransceiver('audio',{direction:'recvonly'});
  }else if(mode==='video'){
   // P6.2 VIDEO：预建立视频发送/接收能力；iPhone 摄像头默认关闭，用户点击后才绑定实际视频轨（replaceTrack，无需重新协商）
   const tr=icPc.addTransceiver('video',{direction:'sendrecv'});
   icVideoTransceiver=tr;
   icApplyCodecPreference(tr);
  }
  icTimingMark('transceiverAt');
  const offer=await icPc.createOffer();
  icTimingMark('offerCreatedAt');
  await icPc.setLocalDescription(offer);
  icTimingMark('localDescriptionSetAt');
  if(icDiag){icDiag.offerAt=Date.now();icDiag.signalingState=icPc.signalingState;icDiag.gatheringState=icPc.iceGatheringState;icDiag.iceConnectionState=icPc.iceConnectionState;icDiag.connectionState=icPc.connectionState;}
  icRenderDiag();icComputeAndRenderChain();
  const r=await startP;
  icTimingMark('startResponseAt');
  if(!r||!r.ok)throw Error((r&&(r.reason||r.error))||'开始会话失败');
  icSid=r.sid;
  // 早期候选随 Offer 一起发送（省去一次 HTTPS 往返）；之后产生的候选再批量发送
  const earlyCands=icPendingLocalCands.splice(0,16);
  icTimingMark('offerSendAt');
  icAwaitingAnswer=true;
  const sigP=icPost('intercom/signal',{sid:icSid,type:'offer',sdp:offer.sdp,candidates:earlyCands});
  icBundlingOffer=false;
  if(icPendingLocalCands.length){
   const late=icPendingLocalCands.splice(0);
   for(const c of late)icQueueLocalCandidate(icSid,c);
  }
  icUpdateButtons();
  icSetState('等待红米应答…','warnc');
  // 立即发起等待 Answer 的 long-poll；Offer 与 Poll 并行，不等待 Offer 响应往返
  icSchedulePoll(0);
  const sig=await sigP;
  if(!sig.ok)throw Error(sig.error||'发送Offer失败');
 }catch(e){
  const msg=(e&&e.name==='AbortError')?'请求超时':(e&&e.message?e.message:String(e));
  icSetState('连接失败：'+msg,'bad');
  if(!isAuto&&typeof toast==='function')toast('连接失败：'+msg,3000);
  if(icSid){try{await icPost('intercom/action',{sid:icSid,action:'stop'});}catch(_){}}
  else if(startP){
   startP.then(r=>{if(r&&r.ok&&r.sid)icPost('intercom/action',{sid:r.sid,action:'stop'}).catch(()=>{});}).catch(()=>{});
  }
  await icCleanup();
  if(isAuto)icScheduleAutoReconnect('start_failed',mode);
 }finally{icStarting=false;if(typeof icRenderChrome==='function')icRenderChrome();}
}
async function icPoll(){
 if(!icSid||icPollBusy)return;icPollBusy=true;
 const sid=icSid;const gen=icPollGen;let nextDelay=null;
 try{
  let pollUrl='/intercom/poll?sid='+encodeURIComponent(sid);
  if(icAwaitingAnswer)pollUrl+='&wait=1500&ansSeq='+encodeURIComponent(String(icAnswerSeq));
  const r=await icFetch(pollUrl,{headers:{'X-CPE-Action':'1'},cache:'no-store'},8000);
  if(!r.ok)throw Error('poll '+r.status);
  const d=await r.json();
  if(sid!==icSid)return;
  if(d.error==='STALE_SESSION'||d.error==='DISABLED'){
   const retry=(d.error==='STALE_SESSION'&&!icUserStopped&&icMode);
   const m=icMode;
   icSetState('会话已失效：'+d.error,'bad');if(icDiag)icSendDiag(true);await icCleanup();
   if(retry)icScheduleAutoReconnect('stale_session',m);
   return;
  }
  const active=['CONNECTING','VIEWING','VOICE_CALL','VIDEO_CALL','RECONNECTING','STOPPING'].includes(d.state);
  if(!active){
   if(icDiag)icSendDiag(true);
   const reason=d.error||d.lastStopReason||'ended';
   const modeToRetry=icMode;
   const isUserStop=icUserStopped||['user_hangup','local_hangup','shutdown'].includes(d.lastStopReason);
   if(d.state==='ERROR')icSetState('连接失败：'+(d.error||d.lastStopReason||''),'bad');
   else if(isUserStop)icSetState('已挂断','');
   else icSetState(d.label||'已结束','');
   try{
    const sx=await icFetch('/status',{headers:{'X-CPE-Action':'1'},cache:'no-store'},8000).then(x=>x.json());
    const li=(sx.intercom||{}).lastSessionStats;
    if(li)icShowStats(li,Object.assign({},d,{lastStopReason:d.lastStopReason||sx.intercom.lastStopReason}));
   }catch(e){}
   await icCleanup();icRenderDiag();icRenderChain();
   if(!isUserStop&&modeToRetry&&!icUserStopped){
    if(reason==='video_encode_stall'&&icVideoMode()&&icForcedCodec!=='vp8'){
     icH264Blocked=true;icForcedCodec='vp8';
     if(icDiag)icDiag.codecFallback='vp8_after_'+reason;
     icSetState('H264 编码异常，自动回退 VP8 软件编码…','warnc');
     icScheduleAutoReconnect('codec_fallback_vp8',modeToRetry,300);
     return;
    }
    if(['connect_timeout','reconnect_timeout','ice_failed','conn_failed','client_gone','video_encode_stall'].includes(reason)||String(reason).indexOf('start_failed')===0){
     icScheduleAutoReconnect(reason,modeToRetry);
    }
   }
   return;
  }
  if(d.qualityMode)icQualityMode=d.qualityMode;
  if(d.qualityCap!==undefined)icQualityCap=Number(d.qualityCap);
  if(d.qualityTier!==undefined)icQualityTier=Number(d.qualityTier);
  if(d.qualityLabel)icQualityLabel=d.qualityLabel;
  if(d.qualityReason!==undefined)icQualityReason=d.qualityReason;
  if(d.qualityPaused!==undefined)icQualityPaused=!!d.qualityPaused;
  if(d.qualityTargetKbps!==undefined)icQualityTargetKbps=Number(d.qualityTargetKbps);
  // P6.2：服务端 muted 表示红米麦克风（VIDEO/VOICE 固定开启）；iPhone 本机麦克风静音由本地 track.enabled 独立控制
  if(d.videoEnabled!==undefined)icVideoOn=!!d.videoEnabled;
  icUpdateButtons();
  if(icPc){
   if(d.answer&&d.answer!==icLastAnswerSdp){
    try{
     await icPc.setRemoteDescription({type:'answer',sdp:d.answer});
     icAnswerApplied=true;icLastAnswerSdp=d.answer;icAwaitingAnswer=false;icAnswerSeq=d.answerSeq!==undefined?Number(d.answerSeq):icAnswerSeq;
     icTimingMark('answerAppliedAt');
     if(icDiag){if(!icDiag.answerAt)icDiag.answerAt=Date.now();icDiag.answerError='';icDiag.signalingState=icPc.signalingState;}
    }catch(e){
     if(icDiag)icDiag.answerError=icSafeErr(e)+' sdpLen='+String(d.answer||'').length;
     throw e;
    }
   }
   if(icAnswerApplied&&d.candidates){
    for(const c of d.candidates){
     if(!c||!c.candidate)continue;
     const mid=(c.sdpMid!==undefined&&c.sdpMid!==null)?c.sdpMid:(c.mid!==undefined&&c.mid!==null?c.mid:'0');
     const mLine=(c.sdpMLineIndex!==undefined&&c.sdpMLineIndex!==null)?c.sdpMLineIndex:(c.mLineIndex!==undefined&&c.mLineIndex!==null?c.mLineIndex:0);
     const key=String(mid)+'|'+String(mLine)+'|'+c.candidate;
     if(icServerCandSeen.has(key))continue;
     if(icDiag){
      icDiag.serverCandidatesReceived++;
      const b=icCandBrief({candidate:c.candidate,sdpMid:mid,sdpMLineIndex:mLine});
      icDiag.serverTypes[b.type]=(icDiag.serverTypes[b.type]||0)+1;
      if(icDiag.serverCandidates.length<8)icDiag.serverCandidates.push(b.proto+' '+b.addr+':'+b.port+' typ='+b.type+' mid='+b.sdpMid+' mLine='+b.sdpMLineIndex);
     }
     try{
      await icPc.addIceCandidate({candidate:c.candidate,sdpMid:String(mid),sdpMLineIndex:Number(mLine)});
      icServerCandSeen.add(key);
      if(icDiag){icDiag.serverCandidatesAdded++;icTimingMark('firstServerCandidateAddedAt');}
     }catch(e){
      if(icDiag){
       icDiag.serverCandidatesFailed++;
       const b=icCandBrief({candidate:c.candidate,sdpMid:mid,sdpMLineIndex:mLine});
       if(icDiag.addErrors.length<10)icDiag.addErrors.push(icSafeErr(e)+' mid='+mid+' mLine='+mLine+' cand='+b.proto+' '+b.addr+':'+b.port+' typ='+b.type);
      }
     }
    }
    icRenderDiag();
   }
   if(d.state==='RECONNECTING'){icSetState('重连中…','warnc');icUpdateReconnectUI();}
   else if(icPc.connectionState==='connected')icUpdateMediaStateLabel();
   else if(d.state==='CONNECTING')icSetState('等待红米应答…','warnc');
   if(icDiag&&Date.now()-icDiag.lastStatsAt>1000){icDiag.lastStatsAt=Date.now();icCollectStats();}
  }
  if(d.stats)icShowStats(d.stats,d);
  else if(icDiag)icComputeAndRenderChain();
  if(icDiag)icSendDiag(false);
 }catch(e){
  if(sid!==icSid)return; // 旧会话轮询失败不覆盖新会话状态
  if(icDiag&&icDiag.pollErrors.length<5)icDiag.pollErrors.push(icSafeErr(e));
  if(!icPc||icPc.connectionState!=='connected')icSetState('连接中断，重试中…','warnc');
  nextDelay=1000;
 }finally{
  if(gen===icPollGen){
   icPollBusy=false;
   if(icSid)icSchedulePoll(nextDelay);
  }
 }
}

function icNetQuality(st){
 if(icPc&&icPc.iceConnectionState!=='connected'&&icPc.iceConnectionState!=='completed'){
  const s=icPc.iceConnectionState;
  if(s==='disconnected'||s==='failed')return {label:'网络异常/重连中',cls:'bad',reasons:[s]};
  return {label:'连接中',cls:'warnc',reasons:[]};
 }
 const avail=st&&st.availableOutgoingKbps;
 const loss=(st&&st.video&&st.video.remoteFractionLost);
 const rtt=st&&st.rttMs;
 let score=0,reasons=[];
 if(typeof avail==='number'&&avail>0){if(avail>=1200)score+=2;else if(avail>=600)score+=1;else{score-=2;reasons.push('带宽低');}}
 if(typeof loss==='number'&&loss>=0){if(loss>=0.08){score-=2;reasons.push('丢包高');}else if(loss>=0.03){score-=1;reasons.push('轻微丢包');}}
 if(typeof rtt==='number'&&rtt>=800){score-=1;reasons.push('RTT高');}
 if(score>=2)return {label:'网络良好',cls:'ok',reasons};
 if(score>=0)return {label:'网络一般',cls:'warnc',reasons};
 return {label:'网络较差',cls:'bad',reasons};
}
function icShowStats(st,d){
 if(!st)return;
 const v=st.video||{},a=st.audio||{},p=st.process||{};
 const nq=icNetQuality(st);
 el('icQuality').textContent=nq.label+(nq.reasons&&nq.reasons.length?('（'+nq.reasons.join('/')+'）'):'');
 el('icQuality').className='row-value '+(nq.cls==='warnc'?'warn':(nq.cls==='bad'?'bad':(nq.cls==='ok'?'ok':'')));
 if(icDiag&&d){icUpdateRedmi(st,d);}
 else if(icDiag){icUpdateRedmi(st,icDiag.sessionState||null);}
 icUpdateFreezeUI(icDiag);
 icUpdateQualityUI();
 const cd=st.candidateDiag||{};
 const rttVal=st.rttMs!==undefined?st.rttMs:st.remoteRttMs;
 const g=icDiag||{};
 const iv=(g.inbound&&g.inbound.video)||null,ia=(g.inbound&&g.inbound.audio)||null,oa=(g.outbound&&g.outbound.audio)||null;
 const tim=g.timings||{};
 const bd=g.browserDelta||{};
 const actualRes=(v.displayFrameWidth&&v.displayFrameHeight)?(v.displayFrameWidth+'x'+v.displayFrameHeight):((v.frameWidth&&v.frameHeight)?(v.frameWidth+'x'+v.frameHeight):'unavailable');
 const firstMs=(tim.firstRenderFromClickMs!==undefined?tim.firstRenderFromClickMs:(tim.firstRenderAt&&tim.clickAt?tim.firstRenderAt-tim.clickAt:null));
 let nowQ='';
 if(icSid){
  const qlabel=icQualityPaused?'已暂停':(icQualityLabel||VideoAdaptPolicyLabel(icQualityTier));
  nowQ='当前: '+qlabel+(icQualityPaused?'':('('+actualRes+'@'+icFmtU(v.framesPerSecond)+') · '+icFmtU(v.outKbps,'kbps')+' · '+(v.codec||'—')+'/'+(v.encoderImplementation||'unavailable')))+(icQualityMode==='manual'?(' · 手动上限'+icQualityCap):' · 自动')+(icQualityReason&&icQualityReason!=='init'?(' · '+icReasonText(icQualityReason)):'');
 }
 el('icQualityNow').textContent=nowQ;
 const frz=(g.freeze||{});
 const bannerEl=el('icNetBanner');
 if(bannerEl&&!icReconnect.active&&!(icPc&&icPc.iceConnectionState==='disconnected')){
  bannerEl.textContent='首帧 '+(firstMs!==null?Math.round(firstMs)+'ms':'等待中')+' · 冻结 '+((frz.count)||0)+' 次/'+Math.round((frz.totalMs)||0)+'ms · '+(nq.label||'网络—')+' · 本机'+(icLocalMuted?'静音':'声音开');
  bannerEl.className='detail-note '+(nq.cls==='bad'?'warn':'');
 }
 icUpdateDetailFields(st,d,nq);
 const lines=[
  '会话状态: '+((d&&(d.label||d.state))||st.state||'—')+((d&&d.error)?(' ('+d.error+')'):'')+'  首帧: '+(firstMs!==null?(firstMs+'ms'):'等待首帧'),
  '画质: tier='+(st.qualityTier!==undefined?st.qualityTier:st.videoTier)+' label='+(st.qualityLabel||'—')+' mode='+(st.qualityMode||'—')+' cap='+(st.qualityCap!==undefined?st.qualityCap:'—')+' paused='+(st.qualityPaused!==undefined?st.qualityPaused:'—')+' reason='+(st.qualityReason||'—')+' target='+(st.qualityTargetKbps!==undefined?(st.qualityTargetKbps+'kbps'):'—')+' temp='+(st.batteryTempC!==undefined&&st.batteryTempC>0?(st.batteryTempC+'C'):'unavailable')+' thermal='+(st.thermalStatus!==undefined&&st.thermalStatus>=0?st.thermalStatus:'unavailable'),
  'ICE状态: ice='+(st.iceState||'—')+' gather='+(st.iceGatheringState||'—')+' conn='+(st.connectionState||'—')+' pair='+(st.pairState||'—')+' pairCount='+(st.pairCount!==undefined?st.pairCount:'—')+' selected='+(st.selectedCandidatePairId||'—'),
  'ICE请求/响应: req S/R='+(st.requestsSent!==undefined?st.requestsSent:'—')+'/'+(st.requestsReceived!==undefined?st.requestsReceived:'—')+' resp S/R='+(st.responsesSent!==undefined?st.responsesSent:'—')+'/'+(st.responsesReceived!==undefined?st.responsesReceived:'—')+' consent='+(st.consentRequestsSent!==undefined?st.consentRequestsSent:'—'),
  '连接路径: '+(st.localCandidateType||'—')+' '+(st.localAddress||'')+':'+(st.localPort||'')+' → '+(st.remoteCandidateType||'—')+' '+(st.remoteAddress||'')+':'+(st.remotePort||'')+' ('+(st.protocol||'—')+')',
  '候选对流量: bytes S/R='+(st.pairBytesSent!==undefined?st.pairBytesSent:'—')+'/'+(st.pairBytesReceived!==undefined?st.pairBytesReceived:'—')+' dtls='+(st.dtlsState||'—')+' role='+(st.iceRole||'—'),
  '红米本地候选: raw/accepted/rejected='+(cd.localRaw!==undefined?cd.localRaw:'—')+'/'+(cd.localAccepted!==undefined?cd.localAccepted:'—')+'/'+(cd.localRejected!==undefined?cd.localRejected:'—')+(cd.rejectedSamples&&cd.rejectedSamples.length?(' 拒绝样本='+cd.rejectedSamples.join('; ')):''),
  '浏览器候选(红米侧): recv/queued/added/failed='+(cd.remoteReceived!==undefined?cd.remoteReceived:'—')+'/'+(cd.remoteQueued!==undefined?cd.remoteQueued:'—')+'/'+(cd.remoteAdded!==undefined?cd.remoteAdded:'—')+'/'+(cd.remoteFailed!==undefined?cd.remoteFailed:'—')+' pending='+(cd.remotePending!==undefined?cd.remotePending:'—')+(cd.remoteResults&&cd.remoteResults.length?(' 结果='+cd.remoteResults.slice(-4).map(x=>x.result+(x.error?('('+x.error+')'):'')+':'+x.candidate).join('; ')):''),
  'Transceiver: '+((st.transceivers||[]).map(t=>(t.mid||'?')+':'+String(t.kind||'').replace('MEDIA_TYPE_','')+':'+t.direction+'/'+t.currentDirection+' sender='+(t.senderKind||'-')+'/'+(t.senderEnabled!==undefined?t.senderEnabled:'-')+'/'+(t.senderState||'-')+' streams='+JSON.stringify(t.senderStreams||[])).join(' | ')||'—'),
  'SDP摘要: '+(function(){try{const sd=st.sdpDiag||{};const f=x=>x&&x.media?x.media.map(m=>m.kind+':'+m.direction+':msid='+(m.msid||'-')+':codec='+(m.primaryCodec||'-')+(m.primaryFmtp?('('+m.primaryFmtp+')'):'')).join(' | '):'-';return 'offer['+f(sd.offer)+'] answer['+f(sd.answer)+']';}catch(e){return '—';}})(),
  '红米视频采集: expected='+(v.expected!==undefined?v.expected:'—')+' cameraRunning='+(v.cameraRunning!==undefined?v.cameraRunning:'—')+' userVideoEnabled='+(v.userVideoEnabled!==undefined?v.userVideoEnabled:'—')+' firstFrame='+(v.cameraFirstFrame!==undefined?v.cameraFirstFrame:'—')+' captureFrames='+(v.captureFrames!==undefined?v.captureFrames:'unavailable')+' captureFps='+(v.captureFps!==undefined?v.captureFps:'unavailable')+' 采集='+(v.captureWidth||'?')+'x'+(v.captureHeight||'?')+' 最近帧='+(v.captureLastFrameAgeMs!==undefined?v.captureLastFrameAgeMs+'ms':'unavailable')+' track='+(v.trackEnabled!==undefined?v.trackEnabled:'—')+'/'+(v.trackState||'—'),
  '红米视频编码: outRtp='+(v.outRtpAvailable!==undefined?v.outRtpAvailable:'—')+' codec='+(v.codec||'—')+' encoder='+(v.encoderImplementation||'unavailable')+' framesEncoded='+(v.framesEncoded!==undefined?v.framesEncoded:'unavailable')+' framesSent='+(v.framesSent!==undefined?v.framesSent:'unavailable')+' keyFramesEncoded='+(v.keyFramesEncoded!==undefined?v.keyFramesEncoded:'unavailable')+' fps='+(v.framesPerSecond!==undefined?v.framesPerSecond:'unavailable')+' 编码分辨率='+(v.displayFrameWidth||v.frameWidth||'?')+'x'+(v.displayFrameHeight||v.frameHeight||'?')+' raw='+(v.frameWidth||'?')+'x'+(v.frameHeight||'?')+' rot='+(v.frameRotation!==undefined?v.frameRotation:'—')+' scale='+(v.scaleMode||'—')+' '+JSON.stringify(v.scaleSource||'')+'→'+JSON.stringify(v.scaleCrop||'')+' qualityLimitationReason='+(v.qualityLimitationReason||'unavailable')+' avgEncodeMs='+(v.avgEncodeMs!==undefined?v.avgEncodeMs:'unavailable')+' unavailable='+JSON.stringify(v.outUnavailable||[]),
  '红米视频自适应: tier='+(st.videoTier!==undefined?st.videoTier:'—')+' targetKbps='+(st.qualityTargetKbps!==undefined?st.qualityTargetKbps:'—')+' pausedByTier='+(v.pausedByTier!==undefined?v.pausedByTier:'—')+' encodedFpsDelta='+icFmtU(v.encodedFpsDelta)+' sentFpsDelta='+icFmtU(v.sentFpsDelta),
  '红米首帧时间线: '+(st.timings?JSON.stringify(st.timings):'unavailable'),
  '红米音频: expected='+(a.expected!==undefined?a.expected:'—')+' recordStarted='+(a.audioRecordStarted!==undefined?a.audioRecordStarted:'—')+' playoutStarted='+(a.audioPlayoutStarted!==undefined?a.audioPlayoutStarted:'—')+' speakerMutedForView='+(a.speakerMutedForView!==undefined?a.speakerMutedForView:'n/a')+' track='+(a.trackEnabled!==undefined?a.trackEnabled:'—')+'/'+(a.trackState||'—'),
  '红米音频发送: codec='+(a.codec||'—')+' encoder='+(a.encoderImplementation||'unavailable')+' 发送='+(a.outKbps!==undefined?(a.outKbps+' kbps'):'unavailable')+' outPackets='+(a.outPackets!==undefined?a.outPackets:'unavailable')+' audioLevel='+(a.outAudioLevel!==undefined?a.outAudioLevel:'unavailable')+' energy='+(a.outAudioEnergy!==undefined?a.outAudioEnergy:'unavailable')+' fmtp='+(a.codecFmtp||'—')+(a.recordError?(' recordError='+a.recordError):''),
  '红米音频接收: codec='+(a.codecIn||'—')+' inKbps='+(a.inKbps!==undefined?(a.inKbps+' kbps'):'unavailable')+' inPackets='+(a.inPackets!==undefined?a.inPackets:'unavailable')+' audioLevel='+(a.inAudioLevel!==undefined?a.inAudioLevel:'unavailable')+' energy='+(a.inAudioEnergy!==undefined?a.inAudioEnergy:'unavailable')+' jitter='+(a.jitterMs!==undefined?(a.jitterMs+' ms'):'unavailable')+' jitterBuffer='+(a.jitterBufferMs!==undefined?(a.jitterBufferMs+' ms'):'unavailable')+' 丢包='+(a.packetsLost!==undefined?a.packetsLost:'unavailable')+' 远端丢包='+(a.remoteFractionLost!==undefined?a.remoteFractionLost:'unavailable'),
  '语音链路: 红米发送='+(a.outKbps!==undefined?(a.outKbps+'kbps'):'unavailable')+' outPkts='+(a.outPackets!==undefined?a.outPackets:'unavailable')+' 麦克风电平='+(a.captureLevel!==undefined?a.captureLevel:'unavailable')+'('+(a.captureLevelDb!==undefined?(a.captureLevelDb+'dBFS'):'unavailable')+') 能量='+(a.captureEnergy!==undefined?a.captureEnergy:'unavailable')+' 采样='+(a.captureSamples!==undefined?a.captureSamples:'unavailable')+' | 浏览器接收='+((ia&&ia.available&&ia.bytesReceived>0)?((g.browserDelta&&g.browserDelta.audioRecvKbps!==undefined?g.browserDelta.audioRecvKbps:'?')+'kbps bytes='+ia.bytesReceived+' audioLevel='+icFmtU(ia.audioLevel)+' energy='+icFmtU(ia.totalAudioEnergy)+' loss='+icFmtU(ia.packetsLost)+' jitterBuf='+icFmtU(ia.jitterBufferMs,'ms')):'unavailable')+' | 本机播放='+(icLocalMuted?'本地静音':'声音开启')+' 红米播放='+(a.playoutAllowed===true?'开启（仅当前VIDEO/VOICE通话）':'禁用（VIEW）'),
  '浏览器接收视频: '+JSON.stringify(iv||null),
  '浏览器接收音频: '+JSON.stringify(ia||null),
  '浏览器发送音频: '+JSON.stringify(oa||null),
  '本地播放: localMuted='+icLocalMuted+' elementMuted='+icVideoEl.muted+' playOk='+icPlayOk+' playBlocked='+icPlayBlocked+' playError='+(icPlayError||'—'),
  '本地摄像头: on='+icLocalCameraOn+' facing='+icLocalCamFacing+' trackState='+(icLocalCamTrack?icLocalCamTrack.readyState:'none')+' micMuted='+icMuted+' pausedLocalCamera='+icLocalMuted+' err='+(icCamError||icFlipError||'—'),
  '本地预览/交换: visible='+icLocalPreviewVisible+' swapped='+icSwappedMain+' pipX='+(icPip.x!==null?Math.round(icPip.x):'default')+' pipY='+(icPip.y!==null?Math.round(icPip.y):'default'),
  '浏览器首帧时间线: '+JSON.stringify(tim),
  '冻结/重连: '+JSON.stringify(g.freeze||{})+' iceRestart='+(g.iceRestartCount||0)+' reconnect='+(g.reconnectAttempts||0)+' codecPref='+(g.codecPref||'default')+' fallback='+(g.codecFallback||'-'),
  '浏览器增量: '+JSON.stringify(bd)+' 红米增量: '+JSON.stringify(g.redmiDelta||{}),
  'RTT(候选对): '+(rttVal!==undefined?(rttVal+' ms'):'—')+'（非端到端语音延迟）',
  '可用发送带宽: '+(st.availableOutgoingKbps!==undefined?(st.availableOutgoingKbps+' kbps'):'—'),
  '候选对明细: '+((st.pairs||[]).map(x=>(x.selected?'*':'')+x.state+' req='+x.requestsSent+'/'+x.requestsReceived+' resp='+x.responsesSent+'/'+x.responsesReceived+' '+(x.local||'')+'->'+(x.remote||'')).join(' | ')||'—'),
  '媒体进程: pid='+(p.pid||'—')+' RSS='+(p.rssMb||'—')+' MB cpuTicks='+(p.cpuTicks||'—'),
  '时长: '+Math.round(((d&&d.elapsedMs)||0)/1000)+' s'
 ];
 el('icStats').textContent=lines.join('\n');
 icRenderDiag();icComputeAndRenderChain();
}
function VideoAdaptPolicyLabel(t){return ({0:'极弱网',1:'流畅',2:'标清',3:'清晰',4:'高清',5:'暂停'})[t]||String(t);}
/** 将已有媒体统计映射到“连接详情”二级页面的摘要字段；默认家庭页不展示调试信息。 */
function icUpdateDetailFields(st,d,nq){
 try{
  const g=icDiag||{};
  const v=st.video||{},iv=(g.inbound&&g.inbound.video)||null,ia=(g.inbound&&g.inbound.audio)||null;
  const tim=g.timings||{},bd=g.browserDelta||{},rd=g.redmiDelta||{};
  const set=(id,val)=>{const e=el(id);if(e)e.textContent=(val===undefined||val===null||val==='')?'—':String(val);};
  set('fdQuality',nq?nq.label+(nq.reasons&&nq.reasons.length?'（'+nq.reasons.join('/')+'）':''):'—');
  const rtt=(st.rttMs!==undefined&&st.rttMs!==null)?st.rttMs:((st.remoteRttMs!==undefined&&st.remoteRttMs!==null)?st.remoteRttMs:(g.pair&&g.pair.rttMs));
  set('fdRtt',(typeof rtt==='number'&&isFinite(rtt))?Math.round(rtt)+' ms':'—');
  const kbps=(rd.videoOutKbps!==undefined?rd.videoOutKbps:(bd.videoRecvKbps!==undefined?bd.videoRecvKbps:(v.outKbps!==undefined?v.outKbps:null)));
  set('fdBitrate',(typeof kbps==='number'&&isFinite(kbps))?(kbps>=1000?(kbps/1000).toFixed(2)+' Mbps':Math.round(kbps)+' kbps'):'—');
  const fps=(v.framesPerSecond!==undefined&&v.framesPerSecond!==null)?v.framesPerSecond:(bd.videoDecodedFps!==undefined?bd.videoDecodedFps:(iv&&iv.framesPerSecond));
  set('fdFps',(typeof fps==='number'&&isFinite(fps))?(Math.round(fps*10)/10+' fps'):'—');
  const rw=v.displayFrameWidth||v.frameWidth||(iv&&iv.frameWidth),rh=v.displayFrameHeight||v.frameHeight||(iv&&iv.frameHeight);
  set('fdRes',(rw&&rh)?(rw+' × '+rh):'—');
  const firstMs=(tim.firstRenderFromClickMs!==undefined?tim.firstRenderFromClickMs:(tim.firstRenderAt&&tim.clickAt?tim.firstRenderAt-tim.clickAt:null));
  set('fdFirst',(typeof firstMs==='number'&&isFinite(firstMs))?Math.round(firstMs)+' ms':'—');
  let loss=(v.remoteFractionLost!==undefined?v.remoteFractionLost:null);
  if(loss===null&&ia&&typeof ia.packetsLost==='number'&&typeof ia.packetsReceived==='number'){
   const total=ia.packetsLost+ia.packetsReceived;loss=total>0?ia.packetsLost/total:null;
  }
  if(loss===null&&iv&&typeof iv.packetsLost==='number'&&typeof iv.packetsReceived==='number'){
   const total=iv.packetsLost+iv.packetsReceived;loss=total>0?iv.packetsLost/total:null;
  }
  if(loss!==null&&typeof loss==='number'&&isFinite(loss)){const pct=loss<=1?loss*100:loss;set('fdLoss',pct.toFixed(1)+'%');}else set('fdLoss','—');
  const codec=(v.codec||(iv&&iv.codec)||(ia&&ia.codec)||'').toString().replace(/^video\//i,'').replace(/^audio\//i,'');
  set('fdCodec',codec||'—');
 }catch(e){}
}
function icLeaveFamily(){if(icSid||icPc||icLocal){icStop();}}
async function icToggleMute(){
 if(!icSid||icMode==='view'||!icLocal)return;
 // P6.2：仅控制 iPhone 自身麦克风发送；不静音红米麦克风、不影响红米现场声音接收与本地播放
 const target=!icMuted;
 icLocal.getAudioTracks().forEach(t=>{t.enabled=!target;});
 icMuted=target;
 icUpdateButtons();icUpdateMediaState();icRenderDiag();icComputeAndRenderChain();
}
async function icToggleVideo(){
 if(!icSid||icMode==='voice')return;
 const target=!icVideoOn;
 const r=await icPost('intercom/action',{sid:icSid,action:target?'video_on':'video_off'});
 if(r.ok){
  icVideoOn=target;
  icVideoEl.classList.toggle('off',!target);
  const vc=el('videoCard');if(vc)vc.classList.toggle('video-off',!target);
  icUpdateButtons();
  icComputeAndRenderChain();
  icKickPoll(0);
 }
}
function icFullscreen(){
 const card=el('videoCard')||icVideoEl;
 if(card.requestFullscreen)card.requestFullscreen().catch(()=>{});
 else if(icVideoEl.webkitEnterFullscreen)icVideoEl.webkitEnterFullscreen();
 else if(icVideoEl.webkitRequestFullscreen)icVideoEl.webkitRequestFullscreen();
}
function icBeforeUnload(){
 if(!icSid)return;
 try{
  const sid=icSid;
  fetch('/intercom/action',{method:'POST',keepalive:true,headers:{'X-CPE-Action':'1','Content-Type':'application/json'},body:JSON.stringify({sid,action:'stop'})});
 }catch(e){}
}
window.addEventListener('pagehide',()=>{icBeforeUnload();try{icCleanup();}catch(e){}});
window.addEventListener('beforeunload',icBeforeUnload);
document.addEventListener('visibilitychange',()=>{if(document.hidden&&icSid){try{icStop();}catch(e){}}});
try{icInitPip();}catch(e){}
