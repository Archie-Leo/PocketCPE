package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 网络守护（运行在 :core 进程）：
 * 分别检测 热点开启 / 移动网络连接 / 互联网可用 / Tailscale 在线；
 * 60 秒低频探测，多地址回退、连续失败阈值，不因单点地址失败重置网络。
 */
final class NetMonitor {
 private static final String TAG="RedmiCPE-Net";
 private final Context ctx;
 private final Core core;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final HandlerThread thread;
 private final Handler worker;

 private volatile boolean hotspotUp,mobileConnected,internetAvailable,tailscaleOnline;
 private volatile boolean hasProbed,probing;
 private volatile int consecutiveFail;
 private volatile long lastProbeMs;
 private volatile String lastEndpoint="";
 private volatile int tier=0;
 private volatile int lastLoggedMask=-1;

 private final Runnable cycle=new Runnable(){
  public void run(){
   try{checkOnce();}catch(Throwable t){core.log("net check error "+t.getClass().getSimpleName());}
   main.postDelayed(this,NetGuardPolicy.PROBE_INTERVAL_MS);
  }
 };

 NetMonitor(Context c,Core core){
  this.ctx=c.getApplicationContext();this.core=core;
  thread=new HandlerThread("cpe-net",android.os.Process.THREAD_PRIORITY_BACKGROUND);
  thread.start();
  worker=new Handler(thread.getLooper());
 }

 void start(){
  main.removeCallbacks(cycle);
  main.postDelayed(cycle,15000L);
 }

 void stop(){
  main.removeCallbacks(cycle);
  thread.quitSafely();
 }

 private boolean readMobile(){
  try{
   TelephonyManager tm=(TelephonyManager)ctx.getSystemService(Context.TELEPHONY_SERVICE);
   return tm!=null&&tm.getDataState()==TelephonyManager.DATA_CONNECTED;
  }catch(Throwable e){return false;}
 }

 private void checkOnce(){
  hotspotUp=core.hotspotApState()==13;
  mobileConnected=readMobile();
  tailscaleOnline=Panel.address!=null;
  if(hotspotUp&&!core.hotspotUserOff()&&Guard.INSTANCE==null)core.ensureGuard();
  // 热点未开启且非用户主动关闭：交给 Guard 按冷却时间补开（分级恢复第 2 级）
  if(!hotspotUp&&!core.hotspotUserOff())Guard.ensureHotspot();
  Guard.ensurePanel();

  if(probing){updateAndLog();return;}
  if(!mobileConnected&&!hotspotUp){updateAndLog();return;}
  probing=true;
  worker.post(()->{
   boolean ok=probeEndpoints();
   main.post(()->{
    probing=false;
    lastProbeMs=System.currentTimeMillis();
    hasProbed=true;
    if(ok)consecutiveFail=0;else consecutiveFail++;
    internetAvailable=NetGuardPolicy.internetAvailable(ok,consecutiveFail);
    updateAndLog();
   });
  });
 }

 /** 尝试多个外部检测地址，任一返回 204/200 即在线；低频低流量。 */
 private boolean probeEndpoints(){
  for(String endpoint:NetGuardPolicy.ENDPOINTS){
   HttpURLConnection conn=null;
   try{
    conn=(HttpURLConnection)new URL(endpoint).openConnection();
    conn.setConnectTimeout((int)NetGuardPolicy.PROBE_TIMEOUT_MS);
    conn.setReadTimeout((int)NetGuardPolicy.PROBE_TIMEOUT_MS);
    conn.setInstanceFollowRedirects(false);
    conn.setRequestMethod("GET");
    conn.setRequestProperty("Connection","close");
    int code=conn.getResponseCode();
    if(code==204||code==200){lastEndpoint=endpoint;conn.disconnect();return true;}
   }catch(Throwable ignored){
   }finally{
    if(conn!=null)try{conn.disconnect();}catch(Throwable ignored){}
   }
  }
  lastEndpoint="";
  return false;
 }

 private void updateAndLog(){
  tailscaleOnline=Panel.address!=null;
  tier=NetGuardPolicy.recoveryTier(hotspotUp,mobileConnected,internetAvailable);
  int mask=(hotspotUp?1:0)|(mobileConnected?2:0)|(internetAvailable?4:0)|(tailscaleOnline?8:0)|(tier<<4);
  if(mask!=lastLoggedMask){
   lastLoggedMask=mask;
   core.log("net state hotspot="+hotspotUp+" mobile="+mobileConnected+" internet="+internetAvailable
    +" tailscale="+tailscaleOnline+" tier="+tier+" failCycles="+consecutiveFail
    +(lastEndpoint.isEmpty()?"":" probe="+lastEndpoint));
  }
 }

 boolean hotspotUp(){return hotspotUp;}
 boolean mobileConnected(){return mobileConnected;}
 boolean internetAvailable(){return internetAvailable;}
 boolean tailscaleOnline(){return tailscaleOnline;}
 int consecutiveFail(){return consecutiveFail;}
 long lastProbeMs(){return lastProbeMs;}
 String lastEndpoint(){return lastEndpoint;}
 int tier(){return tier;}

 JSONObject snapshotJson(){
  JSONObject o=new JSONObject();
  try{
   o.put("hotspot",hotspotUp);
   o.put("mobile",mobileConnected);
   o.put("internet",internetAvailable);
   o.put("internetState",hasProbed?(internetAvailable?"online":"offline"):"unknown");
   o.put("tailscale",tailscaleOnline);
   o.put("overall",NetGuardPolicy.overall(hotspotUp,mobileConnected,internetAvailable,tailscaleOnline).name());
   o.put("tier",tier);
   o.put("consecutiveFailures",consecutiveFail);
   o.put("lastProbeMs",lastProbeMs);
   o.put("lastEndpoint",lastEndpoint);
   o.put("probeIntervalMs",NetGuardPolicy.PROBE_INTERVAL_MS);
  }catch(Throwable ignored){}
  return o;
 }
}
