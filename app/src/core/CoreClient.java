package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.os.Bundle;

/** UI 进程访问核心进程的最小客户端封装；核心不可用时返回 null，由界面明确降级。 */
final class CoreClient {
 private CoreClient(){}

 static Bundle call(Context c,String method,String arg,Bundle extras){
  try{
   Bundle b=c.getContentResolver().call(CoreProvider.URI,method,arg,extras);
   if(b!=null&&b.containsKey("error"))android.util.Log.w("RedmiCPE","core call "+method+" error: "+b.getString("error"));
   return b;
  }catch(Throwable t){
   android.util.Log.w("RedmiCPE","core unavailable ("+method+"): "+t);
   return null;
  }
 }

 static String stateJson(Context c){
  Bundle b=call(c,"getState",null,null);
  return b==null?null:b.getString("json");
 }

 static void log(Context c,String msg){
  call(c,"log",msg,null);
 }

 /** 返回 [result, active]；失败 result=FAILED active 未知。 */
 static String[] mode(Context c,String act){
  Bundle b=call(c,"mode",act,null);
  if(b==null)return new String[]{"FAILED","false"};
  return new String[]{b.getString("result","FAILED"),String.valueOf(b.getBoolean("active",false))};
 }

 static String setDisplay(Context c,String mode,Boolean night,Float day,Float nb){
  Bundle e=new Bundle();
  if(mode!=null)e.putString("screenMode",mode);
  if(night!=null)e.putBoolean("night",night);
  if(day!=null)e.putFloat("dayBrightness",day);
  if(nb!=null)e.putFloat("nightBrightness",nb);
  Bundle b=call(c,"setDisplay",null,e);
  return b==null?null:b.getString("json");
 }

 static String setDisplayPolicy(Context c,Boolean alwaysOn,Boolean nightAutoOff){
  Bundle e=new Bundle();
  if(alwaysOn!=null)e.putBoolean("alwaysOn",alwaysOn);
  if(nightAutoOff!=null)e.putBoolean("nightAutoOff",nightAutoOff);
  Bundle b=call(c,"setDisplay",null,e);
  return b==null?null:b.getString("json");
 }

 static String setIntercom(Context c,boolean enabled){
  Bundle e=new Bundle();e.putBoolean("enabled",enabled);
  Bundle b=call(c,"intercom",enabled?"on":"off",e);
  return b==null?null:b.getString("json");
 }

 static void hangup(Context c){
  call(c,"hangup",null,null);
 }

 // ---------- P5.0 壁纸模式 ----------
 static String wallpaperEnter(Context c){
  Bundle b=call(c,"wallpaperEnter",null,null);
  return b==null?null:b.getString("json");
 }
 static String wallpaperExit(Context c){
  Bundle b=call(c,"wallpaperExit",null,null);
  return b==null?null:b.getString("json");
 }
 static String wallpaperRemoteClear(Context c){
  Bundle b=call(c,"wallpaperRemoteClear",null,null);
  return b==null?null:b.getString("json");
 }
 static String wallpaperUpdate(Context c,String theme,String currentPlanet,String currentLandscape,String bagPlanet,String bagLandscape,long lastElapsed,long lastWall){
  Bundle e=new Bundle();
  e.putString("theme",theme);
  e.putString("currentPlanet",currentPlanet);
  e.putString("currentLandscape",currentLandscape);
  e.putString("bagPlanet",bagPlanet==null?"":bagPlanet);
  e.putString("bagLandscape",bagLandscape==null?"":bagLandscape);
  e.putLong("lastElapsed",lastElapsed);
  e.putLong("lastWall",lastWall);
  Bundle b=call(c,"wallpaperUpdate",null,e);
  return b==null?null:b.getString("json");
 }
 static boolean wallpaperWeather(Context c,boolean configured,double lat,double lon,String place){
  Bundle e=new Bundle();
  e.putBoolean("configured",configured);
  e.putDouble("lat",lat);
  e.putDouble("lon",lon);
  e.putString("place",place==null?"":place);
  Bundle b=call(c,"wallpaperWeather",null,e);
  return b!=null&&b.getBoolean("ok",false);
 }
 static String wallpaperWeatherStatus(Context c,long updatedAt,String error,String text){
  Bundle e=new Bundle();e.putLong("updatedAt",updatedAt);e.putString("error",error==null?"":error);e.putString("text",text==null?"":text);
  Bundle b=call(c,"wallpaperWeatherStatus",null,e);
  return b==null?null:b.getString("json");
 }
 static String wallpaperAutoLocationSuccess(Context c,double lat,double lon,String place,String source,long locatedAt,long attemptAt){
  Bundle e=new Bundle();
  e.putDouble("lat",lat);e.putDouble("lon",lon);e.putString("place",place==null?"":place);e.putString("source",source==null?"":source);
  e.putLong("locatedAt",locatedAt);e.putLong("attemptAt",attemptAt);
  Bundle b=call(c,"wallpaperAutoLocationSuccess",null,e);
  return b==null?null:b.getString("json");
 }
 static String wallpaperAutoLocationFailure(Context c,String error,long attemptAt){
  Bundle e=new Bundle();e.putString("error",error==null?"":error);e.putLong("attemptAt",attemptAt);
  Bundle b=call(c,"wallpaperAutoLocationFailure",error,e);
  return b==null?null:b.getString("json");
 }
 static String wallpaperLocationPermission(Context c,boolean granted){
  Bundle e=new Bundle();e.putBoolean("granted",granted);
  Bundle b=call(c,"wallpaperLocationPermission",null,e);
  return b==null?null:b.getString("json");
 }
 static void wallpaperClearRelocate(Context c){call(c,"wallpaperClearRelocate",null,null);}
 static void wallpaperClearRefresh(Context c){call(c,"wallpaperClearRefresh",null,null);}

 static boolean hotspot(Context c,boolean on){
  Bundle b=call(c,"hotspot",on?"on":"off",null);
  return b!=null&&b.getBoolean("ok",false);
 }
}
