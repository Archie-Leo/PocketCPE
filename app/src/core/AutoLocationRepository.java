package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * P5.1 自动定位（仅 ACCESS_COARSE_LOCATION，单次 getCurrentLocation，不持续监听、不申请后台定位）：
 * 1) Android 原生 LocationManager：network → fused → gps（仅可用且已启用 provider，单次超时）；
 * 2) 原生定位不可用/失败时，使用红米本机网络出口 IP 粗略定位（ipinfo.io → ipwho.is）作为降级，
 *    并反向地理编码为中文地区名；不使用任何访问后台的 iPhone 位置，不依赖 Google Play Services。
 */
final class AutoLocationRepository {
 static final String TAG="PocketCPE-Loc";

 static final class Result {
  boolean success;
  double lat,lon;
  String place="",source="",error="";
  long locatedAt;
 }

 interface Callback { void onResult(Result result); }

 private final Context app;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final ExecutorService exec=Executors.newSingleThreadExecutor();
 private final LocationManager lm;
 private final List<String> providers=new ArrayList<>();
 private boolean busy,closed;
 private long seq;
 private Attempt current;
 private Callback callback;

 private static final class Attempt {
  boolean done;
  Runnable cancel=()->{};
 }

 AutoLocationRepository(Context c){
  app=c.getApplicationContext();
  lm=(LocationManager)app.getSystemService(Context.LOCATION_SERVICE);
 }

 /** 单次定位（异步，回调在主线程）。 */
 void resolve(Callback cb){
  main.post(()->{
   if(closed)return;
   if(busy){ // 已有定位进行中：返回明确错误，不叠加请求
    Result r=new Result();r.error="定位正在进行中";r.locatedAt=System.currentTimeMillis();
    cb.onResult(r);return;
   }
   if(app.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
    Result r=new Result();r.error="未授予粗略位置权限（ACCESS_COARSE_LOCATION）";r.locatedAt=System.currentTimeMillis();
    cb.onResult(r);return;
   }
   busy=true;callback=cb;final long mySeq=++seq;
   providers.clear();
   collect("network");collect("fused");collect("gps");
   Log.i(TAG,"resolve start providers="+providers+" gms="+hasPackage("com.google.android.gms")+" locationEnabled="+isMasterEnabled());
   if(providers.isEmpty()){
    Log.i(TAG,"no native provider available; fallback ip");
    fallbackIp(mySeq);return;
   }
   startProvider(0,mySeq);
  });
 }

 private boolean hasPackage(String pkg){
  try{return app.getPackageManager().getPackageInfo(pkg,0)!=null;}catch(Throwable t){return false;}
 }
 private boolean isMasterEnabled(){
  try{return Build.VERSION.SDK_INT<28||lm.isLocationEnabled();}catch(Throwable t){return true;}
 }
 private void collect(String name){
  try{
   if(lm.getAllProviders()!=null&&lm.getAllProviders().contains(name)&&lm.isProviderEnabled(name))providers.add(name);
   else Log.i(TAG,"provider unavailable/disabled "+name);
  }catch(Throwable t){Log.i(TAG,"provider query error "+name+" "+t.getClass().getSimpleName());}
 }

 private void startProvider(final int idx,final long mySeq){
  if(closed||mySeq!=seq)return;
  if(idx>=providers.size()){
   Log.i(TAG,"native all failed -> ip fallback");
   fallbackIp(mySeq);return;
  }
  final String provider=providers.get(idx);
  final long timeoutMs="network".equals(provider)?6000L:8000L;
  final Attempt at=new Attempt();
  current=at;
  final Runnable timeout=new Runnable(){public void run(){
   if(at.done)return;
   at.done=true;
   try{at.cancel.run();}catch(Throwable ignored){}
   Log.i(TAG,"native timeout provider="+provider);
   startProvider(idx+1,mySeq);
  }};
  final Consumer<Location> consumer=loc->{
   if(at.done||closed||mySeq!=seq)return;
   at.done=true;
   main.removeCallbacks(timeout);
   try{at.cancel.run();}catch(Throwable ignored){}
   if(loc!=null&&AutoWeatherPolicy.hasValidLocation(loc.getLatitude(),loc.getLongitude())){
    Log.i(TAG,"native success provider="+provider+" lat="+loc.getLatitude()+" lon="+loc.getLongitude()+" accuracy="+loc.getAccuracy()+" locationAgeMs="+(loc.getTime()>0?System.currentTimeMillis()-loc.getTime():-1));
    finishNative(provider,loc.getLatitude(),loc.getLongitude(),mySeq);
   }else{
    Log.i(TAG,"native null provider="+provider);
    startProvider(idx+1,mySeq);
   }
  };
  try{
   Log.i(TAG,"native try provider="+provider+" timeoutMs="+timeoutMs);
   main.postDelayed(timeout,timeoutMs);
   if(Build.VERSION.SDK_INT>=30){
    final CancellationSignal cs=new CancellationSignal();
    at.cancel=()->cs.cancel();
    lm.getCurrentLocation(provider,cs,r->main.post(r),consumer);
   }else{
    final LocationListener listener=new LocationListener(){
     public void onLocationChanged(Location location){consumer.accept(location);}
     public void onStatusChanged(String p,int status,Bundle extras){}
     public void onProviderEnabled(String p){}
     public void onProviderDisabled(String p){}
    };
    at.cancel=()->lm.removeUpdates(listener);
    lm.requestSingleUpdate(provider,listener,Looper.getMainLooper());
   }
  }catch(SecurityException se){
   main.removeCallbacks(timeout);at.done=true;
   Log.i(TAG,"native security exception provider="+provider);
   startProvider(idx+1,mySeq);
  }catch(Throwable t){
   main.removeCallbacks(timeout);at.done=true;
   Log.i(TAG,"native error provider="+provider+" "+t.getClass().getSimpleName());
   startProvider(idx+1,mySeq);
  }
 }

 private void finishNative(final String provider,final double lat,final double lon,final long mySeq){
  exec.execute(()->{
   String place="";
   try{place=WallpaperGeocoder.reverse(lat,lon);}catch(Throwable ignored){}
   if(place==null||place.trim().isEmpty())place=String.format(Locale.ROOT,"%.4f, %.4f",lat,lon);
   Result r=new Result();
   r.success=true;r.lat=lat;r.lon=lon;r.place=place;r.source="Android 系统定位（"+provider+"）";r.locatedAt=System.currentTimeMillis();
   Log.i(TAG,"native result provider="+provider+" place="+place);
   finish(r,mySeq);
  });
 }

 private void fallbackIp(final long mySeq){
  exec.execute(()->{
   Result r=new Result();r.locatedAt=System.currentTimeMillis();
   try{
    WallpaperGeocoder.IpFix ip=WallpaperGeocoder.ipLocate();
    String place="";
    try{place=WallpaperGeocoder.reverse(ip.lat,ip.lon);}catch(Throwable ignored){}
    if(place==null||place.trim().isEmpty())place=ip.place;
    r.success=true;r.lat=ip.lat;r.lon=ip.lon;r.place=place;r.source=ip.source;
    Log.i(TAG,"ip fallback success lat="+r.lat+" lon="+r.lon+" source="+r.source+" place="+r.place);
   }catch(Throwable t){
    r.success=false;r.error="原生定位不可用，网络IP定位失败："+t.getMessage();
    Log.i(TAG,"ip fallback failed "+t.getClass().getSimpleName()+": "+t.getMessage());
   }
   finish(r,mySeq);
  });
 }

 private void finish(Result r,long mySeq){
  main.post(()->{
   if(closed||mySeq!=seq)return;
   busy=false;current=null;
   Callback cb=callback;callback=null;
   if(cb!=null)cb.onResult(r);
  });
 }

 void close(){
  closed=true;seq++;
  main.removeCallbacksAndMessages(null);
  Attempt at=current;
  if(at!=null&&!at.done){at.done=true;try{at.cancel.run();}catch(Throwable ignored){}}
  current=null;callback=null;busy=false;
  exec.shutdownNow();
 }
}
