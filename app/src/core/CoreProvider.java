package io.github.archieleo.pocketcpe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 跨进程统一状态入口（运行在 :core 进程，exported=false，仅本应用同 UID 可访问）。
 * UI 进程通过 CoreClient 调用；核心状态、模式切换、热点控制、日志均由 :core 进程持有。
 */
public class CoreProvider extends ContentProvider {
 static final String AUTHORITY="io.github.archieleo.pocketcpe.core";
 static final Uri URI=Uri.parse("content://"+AUTHORITY+"/state");

 @Override public boolean onCreate(){return true;}

 @Override public Bundle call(String method,String arg,Bundle extras){
  Bundle out=new Bundle();
  Core core=Core.get(getContext());
  try{
   if("getState".equals(method)){
    if(Guard.INSTANCE==null)core.ensureGuard();
    out.putString("json",core.stateJson());
   }else if("log".equals(method)){
    core.log("ui "+(arg==null?"":arg));
   }else if("mode".equals(method)){
    ModePolicy.Result r=core.modeToggle(arg==null?"toggle":arg);
    out.putString("result",r.name());
    out.putBoolean("active",core.mode.active());
    out.putString("json",core.stateJson());
   }else if("setDisplay".equals(method)){
    String mode=extras==null?null:extras.getString("screenMode");
    Boolean night=extras!=null&&extras.containsKey("night")?extras.getBoolean("night"):null;
    Float day=extras==null||!extras.containsKey("dayBrightness")?null:extras.getFloat("dayBrightness");
    Float nb=extras==null||!extras.containsKey("nightBrightness")?null:extras.getFloat("nightBrightness");
    Boolean alwaysOn=extras!=null&&extras.containsKey("alwaysOn")?extras.getBoolean("alwaysOn"):null;
    Boolean nightAuto=extras!=null&&extras.containsKey("nightAutoOff")?extras.getBoolean("nightAutoOff"):null;
    out.putString("json",core.updateDisplayFull(mode,night,day,nb,alwaysOn,nightAuto));
   }else if("hotspot".equals(method)){
    boolean on="on".equals(arg);
    core.setHotspotUserOff(!on);
    Context c=getContext();
    Intent i=new Intent(c,Guard.class).setAction(on?"hotspot_on":"hotspot_off");
    c.startForegroundService(i);
    out.putBoolean("ok",true);
   }else if("guardStop".equals(method)){
    core.setGuardUserStopped(true);
    core.log("guard user_stop requested");
    getContext().startService(new Intent(getContext(),Guard.class).setAction("user_stop"));
   }else if("mediaState".equals(method)){
    core.setMediaState(arg);
   }else if("intercomEnabled".equals(method)){
    out.putBoolean("enabled",core.isIntercomEnabled());
   }else if("intercom".equals(method)){
    boolean enabled=extras!=null?extras.getBoolean("enabled","on".equals(arg)):"on".equals(arg);
    core.setIntercomEnabled(enabled);
    if(enabled)MediaClient.prepare(getContext());else MediaClient.shutdown(getContext());
    out.putString("json",core.stateJson());
   }else if("hangup".equals(method)){
    MediaClient.hangupAll(getContext());
    out.putString("json",core.stateJson());
   }else if("wallpaperEnter".equals(method)){
    out.putString("json",core.wallpaperEnter());
   }else if("wallpaperExit".equals(method)){
    out.putString("json",core.wallpaperExit());
   }else if("wallpaperRemoteClear".equals(method)){
    core.wallpaperRemoteClear();
    out.putString("json",core.stateJson());
   }else if("wallpaperUpdate".equals(method)){
    String theme=extras==null?null:extras.getString("theme");
    String cp=extras==null?null:extras.getString("currentPlanet");
    String cl=extras==null?null:extras.getString("currentLandscape");
    String bp=extras==null?null:extras.getString("bagPlanet");
    String bl=extras==null?null:extras.getString("bagLandscape");
    long el=extras==null?0L:extras.getLong("lastElapsed",0L);
    long wall=extras==null?0L:extras.getLong("lastWall",0L);
    out.putString("json",core.wallpaperUpdate(theme,cp,cl,bp,bl,el,wall));
   }else if("wallpaperWeather".equals(method)){
    boolean configured=extras!=null&&extras.getBoolean("configured",false);
    double lat=extras==null?0:extras.getDouble("lat",0);
    double lon=extras==null?0:extras.getDouble("lon",0);
    String place=extras==null?"":extras.getString("place","");
    boolean ok=core.wallpaperSetWeather(configured,lat,lon,place);
    out.putBoolean("ok",ok);
    out.putString("json",core.stateJson());
   }else if("wallpaperWeatherAuto".equals(method)){
    out.putString("json",core.wallpaperWeatherSetAuto());
   }else if("wallpaperWeatherManual".equals(method)){
    double lat=extras==null?0:extras.getDouble("lat",0);
    double lon=extras==null?0:extras.getDouble("lon",0);
    String place=extras==null?"":extras.getString("place","");
    out.putString("json",core.wallpaperWeatherSetManual(lat,lon,place));
   }else if("wallpaperAutoLocationSuccess".equals(method)){
    double lat=extras==null?0:extras.getDouble("lat",0);
    double lon=extras==null?0:extras.getDouble("lon",0);
    String place=extras==null?"":extras.getString("place","");
    String source=extras==null?"":extras.getString("source","");
    long locatedAt=extras==null?0L:extras.getLong("locatedAt",0L);
    long attemptAt=extras==null?0L:extras.getLong("attemptAt",0L);
    out.putString("json",core.wallpaperAutoLocationSuccess(lat,lon,place,source,locatedAt,attemptAt));
   }else if("wallpaperAutoLocationFailure".equals(method)){
    String error=extras!=null&&extras.containsKey("error")?extras.getString("error",arg):arg;
    long attemptAt=extras==null?0L:extras.getLong("attemptAt",0L);
    out.putString("json",core.wallpaperAutoLocationFailure(error,attemptAt));
   }else if("wallpaperLocationPermission".equals(method)){
    boolean granted=extras!=null&&extras.getBoolean("granted",false);
    out.putString("json",core.wallpaperSetLocationPermission(granted));
   }else if("wallpaperWeatherStatus".equals(method)){
    long updatedAt=extras==null?0L:extras.getLong("updatedAt",0L);
    String error=extras==null?"":extras.getString("error","");
    String text=extras==null?"":extras.getString("text","");
    out.putString("json",core.wallpaperWeatherStatus(updatedAt,error,text));
   }else if("wallpaperClearRelocate".equals(method)){
    out.putString("json",core.wallpaperClearRelocatePending());
   }else if("wallpaperClearRefresh".equals(method)){
    out.putString("json",core.wallpaperClearRefreshPending());
   }else if("logs".equals(method)){
    out.putString("text",core.tailLogs(arg==null?40000L:Long.parseLong(arg)));
   }else if("diagnostics".equals(method)){
    out.putString("text",core.diagnostics());
   }else if("getPlan".equals(method)){
    out.putDouble("gb",core.planGb());
    out.putLong("start",core.planStart());
    out.putString("date",core.planDate());
   }else{
    out.putString("error","unknown method "+method);
   }
  }catch(Throwable t){
   try{out.putString("error",t.toString());core.log("provider error "+method+" "+t.getClass().getSimpleName());}catch(Throwable ignored){}
  }
  return out;
 }

 @Override public Cursor query(Uri uri,String[] p,String s,String[] a,String o){return null;}
 @Override public String getType(Uri uri){return null;}
 @Override public Uri insert(Uri uri,ContentValues v){return null;}
 @Override public int delete(Uri uri,String s,String[] a){return 0;}
 @Override public int update(Uri uri,ContentValues v,String s,String[] a){return 0;}
}
