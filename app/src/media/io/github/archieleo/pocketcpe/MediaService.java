package io.github.archieleo.pocketcpe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.security.SecureRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * P4 家庭对讲前台服务（独立 :media 进程）。
 * 无会话时只保留前台通知，不初始化 WebRTC、不打开摄像头/麦克风；
 * 会话结束/超时/浏览器失联/本机挂断后释放全部媒体硬件。
 */
public class MediaService extends Service implements WebRtcSession.Callback {
 static final String TAG="PocketCPE-Media";
 static final String NOTIF_CH="intercom";
 static final int NOTIF_ID=21;
 static final String ACTION_STATE="io.github.archieleo.pocketcpe.MEDIA_STATE";
 static volatile MediaService INSTANCE;

 final Handler main=new Handler(Looper.getMainLooper());
 MediaPolicy policy=new MediaPolicy();
 WebRtcSession session;
 boolean foreground;
 String lastStopReason="";
 long lastStatsRequestMs;
 boolean tickerRunning;
 String lastBrowserDiag="{}";
 long lastBrowserDiagLogMs;
 String lastSessionStats="{}";
 String lastSessionMode="";
 long lastSessionEndedAt;
 final SecureRandom rng=new SecureRandom();

 final Runnable ticker=new Runnable(){
  public void run(){
   if(!policy.isActive()){tickerRunning=false;return;}
   long now=System.currentTimeMillis();
   String reason=policy.checkTimeout(now);
   if(reason!=null){
    CoreClient.log(MediaService.this,"media timeout "+reason);
    stopSession(reason,true);
    return;
   }
   long mono=SystemClock.elapsedRealtime();
   // 建立/首帧阶段提高统计刷新频率（仅内存查询，不开启采集）：精确测首帧并尽快发现编码停滞
   long interval=1500L;
   if(policy.state()==MediaPolicy.State.CONNECTING)interval=300L;
   else if(session!=null&&!session.hasFirstFrameSent())interval=300L;
   if(session!=null&&mono-lastStatsRequestMs>=interval){
    lastStatsRequestMs=mono;
    session.requestStats(()->{postState();});
   }
   main.postDelayed(this,1000L);
  }
 };

 void startTicker(){
  if(tickerRunning)return;
  tickerRunning=true;
  main.removeCallbacks(ticker);
  main.post(ticker);
 }

 void stopTicker(){
  tickerRunning=false;
  main.removeCallbacks(ticker);
 }

 @Override public void onCreate(){
  super.onCreate();
  INSTANCE=this;
  policy.enable(System.currentTimeMillis());
  NotificationManager nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel(NOTIF_CH,"家庭对讲",NotificationManager.IMPORTANCE_LOW));
  ensureForeground();
  updateNotification();
  postState();
 }

 @Override public int onStartCommand(Intent i,int flags,int id){
  String act=i==null?"":(i.getAction()==null?"":i.getAction());
  if("shutdown".equals(act)){
   main.post(this::shutdownService);
   return START_NOT_STICKY;
  }
  if("hangup".equals(act)){
   main.post(()->stopSession("local_hangup",false));
   return START_NOT_STICKY;
  }
  // prepare：本机可见界面发起，初始化前台服务，不自动采集
  if(!policy.isEnabled())policy.enable(System.currentTimeMillis());
  ensureForeground();
  updateNotification();
  postState();
  return START_NOT_STICKY;
 }

 @Override public void onDestroy(){
  stopTicker();
  if(session!=null){try{session.stop();}catch(Throwable ignored){}session=null;}
  policy.disable(System.currentTimeMillis());
  postState();
  if(foreground){try{stopForeground(true);}catch(Throwable ignored){}foreground=false;}
  if(INSTANCE==this)INSTANCE=null;
  super.onDestroy();
 }

 @Override public IBinder onBind(Intent i){return null;}

 void ensureForeground(){
  if(foreground)return;
  Notification n=buildNotification();
  try{
   if(Build.VERSION.SDK_INT>=29){
    startForeground(NOTIF_ID,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA|ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
   }else{
    startForeground(NOTIF_ID,n);
   }
   foreground=true;
  }catch(Throwable t){
   CoreClient.log(this,"media foreground_type_failed "+t.getClass().getSimpleName());
   try{startForeground(NOTIF_ID,n);foreground=true;}catch(Throwable t2){CoreClient.log(this,"media foreground_failed "+t2.getClass().getSimpleName());}
  }
 }

 Notification buildNotification(){
  Intent open=new Intent(this,Start.class);
  int pf=PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=23?PendingIntent.FLAG_IMMUTABLE:0);
  PendingIntent content=PendingIntent.getActivity(this,0,open,pf);
  Notification.Builder b=new Notification.Builder(this,NOTIF_CH)
   .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
   .setContentTitle("PocketCPE 家庭对讲")
   .setOngoing(true)
   .setContentIntent(content);
  if(policy.inSession()||policy.state()==MediaPolicy.State.CONNECTING||policy.state()==MediaPolicy.State.STOPPING){
   String label=stateLabel(policy.state(),policy.mode());
   b.setContentText(label+" · 本机可在此挂断");
   Intent hang=new Intent(this,MediaService.class).setAction("hangup");
   PendingIntent hp=PendingIntent.getService(this,1,hang,pf);
   b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"挂断",hp).build());
  }else if(policy.state()==MediaPolicy.State.ERROR){
   b.setContentText("上次会话异常："+(policy.error()==null?"error":policy.error()));
  }else{
   b.setContentText("待机中 · 本机已授权，等待远程连接");
  }
  return b.build();
 }

 void updateNotification(){
  if(!foreground)return;
  try{getSystemService(NotificationManager.class).notify(NOTIF_ID,buildNotification());}catch(Throwable ignored){}
 }

 static String stateLabel(MediaPolicy.State s,MediaPolicy.Mode m){
  switch(s){
   case CONNECTING:return "连接中";
   case VIEWING:return "实时查看中";
   case VOICE_CALL:return "语音通话中";
   case VIDEO_CALL:return "视频对讲中";
   case RECONNECTING:return "重连中";
   case STOPPING:return "挂断中";
   case ERROR:return "连接失败";
   case IDLE:return "待机中";
   default:return "未启用";
  }
 }

 void shutdownService(){
  stopSession("shutdown",false);
  policy.disable(System.currentTimeMillis());
  postState();
  stopForeground(true);
  foreground=false;
  stopSelf();
 }

 /** 由 MediaProvider 在主线程执行命令，返回 JSON 字符串。 */
 static Bundle runCommand(Context ctx,String cmd,Bundle extras){
  Bundle out=new Bundle();
  MediaService s=INSTANCE;
  if(s==null){
   try{
    JSONObject o=new JSONObject();
    if("state".equals(cmd)){
     o.put("ok",true);
     o.put("state","DISABLED");
     o.put("mode",JSONObject.NULL);
     o.put("updatedAt",System.currentTimeMillis());
    }else{
     o.put("ok",false);
     o.put("error","SERVICE_NOT_RUNNING");
     o.put("reason","需在本机打开 PocketCPE 界面并开启家庭对讲");
     o.put("state","DISABLED");
    }
    out.putString("json",o.toString());
   }catch(Throwable ignored){out.putString("json","{\"ok\":false,\"error\":\"SERVICE_NOT_RUNNING\"}");}
   return out;
  }
  final String c=cmd==null?"":cmd;
  final Bundle e=extras==null?new Bundle():extras;
  FutureTask<Bundle> task=new FutureTask<>(new Callable<Bundle>(){
   public Bundle call(){return s.handleCommand(c,e);}
  });
  s.main.post(task);
  try{
   return task.get(3000L,TimeUnit.MILLISECONDS);
  }catch(Throwable t){
   out.putString("json","{\"ok\":false,\"error\":\"TIMEOUT\"}");
   return out;
  }
 }

 Bundle handleCommand(String cmd,Bundle extras){
  Bundle out=new Bundle();
  try{
   String json;
   if("state".equals(cmd)||"status".equals(cmd)){
    json=stateJson();
   }else if("poll".equals(cmd)){
    json=pollJson(extras==null?null:extras.getString("sid"));
   }else if("start".equals(cmd)){
    json=cmdStart(extras==null?"":extras.getString("mode","view"));
   }else if("offer".equals(cmd)){
    json=cmdOffer(extras);
   }else if("candidate".equals(cmd)){
    json=cmdCandidate(extras);
   }else if("browserdiag".equals(cmd)){
    json=cmdBrowserDiag(extras);
   }else if("action".equals(cmd)){
    json=cmdAction(extras);
   }else if("surface".equals(cmd)){
    json=cmdRemoteSurface(extras);
   }else if("surface_clear".equals(cmd)){
    if(session!=null)session.clearRemoteSurface();
    json=okState();
   }else if("stop_all".equals(cmd)){
    stopSession("local_hangup",false);
    json=pollJson(null);
   }else{
    json=err("UNKNOWN_COMMAND");
   }
   out.putString("json",json);
  }catch(Throwable t){
   Log.e(TAG,"cmd error "+cmd,t);
   CoreClient.log(this,"media cmd_error "+cmd+" "+t.getClass().getSimpleName());
   out.putString("json",err("INTERNAL"));
  }
  return out;
 }

 private String err(String code){return err(code,null);}
 private String err(String code,String reason){
  try{
   JSONObject o=new JSONObject();
   o.put("ok",false);o.put("error",code);
   if(reason!=null)o.put("reason",reason);
   o.put("state",policy.state().name());
   return o.toString();
  }catch(Throwable t){return "{\"ok\":false,\"error\":\""+code+"\"}";}
 }

 private boolean coreEnabled(){
  try{
   Bundle b=getContentResolver().call(CoreProvider.URI,"getState",null,null);
   if(b==null)return false;
   JSONObject st=new JSONObject(b.getString("json","{}"));
   return st.optBoolean("intercomEnabled",false);
  }catch(Throwable t){return false;}
 }

 private String cmdStart(String modeStr){
  if(!coreEnabled())return err("DISABLED","需在本机开启家庭对讲");
  MediaPolicy.Mode mode;
  if("view".equals(modeStr))mode=MediaPolicy.Mode.VIEW;
  else if("voice".equals(modeStr))mode=MediaPolicy.Mode.VOICE;
  else if("video".equals(modeStr))mode=MediaPolicy.Mode.VIDEO;
  else return err("BAD_MODE");
  long now=System.currentTimeMillis();
  if(policy.state()==MediaPolicy.State.ERROR)policy.clearError(now);
  lastBrowserDiag="{}";
  byte[] rnd=new byte[16];rng.nextBytes(rnd);
  StringBuilder sid=new StringBuilder();
  for(byte x:rnd)sid.append(String.format("%02x",x&0xff));
  if(!policy.start(mode,sid.toString(),now)){
   return err("BUSY","当前会话状态："+policy.state().name());
  }
  lastStopReason="";
  session=new WebRtcSession(this,mode,this);
  session.start();
  startTicker();
  updateNotification();
  postState();
  CoreClient.log(this,"media session start mode="+mode+" sid="+sid.substring(0,6)+"…");
  try{
   JSONObject o=new JSONObject();
   o.put("ok",true);o.put("sid",sid.toString());o.put("mode",mode.name());
   o.put("state",policy.state().name());
   o.put("iceServers",new JSONArray());
   return o.toString();
  }catch(Throwable t){return err("INTERNAL");}
 }

 private boolean owns(String sid){
  return policy.owns(sid)&&session!=null;
 }

 private String cmdOffer(Bundle extras){
  String sid=extras==null?null:extras.getString("sid");
  String sdp=extras==null?null:extras.getString("sdp");
  if(!owns(sid))return err("STALE_SESSION");
  if(sdp==null||sdp.length()<10||sdp.length()>65536)return err("BAD_SDP");
  policy.touchClient(System.currentTimeMillis());
  session.handleOffer(sdp);
  try{return new JSONObject().put("ok",true).toString();}catch(Throwable t){return err("INTERNAL");}
 }

 private String cmdCandidate(Bundle extras){
  String sid=extras==null?null:extras.getString("sid");
  if(!owns(sid))return err("STALE_SESSION");
  String mid=extras.getString("mid","0");
  int idx=extras.getInt("mLineIndex",0);
  String cand=extras.getString("candidate");
  if(cand==null||cand.length()>1024)return err("BAD_CANDIDATE");
  policy.touchClient(System.currentTimeMillis());
  session.addRemoteCandidate(mid,idx,cand);
  try{return new JSONObject().put("ok",true).toString();}catch(Throwable t){return err("INTERNAL");}
 }

 private String cmdBrowserDiag(Bundle extras){
  String json=extras==null?null:extras.getString("json");
  if(json==null)json="{}";
  if(json.length()>32000)json=json.substring(0,32000);
  // 仅保存可解析的 JSON，避免半截报文破坏 /status
  try{new JSONObject(json);lastBrowserDiag=json;}catch(Throwable ignored){}
  if(session!=null){
   try{session.updateBrowserMetrics(new JSONObject(lastBrowserDiag));}catch(Throwable ignored){}
  }
  if(!policy.isActive())new Thread(()->postState(),"diag-post").start();
  long now=SystemClock.elapsedRealtime();
  if(now-lastBrowserDiagLogMs>=1000L){
   lastBrowserDiagLogMs=now;
   try{
    JSONObject d=new JSONObject(lastBrowserDiag);
    JSONObject pair=d.optJSONObject("pair");
    JSONObject play=d.optJSONObject("playback");
    String path=pair==null?"-":(pair.optString("local","-")+"->"+pair.optString("remote","-"));
    String req=pair==null?"-":(pair.optLong("requestsSent")+"/"+pair.optLong("requestsReceived"));
    String resp=pair==null?"-":(pair.optLong("responsesSent")+"/"+pair.optLong("responsesReceived"));
    JSONArray chain=d.optJSONArray("stages");
    StringBuilder st=new StringBuilder();
    if(chain!=null){
     for(int i=0;i<chain.length();i++){
      JSONObject c=chain.optJSONObject(i);if(c==null)continue;
      if(i>0)st.append(",");
      st.append(c.optString("id","?")).append("=").append(c.optString("status","?"));
     }
    }
    JSONObject tim=d.optJSONObject("timings");
    JSONObject fr=d.optJSONObject("freeze");
    Object firstMs=tim==null?JSONObject.NULL:tim.opt("firstRenderFromClickMs");
    String freezeStr=fr==null?"-":(fr.optInt("count",0)+"/"+fr.optLong("totalMs",0)+"ms"+(fr.optBoolean("active",false)?("+active"+fr.optLong("currentMs",0)+"ms"):""));
    CoreClient.log(this,"browser_diag mode="+d.optString("mode","-")+" gather="+d.optString("gathering","-")+" ice="+d.optString("ice","-")+" conn="+d.optString("conn","-")
     +" local="+d.optInt("localTotal",0)+" types="+d.optJSONObject("localTypes")+" serverCand="+d.optInt("serverReceived",0)+"/"+d.optInt("serverAdded",0)+"/"+d.optInt("serverFailed",0)
     +" pair="+(pair==null?"-":pair.optString("state","-"))+" sel="+d.optString("selectedCandidatePairId","-")+" path="+path+" req="+req+" resp="+resp
     +" play="+(play==null?"-":(play.optString("hasSrc","?")+"/"+play.optInt("videoWidth",0)+"x"+play.optInt("videoHeight",0)+"/paused="+play.optBoolean("paused",false)+"/muted="+play.optBoolean("muted",true)+"/ct="+play.optDouble("currentTime",0)+"/err="+play.optString("playError","")) )
     +" firstMs="+firstMs+" freeze="+freezeStr+" iceRestart="+d.optInt("iceRestartCount",0)+" reconnect="+d.optInt("reconnectAttempts",0)
     +" codecPref="+d.optString("codecPref","default")+" codecFallback="+d.optString("codecFallback","-")
     +" q="+d.optString("qualityMode","-")+"/"+d.optInt("qualityTier",-1)+"/"+d.optString("qualityReason","-")
     +" stages=["+st+"] diag="+d.optString("diagnosis","-")+" addErr="+d.optJSONArray("addErrors"));
   }catch(Throwable ignored){}
  }
  return "{\"ok\":true}";
 }

 private String cmdAction(Bundle extras){
  String sid=extras==null?null:extras.getString("sid");
  String act=extras==null?"":extras.getString("action","");
  if("stop".equals(act)){
   if(sid==null||policy.sid()==null||!sid.equals(policy.sid())){
    if(policy.isActive())return err("STALE_SESSION");
    return okState();
   }
   stopSession("user_hangup",false);
   return okState();
  }
  if(!owns(sid))return err("STALE_SESSION");
  long now=System.currentTimeMillis();
  policy.touchClient(now);
  switch(act){
   case "mute":
    if(!policy.allowsLocalMicToggle())return err("MIC_FIXED_ON");
    policy.setMuted(true);if(session!=null)session.setMuted(true);break;
   case "unmute":
    if(!policy.allowsLocalMicToggle())return err("MIC_FIXED_ON");
    policy.setMuted(false);if(session!=null)session.setMuted(false);break;
   case "peer_camera_on":
    if(!policy.setPeerCameraEnabled(true))return err("VIDEO_UNSUPPORTED");
    if(session!=null)session.setPeerCameraEnabled(true);
    break;
   case "peer_camera_off":
    if(!policy.setPeerCameraEnabled(false))return err("VIDEO_UNSUPPORTED");
    if(session!=null)session.setPeerCameraEnabled(false);
    break;
   case "video_on":
    if(!policy.allowsVideo())return err("VIDEO_UNSUPPORTED");
    if(policy.setVideoEnabled(true)&&session!=null)session.setVideoEnabled(true);
    break;
   case "video_off":
    if(!policy.allowsVideo())return err("VIDEO_UNSUPPORTED");
    if(!policy.setVideoEnabled(false))return err("VIDEO_FIXED_ON");
    if(session!=null)session.setVideoEnabled(false);
    break;
   case "stats":
    if(session!=null)session.requestStats(()->postState());
    break;
   case "quality_auto":
    if(!policy.allowsVideo())return err("VIDEO_UNSUPPORTED");
    if(session!=null)session.setQualityMode("auto",0);
    break;
   case "quality_0": case "quality_1": case "quality_2": case "quality_3": case "quality_4": {
    if(!policy.allowsVideo())return err("VIDEO_UNSUPPORTED");
    int q=act.charAt(act.length()-1)-'0';
    if(q<VideoAdaptPolicy.MANUAL_MIN||q>VideoAdaptPolicy.AUTO_MAX)return err("BAD_QUALITY");
    if(session!=null)session.setQualityMode("manual",q);
    break;
   }
   case "quality_fixed_0": case "quality_fixed_1": case "quality_fixed_2": case "quality_fixed_3": case "quality_fixed_4": {
    if(!policy.allowsVideo())return err("VIDEO_UNSUPPORTED");
    int q=act.charAt(act.length()-1)-'0';
    if(q<0||q>VideoAdaptPolicy.AUTO_MAX)return err("BAD_QUALITY");
    if(session!=null)session.setQualityMode("fixed",q);
    break;
   }
   default:
    return err("BAD_ACTION");
  }
  updateNotification();
  postState();
  return okState();
 }

 private String cmdRemoteSurface(Bundle extras){
  if(policy.mode()!=MediaPolicy.Mode.VIDEO||session==null)return err("VIDEO_UNSUPPORTED");
  try{
   extras.setClassLoader(android.view.Surface.class.getClassLoader());
   android.view.Surface s=extras.getParcelable("surface");
   if(s==null||!s.isValid())return err("BAD_SURFACE");
   session.setRemoteSurface(s);
   return new JSONObject().put("ok",true).put("state",policy.state().name()).toString();
  }catch(Throwable t){return err("SURFACE_ERROR",t.getClass().getSimpleName());}
 }

 private String okState(){
  try{return new JSONObject().put("ok",true).put("state",policy.state().name()).toString();}catch(Throwable t){return "{\"ok\":true}";}
 }

 private String pollJson(String sid){
  long now=System.currentTimeMillis();
  try{
   JSONObject o=new JSONObject();
   boolean active=policy.isActive();
   if(active){
    if(sid==null||!sid.equals(policy.sid())){
     o.put("ok",false);o.put("error","STALE_SESSION");o.put("state",policy.state().name());
     return o.toString();
    }
    policy.touchClient(now);
   }
   o.put("ok",true);
   o.put("state",policy.state().name());
   o.put("label",stateLabel(policy.state(),policy.mode()));
   o.put("mode",policy.mode()==null?JSONObject.NULL:policy.mode().name());
   o.put("muted",policy.muted());
   o.put("videoEnabled",policy.videoEnabled());
   o.put("peerCameraEnabled",policy.peerCameraEnabled());
   int qTier=session!=null?session.qualityTier():policy.videoTier();
   boolean qManual=session!=null?session.qualityManual():"manual".equals(policy.qualityMode());
   int qCap=session!=null?session.qualityCap():policy.qualityCap();
   String qReason=session!=null?session.qualityReason():policy.qualityReason();
   o.put("videoTier",qTier);
   o.put("qualityTier",qTier);
   o.put("qualityLabel",VideoAdaptPolicy.label(qTier));
   o.put("qualityMode",qManual?"manual":"auto");
   o.put("qualityCap",qCap);
   o.put("qualityReason",qReason);
   o.put("qualityPaused",VideoAdaptPolicy.isPaused(qTier));
   o.put("qualityTargetKbps",VideoAdaptPolicy.isPaused(qTier)?0:VideoAdaptPolicy.maxKbps(qTier));
   o.put("error",policy.error()==null?JSONObject.NULL:policy.error());
   o.put("lastStopReason",lastStopReason);
   o.put("startedAt",policy.startedAtMs());
   o.put("connectedAt",policy.connectedAtMs());
   o.put("elapsedMs",policy.connectedAtMs()>0?Math.max(0,now-policy.connectedAtMs()):0);
   o.put("now",now);
   o.put("answer",session!=null&&session.answerSdp()!=null?session.answerSdp():JSONObject.NULL);
   o.put("answerSeq",session!=null?session.answerSeq():0);
   o.put("candidates",session!=null?session.drainCandidates():new JSONArray());
   JSONObject st=session!=null?session.statsSnapshot():new JSONObject();
   st.put("process",processStats());
   o.put("stats",st);
   // 浏览器断开后即使没有 poll，也由 ticker 检查超时；这里只做即时 tick
   if(active&&session!=null){
    long mono=SystemClock.elapsedRealtime();
    if(mono-lastStatsRequestMs>=1500L){lastStatsRequestMs=mono;session.requestStats(()->postState());}
   }
   return o.toString();
  }catch(Throwable t){return err("INTERNAL");}
 }

 JSONObject processStats(){
  JSONObject o=new JSONObject();
  try{
   o.put("pid",android.os.Process.myPid());
   String stat=readFile("/proc/self/stat");
   if(stat!=null){
    int close=stat.lastIndexOf(')');
    String[] rest=stat.substring(close+2).split(" ");
    long utime=Long.parseLong(rest[11]),stime=Long.parseLong(rest[12]);
    o.put("cpuTicks",utime+stime);
   }
   String statm=readFile("/proc/self/statm");
   if(statm!=null){
    String[] p=statm.trim().split(" ");
    if(p.length>1){
     long rssPages=Long.parseLong(p[1]);
     o.put("rssMb",Math.round(rssPages*4096.0/1048576.0*10)/10.0);
    }
   }
  }catch(Throwable ignored){}
  return o;
 }

 private static String readFile(String path){
  try(FileInputStream in=new FileInputStream(path)){
   byte[] b=new byte[512];int r=in.read(b);return r>0?new String(b,0,r):null;
  }catch(Throwable e){return null;}
 }

 void stopSession(String reason,boolean asError){
  long now=System.currentTimeMillis();
  boolean wasActive=policy.isActive()||session!=null;
  String keepMode=policy.mode()==null?"":policy.mode().name();
  String keepStats=null;
  if(session!=null){
   try{keepStats=session.statsSnapshot().toString();}catch(Throwable ignored){}
   lastSessionMode=keepMode;
   lastSessionStats=keepStats==null?"{}":keepStats;
   lastSessionEndedAt=System.currentTimeMillis();
  }
  if(policy.isActive())policy.requestStop(now);
  if(session!=null){
   WebRtcSession s=session;session=null;
   try{s.stop();}catch(Throwable ignored){}
  }
  stopTicker();
  if(asError){
   policy.onError(reason,now);
  }else if(wasActive){
   policy.finishStop(now);
  }else if(policy.state()==MediaPolicy.State.ERROR&&!asError){
   policy.clearError(now);
  }
  lastStopReason=reason;
  CoreClient.log(this,"media stop reason="+reason+(asError?" error":"")+" mode="+keepMode);
  if(foreground){updateNotification();}
  postState();
 }

 /** 当前对讲状态快照（不依赖浏览器 sid，供核心重启后恢复显示与 /intercom/state 使用）。 */
 synchronized String stateJson(){
  try{
   JSONObject o=new JSONObject();
   o.put("state",policy.state().name());
   o.put("label",stateLabel(policy.state(),policy.mode()));
   o.put("mode",policy.mode()==null?JSONObject.NULL:policy.mode().name());
   o.put("muted",policy.muted());
   o.put("videoEnabled",policy.videoEnabled());
   o.put("peerCameraEnabled",policy.peerCameraEnabled());
   o.put("videoTier",policy.videoTier());
   o.put("qualityTier",policy.videoTier());
   o.put("qualityLabel",VideoAdaptPolicy.label(policy.videoTier()));
   o.put("qualityMode",policy.qualityMode());
   o.put("qualityCap",policy.qualityCap());
   o.put("qualityReason",policy.qualityReason());
   o.put("qualityPaused",policy.qualityPaused());
   o.put("qualityTargetKbps",VideoAdaptPolicy.isPaused(policy.videoTier())?0:VideoAdaptPolicy.maxKbps(policy.videoTier()));
   o.put("error",policy.error()==null?JSONObject.NULL:policy.error());
   o.put("lastStopReason",lastStopReason);
   o.put("startedAt",policy.startedAtMs());
   o.put("connectedAt",policy.connectedAtMs());
   o.put("updatedAt",System.currentTimeMillis());
   JSONObject st=session!=null?session.statsSnapshot():new JSONObject();
   if(session==null&&lastSessionStats!=null&&!lastSessionStats.isEmpty()&&!"{}".equals(lastSessionStats)){
    try{o.put("lastSessionStats",new JSONObject(lastSessionStats));}catch(Throwable ignored){}
    o.put("lastSessionMode",lastSessionMode);
    o.put("lastSessionEndedAt",lastSessionEndedAt);
   }
   st.put("process",processStats());
   o.put("stats",st);
   try{o.put("browserDiag",new JSONObject(lastBrowserDiag));}catch(Throwable ignored){}
   return o.toString();
  }catch(Throwable t){return "{\"state\":\"ERROR\"}";}
 }

 synchronized void postState(){
  try{
   JSONObject o=new JSONObject(stateJson());
   getContentResolver().call(CoreProvider.URI,"mediaState",o.toString(),null);
  }catch(Throwable t){
   // Core 不可达时不影响媒体自身生命周期
  }
 }

 // ---------- WebRtcSession.Callback ----------
 @Override public void onConnected(long now){
  if(policy.onConnected(now)){
   CoreClient.log(this,"media connected mode="+policy.mode());
   updateNotification();postState();
  }
 }
 @Override public void onDisconnected(long now){
  if(policy.onDisconnected(now)){
   CoreClient.log(this,"media ice_disconnected -> reconnecting");
   updateNotification();postState();startTicker();
  }
 }
 @Override public void onFailed(String reason){
  CoreClient.log(this,"media failed "+reason);
  stopSession(reason,true);
 }
 @Override public void onAnswer(String sdp){
  CoreClient.log(this,"media answer generated");
  postState();
 }
 @Override public void onQuality(int tier,boolean manual,int cap,String reason){
  policy.setQuality(tier,manual,cap,reason,System.currentTimeMillis());
  CoreClient.log(this,"media quality tier="+tier+"("+VideoAdaptPolicy.label(tier)+") mode="+(manual?"manual":"auto")+" cap="+cap+" reason="+reason);
  postState();
 }
 @Override public void onLog(String msg){
  Log.i(TAG,msg);
  CoreClient.log(this,"media "+msg);
 }
}
