package io.github.archieleo.pocketcpe;

/**
 * P4 家庭对讲会话状态机（纯 Java，可电脑端测试）。
 * 同一时间只允许一个会话；无会话时硬件必须释放；异常后不自动重开采集。
 */
public final class MediaPolicy {
 public enum State { DISABLED, IDLE, CONNECTING, VIEWING, VOICE_CALL, VIDEO_CALL, RECONNECTING, STOPPING, ERROR }
 public enum Mode { VIEW, VOICE, VIDEO }

 public static final long CONNECT_TIMEOUT_MS=30000L;
 public static final long RECONNECT_TIMEOUT_MS=10000L;
 public static final long CLIENT_SILENCE_TIMEOUT_MS=30000L;
 public static final long STOP_TIMEOUT_MS=4000L;
 public static final long MAX_SESSION_MS=2L*60L*60L*1000L;

 private boolean enabled;
 private State state=State.DISABLED;
 private Mode mode;
 private String sid;
 private String error;
 private boolean muted;
 private boolean videoEnabled;
 private boolean peerCameraEnabled;
 private long startedAtMs,connectedAtMs,lastClientAtMs,stateChangedAtMs,lastVideoTierChangeMs;
 private int videoTier=VideoAdaptPolicy.DEFAULT_TIER;
 private String qualityMode="auto";
 private int qualityCap=VideoAdaptPolicy.AUTO_MAX;
 private String qualityReason="init";

 public boolean isEnabled(){return enabled;}
 public State state(){return state;}
 public Mode mode(){return mode;}
 public String sid(){return sid;}
 public String error(){return error;}
 public boolean muted(){return muted;}
 public boolean videoEnabled(){return videoEnabled;}
 public boolean peerCameraEnabled(){return peerCameraEnabled;}
 public long startedAtMs(){return startedAtMs;}
 public long connectedAtMs(){return connectedAtMs;}
 public long lastClientAtMs(){return lastClientAtMs;}
 public long stateChangedAtMs(){return stateChangedAtMs;}
 public int videoTier(){return videoTier;}
 public String qualityMode(){return qualityMode;}
 public int qualityCap(){return qualityCap;}
 public String qualityReason(){return qualityReason;}
 public boolean qualityPaused(){return VideoAdaptPolicy.isPaused(videoTier);}
 public void setVideoTier(int tier,long now){
  if(tier!=VideoAdaptPolicy.PAUSED)tier=VideoAdaptPolicy.clampTier(tier);
  if(tier!=videoTier){videoTier=tier;lastVideoTierChangeMs=now;}
 }
 public void setQuality(int tier,boolean manual,int cap,String reason,long now){
  if(tier!=VideoAdaptPolicy.PAUSED)tier=VideoAdaptPolicy.clampTier(tier);
  if(tier!=videoTier){videoTier=tier;lastVideoTierChangeMs=now;}
  qualityMode=manual?"manual":"auto";
  qualityCap=VideoAdaptPolicy.clampCap(cap);
  qualityReason=reason==null?"":reason;
 }
 public long lastVideoTierChangeMs(){return lastVideoTierChangeMs;}

 private void setState(State s,long now){if(state!=s){state=s;stateChangedAtMs=now;}}

 public void enable(long now){
  enabled=true;error=null;
  if(state==State.DISABLED)setState(State.IDLE,now);
 }

 public void disable(long now){
  enabled=false;release(now);
 }

 public boolean start(Mode m,String sessionId,long now){
  if(!enabled||m==null||sessionId==null||sessionId.isEmpty())return false;
  if(state!=State.IDLE&&state!=State.ERROR)return false;
  mode=m;sid=sessionId;error=null;muted=false;videoEnabled=m!=Mode.VOICE;peerCameraEnabled=false;
  startedAtMs=now;connectedAtMs=0;lastClientAtMs=now;
  videoTier=VideoAdaptPolicy.DEFAULT_TIER;lastVideoTierChangeMs=now;
  qualityMode="auto";qualityCap=VideoAdaptPolicy.AUTO_MAX;qualityReason="init";
  setState(State.CONNECTING,now);
  return true;
 }

 public boolean owns(String sessionId){
  return sessionId!=null&&sid!=null&&sid.equals(sessionId)&&isActive();
 }

 public boolean isActive(){
  return state==State.CONNECTING||state==State.VIEWING||state==State.VOICE_CALL||state==State.VIDEO_CALL||state==State.RECONNECTING||state==State.STOPPING;
 }

 public boolean inSession(){
  return state==State.VIEWING||state==State.VOICE_CALL||state==State.VIDEO_CALL||state==State.RECONNECTING;
 }

 public boolean allowsAudio(){return mode!=null;} // P4.3: VIEW 也采集/发送红米现场声音
 /** 红米本地播放远端声音：仅真实双向通话 VIDEO/VOICE；VIEW 永远禁播。 */
 public boolean allowsRemotePlayout(){return mode==Mode.VOICE||mode==Mode.VIDEO;}
 public boolean receivesRemoteAudio(){return allowsRemotePlayout();}
 public boolean allowsVideo(){return mode==Mode.VIEW||mode==Mode.VIDEO;}
 public boolean allowsRemoteVideo(){return mode==Mode.VIDEO;}
 /** Redmi camera fixed on in VIDEO; VIEW keeps existing remote video toggle. */
 public boolean allowsLocalVideoToggle(){return mode==Mode.VIEW;}
 /** Redmi microphone fixed on in real calls; VIEW keeps legacy mic track control. */
 public boolean allowsLocalMicToggle(){return mode==Mode.VIEW;}

 public boolean onConnected(long now){
  if(state==State.CONNECTING){
   connectedAtMs=now;setState(activeStateFor(mode),now);lastClientAtMs=now;return true;
  }
  if(state==State.RECONNECTING){setState(activeStateFor(mode),now);return true;}
  return false;
 }

 public boolean onDisconnected(long now){
  if(state==State.VIEWING||state==State.VOICE_CALL||state==State.VIDEO_CALL){
   setState(State.RECONNECTING,now);return true;
  }
  return false;
 }

 public void touchClient(long now){if(isActive())lastClientAtMs=now;}

 public boolean setMuted(boolean v){
  if(!inSession()||!allowsAudio())return false;
  if(!allowsLocalMicToggle()){muted=false;return !v;} // VIDEO/VOICE: Redmi 麦克风固定开启
  muted=v;return true;
 }
 public boolean setVideoEnabled(boolean v){
  if(!inSession()||!allowsVideo())return false;
  if(!allowsLocalVideoToggle()){
   videoEnabled=true;
   return v; // VIDEO: 红米前置摄像头固定开启，拒绝关闭
  }
  videoEnabled=v;return true;
 }
 /** iPhone 自身摄像头开关（仅 VIDEO；默认关闭），只影响红米端占位提示，不影响红米摄像头。 */
 public boolean setPeerCameraEnabled(boolean v){
  if(mode!=Mode.VIDEO||!isActive())return false;
  peerCameraEnabled=v;return true;
 }

 /** 请求停止；返回是否需要释放资源。 */
 public boolean requestStop(long now){
  if(!isActive())return false;
  setState(State.STOPPING,now);
  return true;
 }

 /** 停止完成回到 IDLE/DISABLED，并清除会话数据（不自动重开会话）。 */
 public void finishStop(long now){
  release(now);
 }

 private void release(long now){
  mode=null;sid=null;muted=false;videoEnabled=false;peerCameraEnabled=false;connectedAtMs=0;
  videoTier=VideoAdaptPolicy.DEFAULT_TIER;qualityMode="auto";qualityCap=VideoAdaptPolicy.AUTO_MAX;qualityReason="init";
  setState(enabled?State.IDLE:State.DISABLED,now);
 }

 public void onError(String msg,long now){
  release(now);
  error=msg==null?"error":msg;
  setState(State.ERROR,now);
 }

 public void clearError(long now){
  if(state==State.ERROR){error=null;setState(enabled?State.IDLE:State.DISABLED,now);}
 }

 public static State activeStateFor(Mode m){
  if(m==Mode.VIEW)return State.VIEWING;
  if(m==Mode.VOICE)return State.VOICE_CALL;
  return State.VIDEO_CALL;
 }

 /**
  * 周期检查超时：返回需要停止/失败的原因（null 表示正常）。
  * 浏览器页面关闭或网络断开导致长时间无 poll 时，最迟 CLIENT_SILENCE_TIMEOUT_MS 释放资源。
  */
 public String checkTimeout(long now){
  if(state==State.CONNECTING&&now-stateChangedAtMs>=CONNECT_TIMEOUT_MS)return "connect_timeout";
  if(state==State.RECONNECTING&&now-stateChangedAtMs>=RECONNECT_TIMEOUT_MS)return "reconnect_timeout";
  if(state==State.STOPPING&&now-stateChangedAtMs>=STOP_TIMEOUT_MS)return "stop_timeout";
  if(inSession()){
   if(now-lastClientAtMs>=CLIENT_SILENCE_TIMEOUT_MS)return "client_gone";
   if(now-startedAtMs>=MAX_SESSION_MS)return "max_duration";
  }
  return null;
 }
}
