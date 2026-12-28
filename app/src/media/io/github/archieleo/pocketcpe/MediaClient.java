package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Panel/Core/UI 访问 :media 进程的客户端封装。 */
final class MediaClient {
 private static final String AUTHORITY="io.github.archieleo.pocketcpe.media";
 private static final android.net.Uri URI=android.net.Uri.parse("content://"+AUTHORITY+"/media");

 private MediaClient(){}

 private static String callJson(Context c,String method,String arg,Bundle extras){
  try{
   Bundle b=c.getContentResolver().call(URI,method,arg,extras);
   if(b==null)return "{\"ok\":false,\"error\":\"NO_RESPONSE\"}";
   String json=b.getString("json");
   return json==null?"{\"ok\":false,\"error\":\"NO_JSON\"}":json;
  }catch(Throwable t){
   return "{\"ok\":false,\"error\":\"MEDIA_UNAVAILABLE\",\"reason\":\""+t.getClass().getSimpleName()+"\"}";
  }
 }

 static void prepare(Context c){
  try{c.startForegroundService(new Intent(c,MediaService.class).setAction("prepare"));}catch(Throwable ignored){}
 }

 static void shutdown(Context c){
  try{c.stopService(new Intent(c,MediaService.class));}catch(Throwable ignored){}
  try{c.getContentResolver().call(URI,"reset",null,null);}catch(Throwable ignored){}
 }

 static void hangupAll(Context c){
  Bundle e=new Bundle();
  callJson(c,"cmd","stop_all",e);
 }

 static String start(Context c,String mode){
  Bundle e=new Bundle();e.putString("mode",mode);
  return callJson(c,"cmd","start",e);
 }

 static String offer(Context c,String sid,String sdp){
  Bundle e=new Bundle();e.putString("sid",sid);e.putString("sdp",sdp);
  return callJson(c,"cmd","offer",e);
 }

 static String candidate(Context c,String sid,String mid,int idx,String cand){
  Bundle e=new Bundle();e.putString("sid",sid);e.putString("mid",mid);e.putInt("mLineIndex",idx);e.putString("candidate",cand);
  return callJson(c,"cmd","candidate",e);
 }

 static String poll(Context c,String sid){
  Bundle e=new Bundle();if(sid!=null)e.putString("sid",sid);
  return callJson(c,"cmd","poll",e);
 }

 static String browserDiag(Context c,String sid,String json){
  Bundle e=new Bundle();e.putString("sid",sid);e.putString("json",json);
  return callJson(c,"cmd","browserdiag",e);
 }

 static String action(Context c,String sid,String action){
  Bundle e=new Bundle();e.putString("sid",sid);e.putString("action",action);
  return callJson(c,"cmd","action",e);
 }

 static String state(Context c){
  return callJson(c,"state",null,null);
 }

 /** P6.2：主界面进程把远端视频 SurfaceView 的 Surface 传入 :media 渲染。 */
 static void setRemoteSurface(Context c,android.view.Surface surface){
  try{
   Bundle e=new Bundle();
   e.putParcelable("surface",surface);
   callJson(c,"cmd","surface",e);
  }catch(Throwable ignored){}
 }

 static void clearRemoteSurface(Context c){
  try{callJson(c,"cmd","surface_clear",new Bundle());}catch(Throwable ignored){}
 }
}
