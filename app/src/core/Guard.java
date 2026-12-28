package io.github.archieleo.pocketcpe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;

/**
 * 核心守护服务（独立 :core 进程）：热点自动恢复、网络状态监视、远程管理 Panel。
 * UI 进程崩溃不影响本服务；用户主动停止与异常退出通过 Core 标记区分。
 */
public class Guard extends Service {
 static volatile Guard INSTANCE;
 final Handler h=new Handler(Looper.getMainLooper());
 int state=11,failures;
 long lastRestartMs;
 Core core;
 NetMonitor net;
 Panel panel;

 static void ensurePanel(){
  final Guard g=INSTANCE;
  if(g==null||g.panel==null)return;
  try{g.h.post(()->{if(g.panel!=null)g.panel.ensureAlive();});}catch(Throwable ignored){}
 }

 /** 由 NetMonitor 触发：仅在无待执行检查时请求一次检查（遵守冷却与用户在关意愿）。 */
 static void ensureHotspot(){
  final Guard g=INSTANCE;
  if(g==null)return;
  g.h.post(()->{
   if(g.core.hotspotUserOff())return;
   if(g.state==13||g.state==12)return;
   if(g.h.hasCallbacks(g.check))return;
   g.h.post(g.check);
  });
 }

 void record(String msg){
  Core c=core!=null?core:Core.get(this);
  c.log(msg);
 }

 final Runnable check=new Runnable(){public void run(){
  h.removeCallbacks(this);
  if(state==13)return;
  if(core.hotspotUserOff()){record("hotspot user off, skip");return;}
  try{
   Object wifi=getApplicationContext().getSystemService(WIFI_SERVICE);
   int current=(Integer)wifi.getClass().getMethod("getWifiApState").invoke(wifi);
   if(current==13){state=13;record("already active");return;}
  }catch(Exception e){record("query "+e.getClass().getSimpleName());}
  long now=SystemClock.elapsedRealtime();
  if(!NetGuardPolicy.canRestartHotspot(false,state,now,lastRestartMs)){
   long wait=NetGuardPolicy.cooldownRemaining(now,lastRestartMs);
   if(wait>0)h.postDelayed(this,wait);
   return;
  }
  record("request state="+state);
  lastRestartMs=now;
  h.postDelayed(this,Math.min(900000L,30000L<<Math.min(5,failures++)));
  try{
   ((ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE)).startTethering(0,false,new ConnectivityManager.OnStartTetheringCallback(){
    public void onTetheringStarted(){record("accepted");}
    public void onTetheringFailed(){record("failed");}
   });
  }catch(Throwable e){record(e.toString());}
 }};

 final BroadcastReceiver rx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  state=i.getIntExtra("wifi_state",14);
  record("AP="+state);
  if(state==13){failures=0;h.removeCallbacks(check);}
  else if(!core.hotspotUserOff()&&!h.hasCallbacks(check))h.postDelayed(check,15000);
 }};
 final BroadcastReceiver batteryRx=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
  if(core!=null)core.onBatteryChanged();
 }};

 @Override public void onCreate(){
  super.onCreate();
  core=Core.get(this);
  core.recoverOnStart();
  core.onGuardStarted();
  INSTANCE=this;
  getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("guard","CPE",2));
  startForeground(8,new Notification.Builder(this,"guard").setSmallIcon(android.R.drawable.stat_notify_sync_noanim).setContentTitle("Redmi CPE 热点守护").build());
  h.postDelayed(check,8000);
  try{panel=new Panel(this);panel.start();}catch(Throwable e){record("panel unavailable "+e.getClass().getSimpleName());}
  net=new NetMonitor(this,core);
  core.attachNetMonitor(net);
  net.start();
  registerReceiver(rx,new IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"));
  try{registerReceiver(batteryRx,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));}catch(Throwable ignored){}
  // 核心进程重启后主动从 :media 拉取一次真实状态，避免面板/UI 暂时显示为未启用
  new Thread(()->{
   try{
    String js=MediaClient.state(Guard.this);
    if(js!=null&&js.contains("\"state\""))core.setMediaState(js);
   }catch(Throwable ignored){}
  },"media-state-sync").start();
  record("guard created pid="+android.os.Process.myPid());
 }

 @Override public int onStartCommand(Intent i,int flags,int id){
  String act=i==null?"restart":(i.getAction()==null?"restart":i.getAction());
  if("user_stop".equals(act)){
   core.setGuardUserStopped(true);
   core.onGuardStopped();
   record("user_stop guard stopped by user");
   h.removeCallbacks(check);
   if(net!=null)net.stop();
   stopForeground(true);
   stopSelf();
   return START_NOT_STICKY;
  }
  boolean boot=act.contains("BOOT_COMPLETED");
  if(core.guardUserStopped()&&(boot||"restart".equals(act))){
   record("skip start ("+act+") because user_stopped=true");
   stopSelf();
   return START_NOT_STICKY;
  }
  if(!boot&&!"restart".equals(act))core.setGuardUserStopped(false);
  if("hotspot_off".equals(act)){
   core.setHotspotUserOff(true);
   h.removeCallbacks(check);
   record("hotspot_off requested by user");
   try{
    ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
    cm.getClass().getMethod("stopTethering",int.class).invoke(cm,0);
    record("stopTethering invoked");
   }catch(Throwable e){record("stopTethering unavailable: "+e.getClass().getSimpleName()+" (degraded; system may keep AP)");}
   return START_STICKY;
  }
  if("hotspot_on".equals(act)){
   core.setHotspotUserOff(false);
   failures=0;state=11;lastRestartMs=0;
   h.removeCallbacks(check);h.post(check);
   record("hotspot_on requested by user");
   return START_STICKY;
  }
  if("restore".equals(act)){
   core.setHotspotUserOff(false);
   failures=0;state=11;lastRestartMs=0;
   h.removeCallbacks(check);h.post(check);
   record("restore requested");
   return START_STICKY;
  }
  record(act+" unlocked="+getSystemService(UserManager.class).isUserUnlocked());
  return START_STICKY;
 }

 @Override public void onDestroy(){
  INSTANCE=null;
  if(core!=null)core.onGuardStopped();
  if(net!=null)net.stop();
  if(panel!=null){panel.closed=true;panel.stop();try{panel.cm.unregisterNetworkCallback(panel);}catch(Throwable ignored){}}
  try{unregisterReceiver(rx);}catch(Throwable ignored){}
  try{unregisterReceiver(batteryRx);}catch(Throwable ignored){}
  h.removeCallbacksAndMessages(null);
  if(core!=null)core.log("guard destroyed");
  super.onDestroy();
 }

 @Override public IBinder onBind(Intent i){return null;}
}
