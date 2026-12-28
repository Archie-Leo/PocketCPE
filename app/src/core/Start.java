package io.github.archieleo.pocketcpe;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * P3.3 专用模式入口（UI 进程）：只负责显示与本地交互。
 * 模式、显示配置、套餐、热点控制与日志统一由 :core 进程（Guard/Panel/CoreProvider）持有，
 * UI 崩溃或重启不会影响核心服务与网络供应。
 */
public class Start extends Activity implements StandbyView.Listener {
 static final long SPEED_INTERVAL_MS=2000L;
 static final long TRAFFIC_INTERVAL_MS=15000L;
 static final long MENU_TIMEOUT_MS=10000L;
 static final String TAG="RedmiCPE";
 static final int REQ_MEDIA=8;
 static final int REQ_LOCATION=9;

 DeviceData data;
 StandbyView view;
 final Handler h=new Handler(Looper.getMainLooper());

 PowerPolicy.ScreenMode screenMode=PowerPolicy.ScreenMode.TIMED;
 boolean resumed,screenOn=true,asleep;
 /** P6.0：亮屏策略与夜间自动软熄屏（独立持久化，优先级：断电 > 夜间自动 > 始终常亮 > 默认）。 */
 boolean alwaysOnPolicy,nightAutoOff,nightSleeping;
 long nightWakeUntil;
 long lastTouch;
 long lastStamp;
 boolean lastPlugged;
 boolean coreAvailable=true;
 boolean mediaPolling,pendingEnableIntercom;
 float dayBrightness=PowerPolicy.DAY_BRIGHTNESS;
 float nightBrightness=PowerPolicy.NIGHT_BRIGHTNESS;
 WallpaperView wallpaperView;
 WeatherRepository weatherRepository;
 AutoLocationRepository locationRepository;
 boolean locationInProgress,locationPermissionRequested,lastPermissionDenied;
 long lastPermissionReportAt;
 boolean wallpaperMode;
 boolean coreWallpaperActive;
 boolean coreRemoteWallpaperPending;
 String coreRemoteWallpaperTarget="";
 String coreWallpaperTheme=WallpaperCatalog.THEME_PLANET;
 String coreWallpaperId=WallpaperCatalog.DEFAULT_PLANET;
 String coreWeatherMode="auto";
 boolean coreAutoAvailable,coreEffectiveAvailable,coreRelocatePending,coreRefreshPending;
 double coreAutoLat,coreAutoLon;
 String coreAutoPlace="",coreAutoSource="",coreAutoError="";
 long coreAutoLocatedAt,coreAutoAttemptAt;
 int coreAutoFailCount;
 long lastReportedWeatherUpdatedAt=-1;
 String lastReportedWeatherError=null,lastReportedWeatherText=null;
 // P6.2 全屏通话覆盖层（独立于底层时钟/壁纸，不修改主题与显示配置）
 FrameLayout callRoot;
 View baseContentView;
 CallOverlayView callOverlay;
 boolean coreIntercomPeerCamera,coreIntercomRemoteActive;
 int coreIntercomRemoteW,coreIntercomRemoteH;
 String coreIntercomMode="";

 // ---------- 定时刷新（全部为低频事件驱动，无持续动画） ----------
 final Runnable clockR=new Runnable(){public void run(){
  if(wallpaperMode&&wallpaperView!=null)wallpaperView.onMinuteTick();else view.invalidate();
  scheduleClock();
 }};
 final Runnable statusR=new Runnable(){public void run(){refreshStatus(false);h.postDelayed(this,ModePolicy.sampleSeconds(true,data.plugged)*1000L);}};
 final Runnable speedR=new Runnable(){public void run(){data.sampleSpeed();if(data.stamp()!=lastStamp){lastStamp=data.stamp();view.invalidate();}if(active()&&view.page()==UiModel.PAGE_NETWORK)h.postDelayed(this,SPEED_INTERVAL_MS);}};
 final Runnable trafficR=new Runnable(){public void run(){data.refreshTraffic(Start.this);if(data.stamp()!=lastStamp){lastStamp=data.stamp();view.invalidate();}if(active()&&view.page()==UiModel.PAGE_TRAFFIC)h.postDelayed(this,TRAFFIC_INTERVAL_MS);}};
 final Runnable boostR=new Runnable(){public void run(){applyBrightness();}};
 final Runnable sleepR=new Runnable(){public void run(){
  if(view.menuOpen||view.intercomActive)return;
  long now=SystemClock.uptimeMillis();
  int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
  if(DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN)&&data.plugged){
   if(asleep)return;
   if(DisplayPolicy.tempAwake(now,nightWakeUntil)){scheduleSleep();return;}
   sleep();return;
  }
  if(!active())return;
  long idle=now-lastTouch;
  if(DisplayPolicy.shouldNormalSoftSleep(screenMode,alwaysOnPolicy,idle,data.plugged))sleep();
 }};
 final Runnable nightBoundaryR=new Runnable(){public void run(){
  if(!resumed||isFinishing()||isDestroyed()){
   if(nightAutoOff)scheduleNightBoundary();
   return;
  }
  refreshBatteryForPolicy();
  recomputeDisplayPolicy();
  syncFromCore(false);
 }};
 final Runnable nightWakeR=new Runnable(){public void run(){
  if(!resumed||isFinishing()||isDestroyed())return;
  recomputeDisplayPolicy();
 }};
 final Runnable mediaPollR=new Runnable(){public void run(){
  if(!resumed||!view.intercomActive){mediaPolling=false;return;}
  syncFromCore(false);
  mediaPolling=true;
  h.postDelayed(this,1000L);
 }};
 final BroadcastReceiver mediaRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  h.post(()->{if(!isFinishing()&&!isDestroyed()&&resumed)syncFromCore(true);});
 }};
 final Runnable noticeR=new Runnable(){public void run(){view.notice=null;view.invalidate();}};
 final Runnable menuTimeoutR=new Runnable(){public void run(){closeMenu();}};

 final BroadcastReceiver screenRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())){screenOn=false;if(wallpaperView!=null)wallpaperView.onPause();stopRefresh();}
  else if(Intent.ACTION_SCREEN_ON.equals(i.getAction())){screenOn=true;lastTouch=SystemClock.uptimeMillis();if(wallpaperView!=null){wallpaperView.onResume();wallpaperView.refreshTime();}if(resumed&&!asleep){applyBrightness();startRefresh();}}
 }};

 final BroadcastReceiver powerRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  h.post(()->{if(!isFinishing()&&!isDestroyed())refreshStatus(false);});
 }};
 final BroadcastReceiver timeRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  h.post(()->{
   if(nightAutoOff||nightSleeping)recomputeDisplayPolicy();
   if(wallpaperMode&&wallpaperView!=null){wallpaperView.refreshTime();if(weatherRepository!=null)weatherRepository.maybeRefresh();}
   else if(view!=null)view.invalidate();
  });
 }};
 final BroadcastReceiver wpActionRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  final String act=i==null?"":i.getAction();
  h.post(()->{
   if(isFinishing()||isDestroyed())return;
   if(Core.ACTION_DISPLAY_CONFIG.equals(act)){
    if(!resumed)return;
    syncFromCore(false);recomputeDisplayPolicy();return;
   }
   if(!resumed)return;
   syncFromCore(false);
   if(Core.ACTION_WP_REMOTE.equals(act)){handleRemoteWallpaperRequest();return;}
   handleWallpaperPendingActions();
   if(Core.ACTION_WP_CONFIG.equals(act)&&wallpaperMode)maybeAutoLocate(false);
  });
 }};
 final WallpaperView.Listener wallpaperListener=new WallpaperView.Listener(){
  public void onWallpaperExitRequested(){exitWallpaperMode();}
  public void onWallpaperStateChanged(String theme,String cp,String cl,String bagP,String bagL,long lastElapsed,long lastWall){
   coreWallpaperTheme=theme;coreWallpaperId=WallpaperCatalog.currentIdForTheme(theme,cp,cl);
   view.setWallpaperState(coreWallpaperTheme,coreWallpaperId);
   CoreClient.wallpaperUpdate(Start.this,theme,cp,cl,bagP,bagL,lastElapsed,lastWall);
  }
  public void onWallpaperMinuteTick(){
   if(weatherRepository!=null){weatherRepository.maybeRefresh();if(wallpaperView!=null)wallpaperView.setWeather(weatherRepository.data());}
   maybeAutoLocate(false);
  }
  public void onUserInteraction(){touch();}
  public void onWake(){wake();}
  public void onHangup(){Start.this.onHangup();}
 };

 protected void onCreate(Bundle b){
  super.onCreate(b);
  setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
  getWindow().setStatusBarColor(Color.BLACK);
  getWindow().setNavigationBarColor(Color.BLACK);
  if(Build.VERSION.SDK_INT>=28){
   WindowManager.LayoutParams cut=getWindow().getAttributes();
   cut.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
   getWindow().setAttributes(cut);
  }
  getWindow().getDecorView().setSystemUiVisibility(5894|1024|512);
  startForegroundService(new Intent(this,Guard.class).setAction("manual"));
  data=new DeviceData();
  view=new StandbyView(this,data,this);
  view.locked=false;
  locationRepository=new AutoLocationRepository(this);
  weatherRepository=new WeatherRepository(this,this::onWeatherData);
  callRoot=new FrameLayout(this);
  callRoot.setBackgroundColor(Color.BLACK);
  baseContentView=view;
  callRoot.addView(view,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
  setContentView(callRoot);
  refreshStatus(true);
  syncFromCore(true);
  data.refreshTraffic(this);
  lastStamp=data.stamp();
  applyBrightness();
  IntentFilter screenFilter=new IntentFilter();
  screenFilter.addAction(Intent.ACTION_SCREEN_ON);
  screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
  registerReceiver(screenRx,screenFilter);
  IntentFilter powerFilter=new IntentFilter();
  powerFilter.addAction(Intent.ACTION_POWER_CONNECTED);
  powerFilter.addAction(Intent.ACTION_POWER_DISCONNECTED);
  registerReceiver(powerRx,powerFilter);
  IntentFilter timeFilter=new IntentFilter();
  timeFilter.addAction(Intent.ACTION_TIME_CHANGED);
  timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
  timeFilter.addAction(Intent.ACTION_DATE_CHANGED);
  timeFilter.addAction(Intent.ACTION_TIME_TICK);
  registerReceiver(timeRx,timeFilter);
  IntentFilter mediaFilter=new IntentFilter(MediaService.ACTION_STATE);
  if(Build.VERSION.SDK_INT>=33)registerReceiver(mediaRx,mediaFilter,Context.RECEIVER_NOT_EXPORTED);
  else registerReceiver(mediaRx,mediaFilter);
  IntentFilter wpFilter=new IntentFilter();
  wpFilter.addAction(Core.ACTION_WP_RELOCATE);
  wpFilter.addAction(Core.ACTION_WP_WEATHER_REFRESH);
  wpFilter.addAction(Core.ACTION_WP_CONFIG);
  wpFilter.addAction(Core.ACTION_WP_REMOTE);
  wpFilter.addAction(Core.ACTION_DISPLAY_CONFIG);
  if(Build.VERSION.SDK_INT>=33)registerReceiver(wpActionRx,wpFilter,Context.RECEIVER_NOT_EXPORTED);
  else registerReceiver(wpActionRx,wpFilter);
  lastTouch=SystemClock.uptimeMillis();
 }

 /** 从 :core 统一状态同步模式/显示/套餐；失败时不伪造成功并提示降级。 */
 boolean syncFromCore(boolean invalidate){
  String json=CoreClient.stateJson(this);
  if(json==null){
   if(coreAvailable){coreAvailable=false;showNotice("核心服务不可用 · 网络守护可能已停止");}
   return false;
  }
  coreAvailable=true;
  try{
   JSONObject o=new JSONObject(json);
   boolean changed=false;
   PowerPolicy.ScreenMode m=PowerPolicy.ScreenMode.parse(o.optString("screenMode","TIMED"),screenMode);
   if(m!=screenMode){screenMode=m;changed=true;}
   if(!screenMode.label.equals(view.screenModeLabel)){view.screenModeLabel=screenMode.label;changed=true;}
   if(!screenMode.name().equals(view.screenModeName)){view.screenModeName=screenMode.name();changed=true;}
   boolean n=o.optBoolean("night",view.nightMode);
   if(n!=view.nightMode){view.nightMode=n;changed=true;}
   float d=CoreSettings.clampBrightness((float)o.optDouble("dayBrightness",dayBrightness),dayBrightness);
   float nb=CoreSettings.clampBrightness((float)o.optDouble("nightBrightness",nightBrightness),nightBrightness);
   if(Math.abs(d-dayBrightness)>0.0005f||Math.abs(nb-nightBrightness)>0.0005f){dayBrightness=d;nightBrightness=nb;changed=true;}
   boolean ao=o.optBoolean("alwaysOnPolicy",alwaysOnPolicy);
   if(ao!=alwaysOnPolicy){alwaysOnPolicy=ao;changed=true;}
   boolean na=o.optBoolean("nightAutoOff",nightAutoOff);
   if(na!=nightAutoOff){nightAutoOff=na;changed=true;}
   boolean active=o.optBoolean("modeActive",false);
   if(active!=view.modeActive){view.modeActive=active;changed=true;}
   JSONObject plan=o.optJSONObject("plan");
   if(plan!=null){
    double gb=plan.optDouble("gb",-1);
    if(gb<=0)gb=-1;
    long st=plan.optLong("start",0);
    String dt=plan.optString("date","");
    if(gb!=data.planGb||st!=data.planStart||!dt.equals(data.planDate)){
     data.planGb=gb;data.planStart=st;data.planDate=dt;
     data.refreshTraffic(this);changed=true;
    }
   }
   boolean ien=o.optBoolean("intercomEnabled",false);
   if(ien!=view.intercomEnabled){view.intercomEnabled=ien;changed=true;}
   JSONObject wp=o.optJSONObject("wallpaper");
   if(wp!=null){
    coreWallpaperActive=wp.optBoolean("active",false);
    coreRemoteWallpaperPending=wp.optBoolean("remotePending",false);
    coreRemoteWallpaperTarget=wp.optString("remoteTarget","");
    String wt=WallpaperCatalog.normalizeTheme(wp.optString("theme",WallpaperCatalog.THEME_PLANET));
    String wsk=wp.optString("currentId",WallpaperCatalog.defaultId(wt));
    WallpaperCatalog.Item wci=WallpaperCatalog.byId(wsk);
    String wid=wci!=null&&wt.equals(wci.theme)?wci.id:WallpaperCatalog.defaultId(wt);
    coreWallpaperTheme=wt;coreWallpaperId=wid;
    view.setWallpaperState(wt,wid);
    JSONObject wx=wp.optJSONObject("weather");
    if(wx!=null){
     coreWeatherMode=wx.optString("mode","auto");
     JSONObject auto=wx.optJSONObject("auto");
     if(auto!=null){
      coreAutoAvailable=auto.optBoolean("available",false);
      coreAutoLat=auto.optDouble("lat",0);coreAutoLon=auto.optDouble("lon",0);
      coreAutoPlace=auto.optString("place","");coreAutoSource=auto.optString("source","");
      coreAutoLocatedAt=auto.optLong("locatedAt",0);coreAutoAttemptAt=auto.optLong("lastAttemptAt",0);
      coreAutoError=auto.optString("lastError","");coreAutoFailCount=auto.optInt("failCount",0);
     }
     JSONObject eff=wx.optJSONObject("effective");
     coreEffectiveAvailable=eff!=null&&eff.optBoolean("available",false);
     double effLat=eff!=null?eff.optDouble("lat",0):0,effLon=eff!=null?eff.optDouble("lon",0):0;
     String effPlace=eff!=null?eff.optString("place",""):"";
     coreRelocatePending=wx.optBoolean("relocatePending",false);
     coreRefreshPending=wx.optBoolean("refreshPending",false);
     if(weatherRepository!=null)weatherRepository.setEffectiveLocation(coreEffectiveAvailable,effLat,effLon,effPlace);
    }
   }
   JSONObject inter=o.optJSONObject("intercom");
   boolean icActive=false,muted=false,vid=true;String label="";String tm="";
   String icState="DISABLED",icMode="";boolean stale=false,peerCam=false,remoteActive=false;int remoteW=0,remoteH=0;
   if(inter!=null){
    icState=inter.optString("state","DISABLED");
    stale=inter.optBoolean("stale",false);
    icActive=!stale&&("CONNECTING".equals(icState)||"VIEWING".equals(icState)||"VOICE_CALL".equals(icState)||"VIDEO_CALL".equals(icState)||"RECONNECTING".equals(icState)||"STOPPING".equals(icState));
    switch(icState){
     case "CONNECTING":label="连接中";break;
     case "VIEWING":label="实时查看中";break;
     case "VOICE_CALL":label="语音通话中";break;
     case "VIDEO_CALL":label="视频对讲中";break;
     case "RECONNECTING":label="重连中";break;
     case "STOPPING":label="挂断中";break;
     case "ERROR":label="连接失败";break;
     default:label="待机";break;
    }
    icMode=inter.isNull("mode")?"":inter.optString("mode","");
    muted=inter.optBoolean("muted",false);
    vid=inter.optBoolean("videoEnabled",true);
    peerCam=inter.optBoolean("peerCameraEnabled",false);
    long connected=inter.optLong("connectedAt",0);
    long now=System.currentTimeMillis();
    if(icActive&&connected>0){
     long sec=Math.max(0,(now-connected)/1000L);
     tm=String.format(java.util.Locale.ROOT,"%02d:%02d",sec/60,sec%60);
    }
    JSONObject ist=inter.optJSONObject("stats");
    JSONObject iv=ist==null?null:ist.optJSONObject("video");
    if(iv!=null){
     boolean hasFlag=iv.has("remoteVideoActive");
     remoteActive=iv.optBoolean("remoteVideoActive",false);
     int rf=iv.optInt("remoteVideoFramesDecoded",iv.optInt("remoteVideoFrames",0));
     if(!hasFlag&&rf>0)remoteActive=true;
     remoteW=iv.optInt("remoteVideoWidth",iv.optInt("remoteFrameWidth",0));
     remoteH=iv.optInt("remoteVideoHeight",iv.optInt("remoteFrameHeight",0));
    }
   }
   coreIntercomMode=icMode;coreIntercomPeerCamera=peerCam;coreIntercomRemoteActive=remoteActive;coreIntercomRemoteW=remoteW;coreIntercomRemoteH=remoteH;
   if(icActive!=view.intercomActive||!label.equals(view.intercomLabel)||!tm.equals(view.intercomTime)||muted!=view.intercomMuted||vid!=view.intercomVideo){
    view.intercomActive=icActive;view.intercomLabel=label;view.intercomTime=tm;view.intercomMuted=muted;view.intercomVideo=vid;changed=true;
   }
   if(wallpaperView!=null)wallpaperView.setIntercom(icActive,label,tm,muted,vid);
   updateCallOverlay(icActive,stale,icState,icMode,label,tm,peerCam,remoteActive,remoteW,remoteH);
   if(icActive&&!mediaPolling){mediaPolling=true;h.removeCallbacks(mediaPollR);h.postDelayed(mediaPollR,1000L);}
   if(!icActive&&mediaPolling){mediaPolling=false;h.removeCallbacks(mediaPollR);}
   if(changed){
    if(view.intercomActive&&asleep)wake();
    else recomputeDisplayPolicy();
    if(invalidate)view.invalidate();
    view.refreshMenuDots(view.menuOpen);
   }
   return changed;
  }catch(Throwable t){
   Log.w(TAG,"syncFromCore parse "+t);
   return false;
  }
 }

 /** P6.2：仅 VIDEO/VOICE 真实通话期间覆盖底层时钟/壁纸；VIEW 保持原有界面与行为。 */
 void updateCallOverlay(boolean active,boolean stale,String state,String mode,String label,String elapsed,boolean peerCamera,boolean remoteActive,int remoteW,int remoteH){
  try{
   if(callRoot==null)return;
   boolean realCall=active&&!stale&&("VIDEO".equals(mode)||"VOICE".equals(mode));
   if(realCall){
    boolean video="VIDEO".equals(mode);
    boolean connected="VIDEO_CALL".equals(state)||"VOICE_CALL".equals(state);
    String status;
    if("VIDEO_CALL".equals(state))status="视频通话中";
    else if("VOICE_CALL".equals(state))status="语音通话中";
    else if("CONNECTING".equals(state))status=video?"视频通话连接中…":"语音通话连接中…";
    else if("RECONNECTING".equals(state))status=video?"视频通话重连中…":"语音通话重连中…";
    else if("STOPPING".equals(state))status="正在挂断…";
    else status=label;
    if(callOverlay==null){
     callOverlay=new CallOverlayView(this,new CallOverlayView.Listener(){
      public void onHangup(){Start.this.onHangup();}
      public void onSurfaceAvailable(Surface surface){MediaClient.setRemoteSurface(Start.this,surface);}
      public void onSurfaceDestroyed(){MediaClient.clearRemoteSurface(Start.this);}
     });
     callRoot.addView(callOverlay,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
     applySystemUi(true);
     Log.i(TAG,"call overlay show mode="+mode+" state="+state);
    }
    callRoot.bringChildToFront(callOverlay);
    callOverlay.setCallState(video,status,elapsed,connected,peerCamera,remoteActive,remoteW,remoteH);
   }else if(callOverlay!=null){
    try{MediaClient.clearRemoteSurface(this);}catch(Throwable ignored){}
    callRoot.removeView(callOverlay);
    callOverlay=null;
    applySystemUi(wallpaperMode);
    Log.i(TAG,"call overlay hide state="+state+" mode="+mode);
   }
  }catch(Throwable t){Log.w(TAG,"call overlay error "+t.getClass().getSimpleName());}
 }

 @Override protected void onResume(){
  super.onResume();
  resumed=true;lastTouch=SystemClock.uptimeMillis();
  refreshBatteryForPolicy();
  syncFromCore(false);
  if(coreWallpaperActive&&!wallpaperMode)activateWallpaperUi();
  handleRemoteWallpaperRequest();
  handleWallpaperPendingActions();
  if(wallpaperMode)maybeAutoLocate(false);
  if(wallpaperView!=null){wallpaperView.onResume();wallpaperView.refreshTime();}
  if(view.intercomEnabled&&hasMediaPermissions())MediaClient.prepare(this);
  int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
  boolean nightCtx=nightAutoOff||nightSleeping;
  boolean nightNow=DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN);
  if(asleep&&(!nightCtx||!nightNow||!data.plugged)){wake();}
  else if(nightCtx){recomputeDisplayPolicy();}
  else{applyBrightness();startRefresh();}
 }

 @Override protected void onPause(){
  resumed=false;
  mediaPolling=false;h.removeCallbacks(mediaPollR);
  if(wallpaperView!=null)wallpaperView.onPause();
  stopRefresh();
  super.onPause();
 }

 @Override protected void onDestroy(){
  stopRefresh();h.removeCallbacksAndMessages(null);
  try{unregisterReceiver(screenRx);}catch(Exception ignored){}
  try{unregisterReceiver(powerRx);}catch(Exception ignored){}
  try{unregisterReceiver(mediaRx);}catch(Exception ignored){}
  try{unregisterReceiver(timeRx);}catch(Exception ignored){}
  try{unregisterReceiver(wpActionRx);}catch(Exception ignored){}
  if(callOverlay!=null){try{MediaClient.clearRemoteSurface(this);}catch(Throwable ignored){}callOverlay=null;}
  if(wallpaperView!=null){wallpaperView.destroy();wallpaperView=null;}
  if(weatherRepository!=null){weatherRepository.close();weatherRepository=null;}
  if(locationRepository!=null){locationRepository.close();locationRepository=null;}
  if(view!=null)view.release();
  super.onDestroy();
 }

 boolean active(){return resumed&&screenOn&&!asleep;}

 /** 刷新设备数据；供电/热点变化时按电源策略处理，静态页面仅在数据变化时重绘。 */
 void refreshStatus(boolean force){
  boolean prevPlugged=data.plugged;
  int prevAp=data.apState;
  data.refreshBattery(this);
  data.refreshHotspot(this);
  if(force||view.page()==UiModel.PAGE_NETWORK)data.refreshTelephony(this);
  boolean changed=data.stamp()!=lastStamp;

  if(data.plugged!=lastPlugged||force){
   if(!force&&data.plugged!=lastPlugged){
    Log.i(TAG,"power plugged="+data.plugged);
    CoreClient.log(this,data.plugged?"power restored -> display resume mode="+screenMode+" alwaysOn="+alwaysOnPolicy+" nightAuto="+nightAutoOff:"power lost -> power save (release display override)");
   }
   lastPlugged=data.plugged;
   if(!data.plugged){
    // 外部供电中断（最高优先级）：撤销亮度覆盖并释放常亮/夜间软熄屏，交回系统正常熄屏；不触碰核心网络服务
    if(asleep){asleep=false;view.asleep=false;if(wallpaperView!=null)wallpaperView.setAsleep(false);}
    nightSleeping=false;nightWakeUntil=0;
    h.removeCallbacks(sleepR);h.removeCallbacks(nightBoundaryR);h.removeCallbacks(nightWakeR);
    applyBrightness();
    if(resumed&&screenOn&&!asleep)startRefresh();
   }else{
    if(asleep&&PowerPolicy.wakeOnEvent(screenMode,asleep,true))wake();
    else recomputeDisplayPolicy();
   }
  }else if(data.plugged&&changed&&PowerPolicy.wakeOnEvent(screenMode,asleep,data.apState!=prevAp)){
   wake();
  }

  if(resumed)syncFromCore(false);
  if(resumed)handleWallpaperPendingActions();
  if(changed||force){lastStamp=data.stamp();if(!wallpaperMode)view.invalidate();}
 }

 void scheduleClock(){
  h.removeCallbacks(clockR);
  if(active())h.postDelayed(clockR,UiModel.nextMinuteDelay(System.currentTimeMillis()));
 }

 void startRefresh(){
  stopRefresh();
  if(!active())return;
  scheduleClock();
  h.post(statusR);
  if(view.page()==UiModel.PAGE_NETWORK){data.resetSpeed();h.post(speedR);}
  if(view.page()==UiModel.PAGE_TRAFFIC){h.post(trafficR);}
  applyBrightness();
  scheduleBoost();
  scheduleSleep();
  if(nightAutoOff&&data.plugged)scheduleNightBoundary();else h.removeCallbacks(nightBoundaryR);
  if(wallpaperMode&&wallpaperView!=null)wallpaperView.invalidate();else view.invalidate();
 }

 void stopRefresh(){
  h.removeCallbacks(clockR);h.removeCallbacks(statusR);h.removeCallbacks(speedR);
  h.removeCallbacks(trafficR);h.removeCallbacks(sleepR);h.removeCallbacks(boostR);
  h.removeCallbacks(nightBoundaryR);h.removeCallbacks(nightWakeR);
 }

 /** 仅刷新供电状态供策略定时/生命周期事件使用（不做热点/网络扫描）。 */
 void refreshBatteryForPolicy(){
  try{data.refreshBattery(this);}catch(Throwable ignored){}
 }

 /** 一次性安排到下一个 00:00/06:00 边界，不做每秒轮询；时间/时区变化与生命周期事件会重新计算。 */
 void scheduleNightBoundary(){
  h.removeCallbacks(nightBoundaryR);
  if(!nightAutoOff)return;
  long delay=DisplayPolicy.nextBoundaryDelayMs(System.currentTimeMillis(),DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN);
  h.postDelayed(nightBoundaryR,delay);
 }

 /**
  * 统一重算显示策略（P6.0）：
  * 断电保护 > 夜间自动软熄屏（含 15 秒临时唤醒）> 始终常亮 > 既有默认调度。
  */
 void recomputeDisplayPolicy(){
  if(!resumed||isFinishing()||isDestroyed())return;
  long wallNow=System.currentTimeMillis();
  int minute=DisplayPolicy.minuteOfDay(wallNow);
  long nowElapsed=SystemClock.uptimeMillis();
  boolean inNight=DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN);
  if(nightAutoOff&&data.plugged)scheduleNightBoundary();else h.removeCallbacks(nightBoundaryR);
  // 1) 断电保护：释放窗口亮度覆盖与夜间黑屏，交回系统处理
  if(!data.plugged){
   if(asleep){asleep=false;view.asleep=false;if(wallpaperView!=null)wallpaperView.setAsleep(false);}
   nightSleeping=false;nightWakeUntil=0;
   h.removeCallbacks(sleepR);h.removeCallbacks(nightWakeR);
   applyBrightness();
   return;
  }
  // 2) 离开夜间时段或关闭夜间开关：若当前由夜间软熄屏持有，立即唤醒并恢复配置策略
  if(asleep&&nightSleeping&&(!inNight||!nightAutoOff)){
   nightSleeping=false;nightWakeUntil=0;
   wake();
   applyBrightness();scheduleSleep();
   if(nightAutoOff&&data.plugged)scheduleNightBoundary();
   return;
  }
  if(view.menuOpen){scheduleSleep();return;}
  if(view.intercomActive){h.removeCallbacks(sleepR);applyBrightness();return;} // 通话中保持显示，沿用既有策略
  // 3) 夜间自动软熄屏 / 临时唤醒窗口
  if(inNight&&nightAutoOff){
   if(DisplayPolicy.shouldNightSoftSleep(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN,data.plugged,nowElapsed,nightWakeUntil)){
    if(asleep){nightSleeping=true;return;}
    sleep();return;
   }
   long remain=nightWakeUntil-nowElapsed;
   if(remain>0){
    applyBrightness();
    scheduleBoost();
    scheduleSleep();
    if(wallpaperMode&&wallpaperView!=null)wallpaperView.invalidate();else view.invalidate();
    return;
   }
  }
  if(asleep&&nightSleeping){
   nightSleeping=false;nightWakeUntil=0;wake();return;
  }
  // 4) 默认/始终常亮
  applyBrightness();
  scheduleSleep();
 }

 void scheduleBoost(){
  h.removeCallbacks(boostR);
  if(active())h.postDelayed(boostR,PowerPolicy.BOOST_MS);
 }

 void scheduleSleep(){
  h.removeCallbacks(sleepR);
  if(view.menuOpen||view.intercomActive)return;
  if(!active())return;
  int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
  if(DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN)){
   if(!data.plugged)return;
   long remain=nightWakeUntil-SystemClock.uptimeMillis();
   h.postDelayed(sleepR,remain>0?remain:100L);
   return;
  }
  if(!data.plugged)return;
  if(alwaysOnPolicy||screenMode==PowerPolicy.ScreenMode.ALWAYS_ON)return;
  long timeout=PowerPolicy.sleepTimeout(screenMode);
  long remain=timeout-(SystemClock.uptimeMillis()-lastTouch);
  h.postDelayed(sleepR,remain>0?remain:500L);
 }

 /** 软件熄屏：仅外电时使用，亮度为 0 并停止全部 UI 刷新；夜间模式保持纯黑且可单击临时唤醒。 */
 void sleep(){
  if(asleep)return;
  if(!data.plugged)return;
  int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
  boolean night=DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN);
  asleep=true;nightSleeping=night;nightWakeUntil=0;
  view.asleep=true;
  if(wallpaperView!=null)wallpaperView.setAsleep(true);
  stopRefresh();
  applyBrightness();
  if(nightAutoOff)scheduleNightBoundary();
  if(!wallpaperMode)view.invalidate();
  Log.i(TAG,"soft sleep mode="+screenMode+" night="+night+" alwaysOn="+alwaysOnPolicy);
  CoreClient.log(this,"ui soft_sleep mode="+screenMode+" night="+night+" policy="+DisplayPolicy.describe(data.plugged,alwaysOnPolicy,nightAutoOff,night,minute));
 }

 /** 触摸/事件唤醒；夜间自动软熄屏时段内仅临时唤醒 15 秒，首次点击由视图消费且不会切换壁纸。 */
 void wake(){
  if(!asleep)return;
  asleep=false;view.asleep=false;
  if(wallpaperView!=null)wallpaperView.setAsleep(false);
  int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
  boolean nightTemp=DisplayPolicy.canNightTempWake(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN,data.plugged);
  nightSleeping=false;
  long now=SystemClock.uptimeMillis();
  lastTouch=now;
  nightWakeUntil=nightTemp?now+DisplayPolicy.NIGHT_WAKE_MS:0;
  applyBrightness();
  startRefresh();
  if(nightTemp){h.removeCallbacks(nightWakeR);h.postDelayed(nightWakeR,DisplayPolicy.NIGHT_WAKE_MS+80L);}
  if(nightAutoOff&&data.plugged)scheduleNightBoundary();
  Log.i(TAG,"wake nightTemp="+nightTemp+" wakeMs="+DisplayPolicy.NIGHT_WAKE_MS);
  CoreClient.log(this,"ui wake nightTemp="+nightTemp);
 }

 void applyBrightness(){
  long idle=SystemClock.uptimeMillis()-lastTouch;
  float b=PowerPolicy.windowBrightness(data.plugged,asleep,view.nightMode,idle,dayBrightness,nightBrightness);
  WindowManager.LayoutParams lp=getWindow().getAttributes();
  if(lp.screenBrightness!=b){lp.screenBrightness=b;getWindow().setAttributes(lp);}
  if(PowerPolicy.keepScreenOn(data.plugged)||view.intercomActive)getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
 }

 /** 任意触摸：临时提高亮度并在无操作后回落，同时重置熄屏/唤醒计时；夜间临时唤醒每次交互顺延 15 秒。 */
 void touch(){
  long now=SystemClock.uptimeMillis();
  lastTouch=now;
  if(!active())return;
  if(nightAutoOff&&data.plugged){
   int minute=DisplayPolicy.minuteOfDay(System.currentTimeMillis());
   if(DisplayPolicy.inNightWindow(nightAutoOff,minute,DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN)){
    nightWakeUntil=now+DisplayPolicy.NIGHT_WAKE_MS;
    h.removeCallbacks(nightWakeR);
    h.postDelayed(nightWakeR,DisplayPolicy.NIGHT_WAKE_MS+80L);
   }
  }
  applyBrightness();
  scheduleBoost();
  if(!view.menuOpen&&!wallpaperMode)scheduleSleep();
  if(view.menuOpen){
   h.removeCallbacks(menuTimeoutR);
   h.postDelayed(menuTimeoutR,MENU_TIMEOUT_MS);
  }
 }

 @Override public void onPageChanged(int page){
  stopSpeedAndTraffic();
  if(active()){
   if(page==UiModel.PAGE_NETWORK){
    data.resetSpeed();
    data.refreshTelephony(this);
    h.post(speedR);
   }
   if(page==UiModel.PAGE_TRAFFIC)h.post(trafficR);
  }
  touch();
 }

 void stopSpeedAndTraffic(){h.removeCallbacks(speedR);h.removeCallbacks(trafficR);}

 @Override public void onWake(){wake();}

 @Override public void onUserInteraction(){touch();}

 private static final int UI_NORMAL=5894|1024|512;
 private static final int UI_WALLPAPER=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
  |View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

 void applySystemUi(boolean wallpaper){
  try{
   if(Build.VERSION.SDK_INT>=28){
    WindowManager.LayoutParams cut=getWindow().getAttributes();
    cut.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
    getWindow().setAttributes(cut);
   }
   getWindow().getDecorView().setSystemUiVisibility(wallpaper?UI_WALLPAPER:UI_NORMAL);
  }catch(Throwable ignored){}
 }

 @Override public void onWindowFocusChanged(boolean hasFocus){
  super.onWindowFocusChanged(hasFocus);
  if(hasFocus&&(wallpaperMode||callOverlay!=null))applySystemUi(true);
 }

 void enterWallpaperFromMenu(){
  closeMenu();
  if(wallpaperMode)return;
  String json=CoreClient.wallpaperEnter(this);
  if(json==null){showNotice("核心服务不可用 · 壁纸模式未进入");return;}
  coreWallpaperActive=true;
  syncFromCore(false);
  activateWallpaperUi();
 }

 void activateWallpaperUi(){
  if(wallpaperMode)return;
  wallpaperMode=true;
  if(asleep){asleep=false;view.asleep=false;}
  JSONObject wp=null;
  try{
   String js=CoreClient.stateJson(this);
   if(js!=null)wp=new JSONObject(js).optJSONObject("wallpaper");
  }catch(Throwable ignored){}
  if(wp==null){
   try{wp=new JSONObject().put("theme",coreWallpaperTheme).put("currentPlanet",WallpaperCatalog.DEFAULT_PLANET).put("currentId",coreWallpaperId);}catch(Throwable ignored){}
  }
  if(wallpaperView!=null){wallpaperView.destroy();wallpaperView=null;}
  wallpaperView=new WallpaperView(this,wallpaperListener);
  wallpaperView.configure(wp);
  if(weatherRepository!=null)wallpaperView.setWeather(weatherRepository.data());
  wallpaperView.setIntercom(view.intercomActive,view.intercomLabel,view.intercomTime,view.intercomMuted,view.intercomVideo);
  if(callRoot==null){setContentView(wallpaperView);}
  else{
   if(baseContentView!=null&&baseContentView.getParent()==callRoot)callRoot.removeView(baseContentView);
   baseContentView=wallpaperView;
   callRoot.addView(wallpaperView,0,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
   if(callOverlay!=null){callRoot.removeView(callOverlay);callRoot.addView(callOverlay,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));}
  }
  applySystemUi(true);
  lastTouch=SystemClock.uptimeMillis();
  applyBrightness();
  startRefresh();
  wallpaperView.onResume();
  maybeAutoLocate(false);
  Log.i(TAG,"enter wallpaper mode preCpe="+(wp!=null&&wp.optBoolean("preCpe",false))+" theme="+coreWallpaperTheme+" id="+coreWallpaperId);
 }

 void onWeatherData(WeatherRepository.Data d){
  if(wallpaperView!=null&&d!=null)wallpaperView.setWeather(d);
  if(d==null)return;
  long upd=d.updatedAt>0?d.updatedAt:0L;
  String err=d.error==null?"":d.error;
  String text=d.hasData?d.text:WallpaperText.weatherMissing();
  if(upd!=lastReportedWeatherUpdatedAt||lastReportedWeatherError==null||!err.equals(lastReportedWeatherError)
   ||lastReportedWeatherText==null||!text.equals(lastReportedWeatherText)){
   lastReportedWeatherUpdatedAt=upd;lastReportedWeatherError=err;lastReportedWeatherText=text;
   CoreClient.wallpaperWeatherStatus(this,upd,err,text);
  }
 }

 boolean hasCoarseLocationPermission(){
  return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED;
 }

 /** P6.0：执行来自 Web 的壁纸模式进入/退出请求；只有本机 UI 真正切换后才清理 pending，远程面板以实际状态为准。 */
 void handleRemoteWallpaperRequest(){
  if(!resumed||isFinishing()||isDestroyed())return;
  if(!coreRemoteWallpaperPending)return;
  boolean enter="enter".equals(coreRemoteWallpaperTarget);
  if(enter&&!wallpaperMode){
   Log.i(TAG,"wallpaper remote enter");
   CoreClient.log(this,"ui wallpaper remote enter");
   enterWallpaperFromMenu();
  }else if(!enter&&wallpaperMode){
   Log.i(TAG,"wallpaper remote exit");
   CoreClient.log(this,"ui wallpaper remote exit");
   exitWallpaperMode();
  }else{
   coreRemoteWallpaperPending=false;
   CoreClient.wallpaperRemoteClear(this);
   syncFromCore(false);
  }
 }

 void handleWallpaperPendingActions(){
  if(!resumed||isFinishing()||isDestroyed())return;
  if(coreRefreshPending){
   coreRefreshPending=false;
   CoreClient.wallpaperClearRefresh(this);
   if(weatherRepository!=null){weatherRepository.forceRefresh();if(wallpaperView!=null)wallpaperView.setWeather(weatherRepository.data());}
  }
  if(coreRelocatePending){
   if("auto".equals(coreWeatherMode))maybeAutoLocate(true);
   else{coreRelocatePending=false;CoreClient.wallpaperClearRelocate(this);}
  }
 }

 void reportPermissionDenied(boolean force){
  CoreClient.wallpaperLocationPermission(this,false);
  long now=System.currentTimeMillis();
  if(!lastPermissionDenied||force||now-lastPermissionReportAt>300000L){
   lastPermissionDenied=true;lastPermissionReportAt=now;
   CoreClient.wallpaperAutoLocationFailure(this,"未授予粗略位置权限（ACCESS_COARSE_LOCATION）；请在红米设备系统弹窗/应用权限中允许",now);
   syncFromCore(false);
  }
 }

 /** 自动定位：仅红米本机前台执行、仅粗略位置、单次获取；24h 前台刷新 + 失败退避；手动重定位绕过退避。 */
 void maybeAutoLocate(boolean force){
  if(!resumed||isFinishing()||isDestroyed())return;
  if(!"auto".equals(coreWeatherMode))return;
  if(locationInProgress)return;
  if(!hasCoarseLocationPermission()){
   reportPermissionDenied(force);
   if(!locationPermissionRequested){
    locationPermissionRequested=true;
    showNotice("请允许粗略位置，用于红米本机自动定位天气");
    try{requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION},REQ_LOCATION);}catch(Throwable ignored){}
   }else if(force||wallpaperMode){
    showNotice("未授权粗略位置 · 自动定位天气不可用，可返回系统设置授权或在管理页手动指定城市");
   }
   return;
  }
  if(lastPermissionDenied){lastPermissionDenied=false;force=true;}
  CoreClient.wallpaperLocationPermission(this,true);
  long now=System.currentTimeMillis();
  if(force||AutoWeatherPolicy.shouldAutoRelocate(coreAutoLocatedAt,coreAutoAttemptAt,coreAutoFailCount,now,false)){
   runAutoLocation(force);
  }
 }

 void runAutoLocation(boolean manual){
  if(locationInProgress||locationRepository==null||isFinishing()||isDestroyed())return;
  if(!hasCoarseLocationPermission()){maybeAutoLocate(true);return;}
  if(manual){CoreClient.wallpaperClearRelocate(this);coreRelocatePending=false;}
  locationInProgress=true;
  final long attemptAt=System.currentTimeMillis();
  if(manual)showNotice("正在定位…");
  locationRepository.resolve(r->{
   if(isFinishing()||isDestroyed())return;
   locationInProgress=false;
   long now=System.currentTimeMillis();
   if(r!=null&&r.success){
    CoreClient.wallpaperAutoLocationSuccess(this,r.lat,r.lon,r.place,r.source,r.locatedAt>0?r.locatedAt:now,attemptAt);
    Log.i(TAG,"auto location success source="+r.source+" lat="+r.lat+" lon="+r.lon+" place="+r.place);
    if(manual)showNotice("定位成功："+(r.place==null||r.place.isEmpty()?String.format(java.util.Locale.ROOT,"%.2f, %.2f",r.lat,r.lon):r.place));
   }else{
    String err=r!=null&&r.error!=null&&!r.error.isEmpty()?r.error:"定位失败";
    CoreClient.wallpaperAutoLocationFailure(this,err,attemptAt);
    Log.i(TAG,"auto location failure "+err);
    if(manual)showNotice("定位失败："+err);
   }
   syncFromCore(false);
  });
 }

 void exitWallpaperMode(){
  if(!wallpaperMode)return;
  String json=CoreClient.wallpaperExit(this);
  if(json==null){showNotice("核心服务不可用 · 壁纸模式退出失败");return;}
  wallpaperMode=false;
  if(wallpaperView!=null){wallpaperView.destroy();wallpaperView=null;}
  if(callRoot==null)setContentView(view);
  else{
   if(baseContentView!=null&&baseContentView.getParent()==callRoot)callRoot.removeView(baseContentView);
   baseContentView=view;
   callRoot.addView(view,0,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
   if(callOverlay!=null){callRoot.removeView(callOverlay);callRoot.addView(callOverlay,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));}
  }
  applySystemUi(false);
  syncFromCore(true);
  coreWallpaperActive=false;
  lastTouch=SystemClock.uptimeMillis();
  applyBrightness();
  scheduleSleep();
  startRefresh();
  view.invalidate();
  Log.i(TAG,"exit wallpaper mode");
 }

 @Override public void onLongPressRequested(){
  if(wallpaperMode)return;
  if(asleep)return;
  view.setMenuOpen(true);
  Log.i(TAG,"menu open");
  h.removeCallbacks(menuTimeoutR);
  h.postDelayed(menuTimeoutR,MENU_TIMEOUT_MS);
  h.removeCallbacks(sleepR);
 }

 @Override public void onDismissMenu(){closeMenu();}

 void closeMenu(){
  if(!view.menuOpen)return;
  view.setMenuOpen(false);
  Log.i(TAG,"menu close");
  h.removeCallbacks(menuTimeoutR);
  touch();
 }

 @Override public void onMenuAction(int action){
  switch(action){
   case StandbyView.ACTION_LOCK:
    view.locked=!view.locked;
    view.refreshMenuDots(true);
    if(view.locked){closeMenu();showNotice("已锁定 · 长按 3 秒解除");}
    else{touch();view.invalidate();}
    break;
   case StandbyView.ACTION_NIGHT:{
    boolean target=!view.nightMode;
    String json=CoreClient.setDisplay(this,null,target,null,null);
    if(json==null){showNotice("核心服务不可用 · 设置未保存");break;}
    syncFromCore(true);touch();applyBrightness();view.invalidate();
    break;
   }
   case StandbyView.ACTION_SCREEN_MODE:{
    PowerPolicy.ScreenMode next=screenMode.next();
    String json=CoreClient.setDisplay(this,next.name(),null,null,null);
    if(json==null){showNotice("核心服务不可用 · 设置未保存");break;}
    syncFromCore(true);touch();applyBrightness();scheduleSleep();view.invalidate();
    break;
   }
   case StandbyView.ACTION_MODE:{
    String[] r=CoreClient.mode(this,"toggle");
    ModePolicy.Result res;
    try{res=ModePolicy.Result.valueOf(r[0]);}catch(Throwable t){res=ModePolicy.Result.FAILED;}
    syncFromCore(true);
    closeMenu();
    if(res==ModePolicy.Result.FAILED&&!coreAvailable)showNotice("核心服务不可用 · 模式未切换");
    else showNotice((view.modeActive?"已进入 CPE 模式":"已退出 CPE 模式")+resultSuffix(res));
    break;
   }
   case StandbyView.ACTION_CLOSE:
    closeMenu();
    break;
   case StandbyView.ACTION_WALLPAPER:
    enterWallpaperFromMenu();
    break;
   case StandbyView.ACTION_INTERCOM:
    if(!view.intercomEnabled){
     if(!hasMediaPermissions()){
      pendingEnableIntercom=true;
      requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},REQ_MEDIA);
      break;
     }
     enableIntercom(true);
    }else{
     enableIntercom(false);
    }
    break;
   case StandbyView.ACTION_EXIT:
    closeMenu();
    finish();
    break;
  }
 }

 static String resultSuffix(ModePolicy.Result r){
  if(r==ModePolicy.Result.DEGRADED)return " · 同步权限不足";
  if(r==ModePolicy.Result.FAILED)return " · 操作失败";
  return "";
 }

 boolean hasMediaPermissions(){
  return checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
   &&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;
 }

 void enableIntercom(boolean on){
  String json=CoreClient.setIntercom(this,on);
  if(json==null){showNotice("核心服务不可用 · 家庭对讲未更改");return;}
  syncFromCore(true);
  showNotice(on?"家庭对讲已开启 · 远程可发起，本机可挂断":"家庭对讲已关闭");
 }

 @Override public void onRequestPermissionsResult(int req,String[] perms,int[] grant){
  super.onRequestPermissionsResult(req,perms,grant);
  if(req==REQ_MEDIA){
   if(hasMediaPermissions()){
    if(pendingEnableIntercom)enableIntercom(true);
   }else{
    showNotice("缺少相机或麦克风权限 · 家庭对讲未开启");
   }
   pendingEnableIntercom=false;
  }else if(req==REQ_LOCATION){
   boolean granted=hasCoarseLocationPermission();
   CoreClient.wallpaperLocationPermission(this,granted);
   if(granted){
    lastPermissionDenied=false;
    if("auto".equals(coreWeatherMode))runAutoLocation(true);
   }else{
    lastPermissionDenied=true;lastPermissionReportAt=System.currentTimeMillis();
    CoreClient.wallpaperAutoLocationFailure(this,"未授予粗略位置权限（ACCESS_COARSE_LOCATION）；请在红米设备系统弹窗/应用权限中允许",System.currentTimeMillis());
    showNotice("未授权粗略位置 · 自动定位天气不可用（可稍后授权或在管理页手动指定城市）");
    syncFromCore(false);
   }
  }
 }

 @Override public void onHangup(){
  CoreClient.hangup(this);
  syncFromCore(true);
  showNotice("已挂断");
 }

 void showNotice(String s){
  if(wallpaperMode||callOverlay!=null){
   try{Toast.makeText(this,s,Toast.LENGTH_LONG).show();}catch(Throwable ignored){}
   return;
  }
  view.notice=s;
  h.removeCallbacks(noticeR);
  h.postDelayed(noticeR,3200L);
  view.invalidate();
 }

 @Override public void onBackPressed(){
  if(wallpaperMode||callOverlay!=null)return;
  if(view.menuOpen){closeMenu();return;}
  if(view.locked)return;
  super.onBackPressed();
 }
}
