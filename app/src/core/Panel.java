package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Scanner;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

/**
 * Tailnet 内网远程管理（运行在 :core 进程）。
 * 仅绑定 100.64/10 Tailscale 地址；接受连接前校验对端源地址属于 Tailnet；
 * 所有控制接口要求 Host/Origin/X-CPE-Action，并支持可选 TLS（P4 家庭对讲需要安全上下文）。
 */
class Panel extends ConnectivityManager.NetworkCallback {
 final Guard g;
 final ConnectivityManager cm;
 final Core core;
 volatile ServerSocket server;
 volatile boolean closed;
 Network vpn;
 static volatile String address;
 private InetAddress lastAddr;
 private String lastHost;
 private SSLContext sslContext;
 private boolean tls;
 private long lastBindAttemptMs;
 private int bindRetries;
 /** P6.0：管理页实时速率采样（相邻两次 /status 的移动数据字节差）。 */
 private long rateAtMs,rateRxBytes=-1,rateTxBytes=-1;
 private double rxRateMbps=-1,txRateMbps=-1;

 Panel(Guard guard){
  g=guard;
  cm=g.getSystemService(ConnectivityManager.class);
  core=Core.get(g);
  loadTls();
 }

 private void loadTls(){
  try{
   File dir=g.createDeviceProtectedStorageContext().getFilesDir();
   File ksFile=new File(dir,"panel-tls.p12");
   if(!ksFile.exists())return;
   String pass="";
   File passFile=new File(dir,"panel-tls.pass");
   if(passFile.exists()){
    byte[] b=new byte[128];
    try(FileInputStream in=new FileInputStream(passFile)){
     int r=in.read(b);if(r>0)pass=new String(b,0,r,"UTF-8").trim();
    }
   }
   KeyStore ks=KeyStore.getInstance("PKCS12");
   try(FileInputStream in=new FileInputStream(ksFile)){ks.load(in,pass.toCharArray());}
   KeyManagerFactory kmf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
   kmf.init(ks,pass.toCharArray());
   SSLContext ctx=SSLContext.getInstance("TLS");
   ctx.init(kmf.getKeyManagers(),null,null);
   sslContext=ctx;tls=true;
   core.log("panel tls enabled");
  }catch(Throwable t){
   tls=false;sslContext=null;
   core.log("panel tls load failed "+t.getClass().getSimpleName());
  }
 }

 void start(){
  cm.registerNetworkCallback(new NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(),this);
  new Thread(()->{try{if(!core.planPrefs.getBoolean("testedDirect",false)){new Probe().test(this);core.planPrefs.edit().putBoolean("testedDirect",true).apply();}}catch(Exception e){core.log("probe failed "+e.getClass().getSimpleName());}}).start();
 }

 synchronized void stop(){
  address=null;
  try{if(server!=null)server.close();}catch(Exception ignored){}
  server=null;
 }

 synchronized void teardown(){
  stop();
  lastAddr=null;lastHost=null;
 }

 /** 定期由核心检查调用：若 VPN 仍在但监听套接字意外关闭，则重新绑定（降低远程失联风险）。 */
 void ensureAlive(){
  if(closed||vpn==null||lastAddr==null)return;
  ServerSocket s=server;
  if(s==null||s.isClosed()){
   long now=SystemClock.elapsedRealtime();
   if(now-lastBindAttemptMs>5000L)retryBind();
  }
 }

 public synchronized void onLost(Network n){if(n!=null&&n.equals(vpn))teardown();}

 static boolean tail(InetAddress a){
  byte[] b=a.getAddress();return b.length==4&&b[0]==100&&(b[1]&192)==64;
 }

 public synchronized void onLinkPropertiesChanged(Network n,LinkProperties lp){
  if(closed)return;
  for(LinkAddress la:lp.getLinkAddresses()){
   InetAddress a=la.getAddress();
   if(!tail(a))continue;
   String host=a.getHostAddress()+":8787";
   if(host.equals(address)&&n.equals(vpn)&&server!=null&&!server.isClosed())return;
   synchronized(this){
    vpn=n;lastAddr=a;lastHost=host;
    closeServerOnly();
    bindNow(0);
   }
   return;
  }
  if(n.equals(vpn))teardown();
 }

 private void closeServerOnly(){
  try{if(server!=null)server.close();}catch(Exception ignored){}
  server=null;address=null;
 }

 private synchronized void bindNow(int retry){
  if(closed||lastAddr==null||lastHost==null)return;
  lastBindAttemptMs=SystemClock.elapsedRealtime();
  try{
   ServerSocket ss;
   if(tls&&sslContext!=null){
    ss=sslContext.getServerSocketFactory().createServerSocket();
    ((SSLServerSocket)ss).setUseClientMode(false);
   }else{
    ss=new ServerSocket();
   }
   ss.setReuseAddress(true);
   ss.bind(new InetSocketAddress(lastAddr,8787),32);
   server=ss;address=lastHost;bindRetries=0;
   core.log("VPN panel listening"+(tls?" tls":" http"));
   final ServerSocket listen=ss;final String host=lastHost;
   new Thread(()->{
    while(!listen.isClosed()){
     try{
      final Socket s=listen.accept();
      if(!tail(s.getInetAddress())){try{s.close();}catch(Exception ignored){}continue;}
      // 每个连接独立处理：Safari/Chrome 会并发发送候选与轮询请求，串行处理会阻塞并触发 Failed to fetch
      new Thread(()->{
       try{serve(s,host);}
       catch(Throwable ignored){}
       finally{try{s.close();}catch(Throwable ignored){}}
      },"panel-conn").start();
     }catch(Exception ignored){}
    }
   },"panel-accept").start();
  }catch(Exception e){
   bindRetries++;
   core.log("panel bind "+e.getClass().getSimpleName()+" retry="+bindRetries);
   long delay=Math.min(30000L,2000L*(1L<<Math.min(4,bindRetries)));
   try{g.h.postDelayed(this::retryBind,delay);}catch(Throwable ignored){}
  }
 }

 private synchronized void retryBind(){
  if(closed||lastAddr==null)return;
  if(server!=null&&!server.isClosed())return;
  bindNow(bindRetries);
 }

 /** 计算移动数据实时速率（Mbps）；首次或字节回绕时返回 -1 表示暂不可用。 */
 private synchronized void sampleRates(){
  try{
   long now=SystemClock.elapsedRealtime();
   long rx=android.net.TrafficStats.getMobileRxBytes(),tx=android.net.TrafficStats.getMobileTxBytes();
   if(rateRxBytes>=0&&rateTxBytes>=0&&now>rateAtMs&&rx>=rateRxBytes&&tx>=rateTxBytes){
    double dt=(now-rateAtMs)/1000.0;
    rxRateMbps=(rx-rateRxBytes)*8.0/dt/1000000.0;
    txRateMbps=(tx-rateTxBytes)*8.0/dt/1000000.0;
   }else{
    rxRateMbps=-1;txRateMbps=-1;
   }
   rateAtMs=now;rateRxBytes=rx;rateTxBytes=tx;
  }catch(Throwable ignored){rxRateMbps=-1;txRateMbps=-1;}
 }

 JSONObject capabilitiesJson(){
  JSONObject c=new JSONObject();
  try{
   // P6.2 真实能力：VIEW/VIDEO/VOICE 双向音视频；仅真实 VIDEO/VOICE 通话期间允许红米播放远端声音；不提供录制。
   c.put("remoteVideo",true);
   c.put("remoteAudio",true);
   c.put("localMicrophone",true);
   c.put("localCamera",true);
   c.put("cameraFlip",true);
   c.put("bidirectionalVideo",true);
   c.put("remotePlaybackSupported",true);
   c.put("localPreview",true);
   c.put("recording",false);
  }catch(Throwable ignored){}
  return c;
 }

 JSONObject info()throws Exception{
  JSONObject j=new JSONObject();
  Intent b=g.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  int ap=core.hotspotApState();
  long up=SystemClock.elapsedRealtime();
  long used=core.usedBytes();
  long today=core.todayBytes();
  sampleRates();
  j.put("ap",ap);
  j.put("level",b==null?-1:b.getIntExtra("level",-1));
  j.put("temp",b==null?0:b.getIntExtra("temperature",0)/10.0);
  j.put("charging",b==null?-1:b.getIntExtra("status",-1));
  j.put("plugged",b!=null&&b.getIntExtra("plugged",0)!=0);
  j.put("deviceName",(Build.MODEL==null||Build.MODEL.trim().isEmpty())?"PocketCPE Device":Build.MODEL.trim());
  j.put("model",Build.MODEL);
  try{
   TelephonyManager tm=(TelephonyManager)g.getSystemService(Context.TELEPHONY_SERVICE);
   String carrier="";String nt="";
   if(tm!=null){
    try{carrier=tm.getNetworkOperatorName();}catch(Throwable ignored){}
    int type=TelephonyManager.NETWORK_TYPE_UNKNOWN;
    try{type=tm.getDataNetworkType();}catch(Throwable e){try{type=tm.getNetworkType();}catch(Throwable ignored){}}
    nt=UiModel.netTypeName(type);
   }
   j.put("carrier",carrier==null?"":carrier);
   j.put("netType",nt);
  }catch(Throwable ignored){j.put("carrier","");j.put("netType","");}
  j.put("rxRateMbps",rxRateMbps);
  j.put("txRateMbps",txRateMbps);
  j.put("up",up);
  j.put("rx",android.net.TrafficStats.getMobileRxBytes());
  j.put("tx",android.net.TrafficStats.getMobileTxBytes());
  j.put("used",used);
  j.put("today",today);
  j.put("gb",core.planGb()>0?UiModel.trimNumber(core.planGb()):"");
  j.put("date",core.planDate());
  j.put("uptimeSec",up/1000L);
  j.put("clients",core.hotspotClients());
  j.put("https",tls);
  try{
   JSONObject st=new JSONObject(core.stateJson());
   j.put("mode",new JSONObject().put("active",st.optBoolean("modeActive",false)).put("syncPending",st.optBoolean("modeSyncPending",false)));
   j.put("display",new JSONObject().put("screenMode",st.optString("screenMode")).put("screenModeLabel",st.optString("screenModeLabel"))
    .put("night",st.optBoolean("night")).put("dayBrightness",st.optDouble("dayBrightness",0.6)).put("nightBrightness",st.optDouble("nightBrightness",0.12))
    .put("alwaysOnPolicy",st.optBoolean("alwaysOnPolicy",false)).put("nightAutoOff",st.optBoolean("nightAutoOff",false))
    .put("nightStartMin",st.optInt("nightStartMin",0)).put("nightEndMin",st.optInt("nightEndMin",360))
    .put("nightWakeMs",st.optLong("nightWakeMs",15000L)).put("displayPolicy",st.optString("displayPolicy","default")));
   j.put("net",st.optJSONObject("net"));
   j.put("lowPower",st.optJSONObject("lowPower"));
   j.put("intercomEnabled",st.optBoolean("intercomEnabled",false));
   j.put("intercom",st.optJSONObject("intercom"));
   j.put("wallpaper",st.optJSONObject("wallpaper"));
   j.put("charge",st.optJSONObject("charge"));
   j.put("capabilities",capabilitiesJson());
   j.put("hotspotUserOff",st.optBoolean("hotspotUserOff",false));
   j.put("guardUserStopped",st.optBoolean("guardUserStopped",false));
   j.put("physicalScreenOffSupported",false);
   j.put("plan",new JSONObject().put("gb",core.planGb()).put("date",core.planDate()).put("start",core.planStart()));
  }catch(Throwable ignored){}
  return j;
 }

 private static byte[] readBody(InputStream in,Map<String,String> h)throws Exception{
  String cl=h.get("content-length");
  if(cl==null)return new byte[0];
  int len;
  try{len=Integer.parseInt(cl.trim());}catch(Exception e){return new byte[0];}
  if(len<=0)return new byte[0];
  if(len>65536)throw new IllegalArgumentException("BODY_TOO_LARGE");
  byte[] body=new byte[len];
  int off=0;
  while(off<len){
   int r=in.read(body,off,len-off);
   if(r<0)break;
   off+=r;
  }
  return body;
 }

 void serve(Socket s,String host)throws Exception{
  // HTTP/1.1 Keep-Alive：一次 TLS 握手内复用多个信令/轮询请求，降低 Tailnet 高 RTT 下的首帧耗时
  s.setSoTimeout(15000);
  InputStream in=new BufferedInputStream(s.getInputStream());
  int served=0;
  while(!closed&&!s.isClosed()&&served<200){
   served++;
   boolean keep;
   try{keep=serveOne(s,in,host);}catch(Throwable t){break;}
   if(!keep)break;
  }
 }

 /** 处理单个 HTTP 请求；返回 true 表示保持连接复用。 */
 private boolean serveOne(Socket s,InputStream in,String host)throws Exception{
  ByteArrayOutputStream hb=new ByteArrayOutputStream();
  int state=0;int c;
  while(hb.size()<8192&&(c=in.read())>=0){
   hb.write(c);
   int n=hb.size();
   if(c=='\n'){state=(state==0||state==2)?1:(state==1?2:0);}else if(c=='\r'){/*keep state*/}
   else state=0;
   byte[] arr=hb.toByteArray();
   if(n>=4&&arr[n-4]=='\r'&&arr[n-3]=='\n'&&arr[n-2]=='\r'&&arr[n-1]=='\n')break;
  }
  if(hb.size()==0)return false;
  String raw=hb.toString("ISO-8859-1");
  String[] lines=raw.split("\r\n");
  if(lines.length<1)return false;
  String requestLine=lines[0];
  String reqPath=requestLine.split(" ").length>1?requestLine.split(" ")[1]:"";
  Map<String,String> h=new HashMap<>();
  int headerCount=0;
  for(String l:lines){
   int i=l.indexOf(':');
   if(i>0){
    headerCount++;
    if(headerCount>40)return false;
    h.put(l.substring(0,i).toLowerCase(Locale.ROOT),l.substring(i+1).trim());
   }
  }
  if(!PanelSecurity.hostAllowed(h.get("host"),host,allowedHosts(host)))return false;
  String connHdr=h.get("connection");
  String ver=requestLine.startsWith("HTTP/1.0 ")?"1.0":(requestLine.contains(" HTTP/1.0")?"1.0":"1.1");
  boolean keep="1.1".equals(ver);
  if(connHdr!=null){
   String cl=connHdr.toLowerCase(Locale.ROOT);
   if(cl.contains("close"))keep=false;
   else if(cl.contains("keep-alive"))keep=true;
  }

  byte[] bodyBytes=new byte[0];
  if(PanelSecurity.isPost(requestLine)){
   try{
    bodyBytes=readBody(in,h);
   }catch(IllegalArgumentException iae){
    writeResponse(s,"413 Payload Too Large","application/json","{\"ok\":false,\"error\":\"TOO_LARGE\"}","",false);
    return false;
   }catch(Exception pe){
    return false;
   }
  }

  byte[] respBytes=null;
  String status="200 OK",type="application/json";String body="{}";String extra="";
  if(PanelSecurity.isGet(requestLine)&&(PanelSecurity.pathIn(requestLine,"/")||requestLine.startsWith("GET /?"))){
   type="text/html";
   try(InputStream f=g.getAssets().open("panel.html");Scanner sc=new Scanner(f,"UTF-8")){body=sc.useDelimiter("\\A").next();}
   extra="Content-Security-Policy: default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; connect-src 'self'; media-src blob: mediastream:; img-src 'self' data:; manifest-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n";
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/ca.cer")){
   type="application/x-x509-ca-cert";
   extra="Content-Disposition: attachment; filename=\"PocketCPE-Local-CA.cer\"\r\n";
   try(InputStream f=g.getAssets().open("ca.cer")){
    ByteArrayOutputStream bo=new ByteArrayOutputStream();
    byte[] buf=new byte[2048];int n;
    while((n=f.read(buf))>0)bo.write(buf,0,n);
    respBytes=bo.toByteArray();
   }
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/p6.css")){
   type="text/css";respBytes=readAsset("p6.css");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/p6.js")){
   type="application/javascript";respBytes=readAsset("p6.js");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/p6-media.js")){
   type="application/javascript";respBytes=readAsset("p6-media.js");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/manifest.webmanifest")){
   type="application/manifest+json";
   respBytes=readAsset("manifest.webmanifest");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/app-icon-192.png")){
   type="image/png";respBytes=readAsset("app-icon-192.png");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/app-icon-512.png")){
   type="image/png";respBytes=readAsset("app-icon-512.png");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/apple-touch-icon.png")){
   type="image/png";respBytes=readAsset("apple-touch-icon.png");
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/status")){
   body=info().toString();
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/logs")){
   type="text/plain; charset=utf-8";
   body=core.tailLogs(40000);
  }else if(PanelSecurity.isGet(requestLine)&&PanelSecurity.pathIn(requestLine,"/diagnostics")){
   type="text/plain; charset=utf-8";
   body=core.diagnostics();
   extra="Content-Disposition: attachment; filename=\"cpe-diagnostics.txt\"\r\n";
  }else if(PanelSecurity.isGet(requestLine)&&(requestLine.startsWith("GET /intercom/poll")||requestLine.startsWith("GET /intercom/state"))){
   if(!PanelSecurity.actionHeaderAllowed(h.get("x-cpe-action"))){status="403 Forbidden";}
   else{
    String path=requestLine.split(" ")[1];
    if(path.startsWith("/intercom/state")){
     body=MediaClient.state(g);
    }else{
     String sid=query(path,"sid");
     if(!core.isIntercomEnabled()){
      body="{\"ok\":false,\"error\":\"DISABLED\",\"state\":\"DISABLED\"}";
     }else{
      int waitMs=0,ansSeq=-1;
      try{waitMs=Integer.parseInt(query(path,"wait"));}catch(Exception ignored){}
      try{ansSeq=Integer.parseInt(query(path,"ansSeq"));}catch(Exception ignored){}
      if(waitMs>2500)waitMs=2500;
      long deadline=System.currentTimeMillis()+Math.max(0,waitMs);
      while(true){
       body=MediaClient.poll(g,sid);
       if(waitMs<=0||ansSeq<0)break;
       try{
        JSONObject pj=new JSONObject(body);
        String st=pj.optString("state","");
        int curAns=pj.optInt("answerSeq",-1);
        if(("CONNECTING".equals(st)||"RECONNECTING".equals(st))&&curAns==ansSeq&&System.currentTimeMillis()<deadline){
         try{Thread.sleep(50);}catch(InterruptedException ie){break;}
         continue;
        }
       }catch(Throwable ignored){}
       break;
      }
     }
    }
   }
  }else if(PanelSecurity.isPost(requestLine)){
   if(!PanelSecurity.postAllowed(h.get("x-cpe-action"),h.get("origin"),host,tls,allowedHosts(host))){
    status="403 Forbidden";
   }else{
    String path=requestLine.split(" ").length>1?requestLine.split(" ")[1]:"";
    try{
     if(PanelSecurity.pathIn(requestLine,"/restore")){
      core.setHotspotUserOff(false);
      g.startForegroundService(new Intent(g,Guard.class).setAction("restore"));
      body=new JSONObject().put("ok",true).put("note","hotspot restore requested").toString();
     }else if(PanelSecurity.pathIn(requestLine,"/plan")){
      boolean ok=core.setPlan(h.get("x-gb"),h.get("x-date"));
      body=new JSONObject().put("ok",ok).toString();
     }else if(PanelSecurity.pathIn(requestLine,"/mode")){
      String act=h.get("x-mode");if(act==null)act="toggle";
      if("restore".equals(act)){
       ModePolicy.Result r=core.retryRestore();
       body=new JSONObject().put("ok",r!=ModePolicy.Result.FAILED).put("result",r.name()).put("active",core.mode.active())
        .put("state",new JSONObject(core.stateJson())).toString();
      }else{
       ModePolicy.Result r=core.modeToggle(act);
       body=new JSONObject().put("ok",r!=ModePolicy.Result.FAILED).put("result",r.name()).put("active",core.mode.active())
        .put("state",new JSONObject(core.stateJson())).toString();
      }
     }else if(PanelSecurity.pathIn(requestLine,"/hotspot")){
      boolean on="on".equals(h.get("x-hotspot"));
      core.setHotspotUserOff(!on);
      g.startForegroundService(new Intent(g,Guard.class).setAction(on?"hotspot_on":"hotspot_off"));
      body=new JSONObject().put("ok",true).put("requested",on?"on":"off").put("note","请求已提交，以实际 ap 状态为准").toString();
     }else if(PanelSecurity.pathIn(requestLine,"/display")){
      String mode=h.get("x-screen-mode");
      Boolean night=h.containsKey("x-night")?Boolean.valueOf("true".equals(h.get("x-night"))):null;
      Float day=parseFloat(h.get("x-day-brightness"));
      Float nb=parseFloat(h.get("x-night-brightness"));
      Boolean alwaysOn=parseBool(h.get("x-always-on"));
      Boolean nightAuto=parseBool(h.get("x-night-auto-off"));
      body=core.updateDisplayFull(mode,night,day,nb,alwaysOn,nightAuto);
     }else if(PanelSecurity.pathIn(requestLine,"/charge")){
      // P7.2 智能充电保护开关（仅保存配置并调度 CPE 模式下的控制状态；不伪造生效成功）
      JSONObject req=new JSONObject();
      try{
       String rawBody=new String(bodyBytes,"UTF-8");
       if(!rawBody.trim().isEmpty())req=new JSONObject(rawBody);
      }catch(Throwable ignored){}
      Object ev=req.opt("enabled");
      if(!(ev instanceof Boolean)){
       body=new JSONObject().put("ok",false).put("error","BAD_REQUEST").put("message","enabled 必须为布尔值").toString();
      }else{
       boolean enabled=((Boolean)ev).booleanValue();
       String json=core.setChargeEnabled(enabled);
       JSONObject st=new JSONObject(json);
       JSONObject charge=st.optJSONObject("charge");
       JSONObject res=new JSONObject().put("ok",true).put("requested",enabled)
        .put("charge",charge==null?new JSONObject():charge);
       if(charge!=null){
        JSONObject eff=charge.optJSONObject("effective");
        if(eff!=null){
         res.put("effective",eff.optBoolean("active",false));
         res.put("state",eff.optString("state",""));
         res.put("label",eff.optString("label",""));
         res.put("message",eff.optString("detail",""));
        }
       }
       body=res.toString();
      }
     }else if(PanelSecurity.pathIn(requestLine,"/charge/reset")){
      // P8.3.1 人工复位安全故障锁存（仅在确认读数正常且已恢复原厂充电时允许解除）
      JSONObject res=core.resetChargeSafetyLock();
      body=res.toString();
     }else if(PanelSecurity.pathIn(requestLine,"/wallpaper/mode")){
      // P6.0：远程壁纸模式开关；以 UI 实际切换结果为准，后台启动受限时如实返回排队/需前台
      JSONObject req=new JSONObject();
      try{
       String rawBody=new String(bodyBytes,"UTF-8");
       if(!rawBody.trim().isEmpty())req=new JSONObject(rawBody);
      }catch(Throwable ignored){}
      boolean target=req.has("active")?req.optBoolean("active",false):"enter".equals(req.optString("action",""));
      JSONObject res=core.wallpaperRemoteRequest(target);
      boolean reached=false;
      long deadline=System.currentTimeMillis()+2500L;
      while(System.currentTimeMillis()<deadline){
       JSONObject wp=core.wallpaperJson();
       if(wp.optBoolean("active",false)==target&&!wp.optBoolean("remotePending",false)){reached=true;break;}
       try{Thread.sleep(80L);}catch(InterruptedException ie){break;}
      }
      JSONObject wp=core.wallpaperJson();
      boolean activeNow=wp.optBoolean("active",false);
      boolean pending=wp.optBoolean("remotePending",false);
      if(reached||activeNow==target&&!pending){
       res.put("ok",true).put("active",activeNow).put("pending",false).put("needForeground",false)
        .put("message",target?"已进入壁纸模式":"已退出壁纸模式");
      }else{
       res.put("ok",false).put("active",activeNow).put("pending",pending).put("needForeground",true)
        .put("error","NEED_FOREGROUND")
        .put("message","Android 限制后台启动界面，壁纸模式尚未切换；请求已排队，请返回红米应用前台以完成"+(target?"进入":"退出"));
      }
      body=res.toString();
     }else if(PanelSecurity.pathIn(requestLine,"/wallpaper/geocode")){
      // 中文城市名称搜索（Open-Meteo Geocoding；只在 Panel 连接线程同步请求，不阻塞主线程）
      JSONObject req=new JSONObject();
      try{
       String rawBody=new String(bodyBytes,"UTF-8");
       if(!rawBody.trim().isEmpty())req=new JSONObject(rawBody);
      }catch(Throwable ignored){}
      String q=req.optString("q","");
      try{
       java.util.List<WallpaperGeocoder.Place> list=WallpaperGeocoder.search(q);
       JSONArray arr=new JSONArray();
       for(WallpaperGeocoder.Place p:list)arr.put(p.toJson());
       body=new JSONObject().put("ok",true).put("results",arr).toString();
      }catch(Throwable t){
       body=new JSONObject().put("ok",false).put("error",t.getMessage()==null?"城市搜索失败":t.getMessage()).toString();
      }
     }else if(PanelSecurity.pathIn(requestLine,"/wallpaper/weather")){
      // P5.1：自动定位/手动城市/重新定位/刷新天气；兼容旧 configured/lat/lon/place 手动配置
      JSONObject req=new JSONObject();
      try{
       String rawBody=new String(bodyBytes,"UTF-8");
       if(!rawBody.trim().isEmpty())req=new JSONObject(rawBody);
      }catch(Throwable ignored){}
      String action=req.optString("action","");
      if("relocate".equals(action)){
       body=core.wallpaperRequestRelocate();
      }else if("refreshWeather".equals(action)){
       body=core.wallpaperRequestWeatherRefresh();
      }else if("auto".equals(req.optString("mode",""))){
       body=core.wallpaperWeatherSetAuto();
      }else if("manual".equals(req.optString("mode",""))){
       double lat=req.optDouble("lat",Double.NaN),lon=req.optDouble("lon",Double.NaN);
       String place=req.optString("place","");
       String res=core.wallpaperWeatherSetManual(lat,lon,place);
       JSONObject parsed=new JSONObject(res);
       if(!parsed.has("wallpaper"))parsed.put("wallpaper",core.wallpaperJson());
       body=parsed.toString();
      }else{
       boolean configured=req.has("configured")?req.optBoolean("configured",false):!"false".equals(h.get("x-wp-configured"));
       double lat=req.has("lat")?req.optDouble("lat",0):parseDouble(h.get("x-wp-lat"),0);
       double lon=req.has("lon")?req.optDouble("lon",0):parseDouble(h.get("x-wp-lon"),0);
       String place=req.has("place")?req.optString("place",""):(h.get("x-wp-place")==null?"":h.get("x-wp-place"));
       boolean ok=core.wallpaperSetWeather(configured,lat,lon,place);
       body=new JSONObject().put("ok",ok).put("wallpaper",core.wallpaperJson()).toString();
      }
     }else if(path.equals("/intercom/start")){
      if(!core.isIntercomEnabled()){
       body=new JSONObject().put("ok",false).put("error","DISABLED").put("reason","需在本机开启家庭对讲").toString();
      }else{
       JSONObject req=new JSONObject(new String(bodyBytes,"UTF-8"));
       body=MediaClient.start(g,req.optString("mode","view"));
      }
     }else if(path.equals("/intercom/signal")){
      JSONObject req=new JSONObject(new String(bodyBytes,"UTF-8"));
      String sid=req.optString("sid","");
      String t=req.optString("type","");
      if("offer".equals(t)){
       body=MediaClient.offer(g,sid,req.optString("sdp",""));
       // 首帧优化：允许 Offer 携带早期本地候选，避免额外一次 HTTPS 往返
       JSONArray early=req.optJSONArray("candidates");
       if(early!=null){
        for(int i=0;i<early.length()&&i<16;i++){
         JSONObject cd=early.optJSONObject(i);
         if(cd==null)continue;
         MediaClient.candidate(g,sid,cd.optString("sdpMid","0"),cd.optInt("sdpMLineIndex",0),cd.optString("candidate",""));
        }
       }
      }else if("candidate".equals(t)){
       JSONObject cd=req.optJSONObject("candidate");
       if(cd==null){body="{\"ok\":false,\"error\":\"BAD_CANDIDATE\"}";}
       else body=MediaClient.candidate(g,sid,cd.optString("sdpMid","0"),cd.optInt("sdpMLineIndex",0),cd.optString("candidate",""));
      }else if("candidates".equals(t)){
       JSONArray arr=req.optJSONArray("candidates");
       int okN=0,failN=0;
       if(arr!=null){
        for(int i=0;i<arr.length()&&i<32;i++){
         JSONObject cd=arr.optJSONObject(i);
         if(cd==null){failN++;continue;}
         String r=MediaClient.candidate(g,sid,cd.optString("sdpMid","0"),cd.optInt("sdpMLineIndex",0),cd.optString("candidate",""));
         if(r!=null&&r.contains("\"ok\":true"))okN++;else failN++;
        }
       }
       body=new JSONObject().put("ok",failN==0).put("added",okN).put("failed",failN).toString();
      }else body="{\"ok\":false,\"error\":\"BAD_TYPE\"}";
     }else if(path.equals("/intercom/browserdiag")){
      JSONObject req=new JSONObject(new String(bodyBytes,"UTF-8"));
      body=MediaClient.browserDiag(g,req.optString("sid",""),req.toString());
     }else if(path.equals("/intercom/action")||path.equals("/intercom/stop")){
      JSONObject req=new JSONObject(new String(bodyBytes,"UTF-8"));
      String sid=req.optString("sid","");
      String act=path.equals("/intercom/stop")?"stop":req.optString("action","");
      body=MediaClient.action(g,sid,act);
     }else{
      status="404 Not Found";
     }
    }catch(IllegalArgumentException iae){
     status="413 Payload Too Large";
    }catch(Exception pe){
     status="400 Bad Request";
     body="{\"ok\":false,\"error\":\"BAD_REQUEST\"}";
    }
   }
  }else{
   status="404 Not Found";
  }
  // P6.0：Tailnet/弱网下对前端静态资源启用 gzip，显著降低首屏传输时间（浏览器原生解压）
  byte[] responseBody=respBytes!=null?respBytes:body.getBytes("UTF-8");
  if("200 OK".equals(status)&&PanelSecurity.isGet(requestLine)&&responseBody.length>1024
   &&acceptsGzip(h.get("accept-encoding"))&&isGzipAsset(reqPath)){
   try{
    responseBody=gzipBytes(responseBody);
    extra+="Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n";
   }catch(Throwable ignored){}
  }
  writeResponse(s,status,type,body,extra,keep,responseBody);
  return keep;
 }

 private static boolean acceptsGzip(String ae){
  return ae!=null&&ae.toLowerCase(Locale.ROOT).contains("gzip");
 }
 private static boolean isGzipAsset(String p){
  return "/".equals(p)||"/p6.css".equals(p)||"/p6.js".equals(p)||"/p6-media.js".equals(p)||"/manifest.webmanifest".equals(p)||"/logs".equals(p);
 }
 private static byte[] gzipBytes(byte[] raw)throws Exception{
  ByteArrayOutputStream bo=new ByteArrayOutputStream(Math.max(1024,raw.length/3));
  try(java.util.zip.GZIPOutputStream gz=new java.util.zip.GZIPOutputStream(bo,8192)){
   gz.write(raw);gz.finish();
  }
  return bo.toByteArray();
 }

 private static void writeResponse(Socket s,String status,String type,String body,String extra,boolean keep)throws Exception{
  writeResponse(s,status,type,body,extra,keep,null);
 }
 private static void writeResponse(Socket s,String status,String type,String body,String extra,boolean keep,byte[] respBytes)throws Exception{
  byte[] bytes=respBytes!=null?respBytes:body.getBytes("UTF-8");
  OutputStream out=s.getOutputStream();
  String hdr="HTTP/1.1 "+status+"\r\nContent-Type: "+type+(type.startsWith("text/plain")?"":"; charset=utf-8")
   +"\r\n"+extra+"X-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nCache-Control: no-store\r\nConnection: "+(keep?"keep-alive\r\nKeep-Alive: timeout=15, max=100":"close")
   +"\r\nContent-Length: "+bytes.length+"\r\n\r\n";
  out.write(hdr.getBytes("US-ASCII"));
  out.write(bytes);out.flush();
 }

 /** 可选的额外 Host/Origin 白名单域名（例如用户自行配置的 DDNS 域名）。默认空，不硬编码个人域名。 */
 static final String PUBLIC_HOSTNAME="";

 static String[] allowedHosts(String boundHost){
  if(PUBLIC_HOSTNAME==null||PUBLIC_HOSTNAME.trim().isEmpty())return new String[0];
  String h=PUBLIC_HOSTNAME.trim();
  String port="";
  if(boundHost!=null){
   int i=boundHost.lastIndexOf(':');
   if(i>0)port=boundHost.substring(i);
  }
  return new String[]{h+port,h};
 }

 private static String query(String path,String key){
  int q=path.indexOf('?');
  if(q<0)return "";
  String qs=path.substring(q+1);
  for(String part:qs.split("&")){
   int eq=part.indexOf('=');
   if(eq>0&&key.equals(part.substring(0,eq))){
    try{return java.net.URLDecoder.decode(part.substring(eq+1),"UTF-8");}catch(Exception e){return part.substring(eq+1);}
   }
  }
  return "";
 }

 private static Float parseFloat(String v){
  if(v==null)return null;
  try{return Float.parseFloat(v.trim());}catch(Exception e){return null;}
 }
 private static Boolean parseBool(String v){
  if(v==null)return null;
  String s=v.trim().toLowerCase(Locale.ROOT);
  if("true".equals(s)||"1".equals(s)||"on".equals(s)||"yes".equals(s))return Boolean.TRUE;
  if("false".equals(s)||"0".equals(s)||"off".equals(s)||"no".equals(s))return Boolean.FALSE;
  return null;
 }
 private byte[] readAsset(String name){
  try(InputStream f=g.getAssets().open(name)){
   ByteArrayOutputStream bo=new ByteArrayOutputStream();
   byte[] buf=new byte[4096];int n;
   while((n=f.read(buf))>0)bo.write(buf,0,n);
   return bo.toByteArray();
  }catch(Throwable t){return new byte[0];}
 }
 private static double parseDouble(String v,double fallback){
  if(v==null)return fallback;
  try{return Double.parseDouble(v.trim());}catch(Exception e){return fallback;}
 }
}
