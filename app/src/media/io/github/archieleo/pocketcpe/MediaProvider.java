package io.github.archieleo.pocketcpe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * :media 进程的跨进程入口（exported=false，同 UID）：仅转发会话命令，不提供音视频数据落盘或录制。
 */
public class MediaProvider extends ContentProvider {
 static final String AUTHORITY="io.github.archieleo.pocketcpe.media";
 static final Uri URI=Uri.parse("content://"+AUTHORITY+"/media");

 @Override public boolean onCreate(){return true;}

 @Override public Bundle call(String method,String arg,Bundle extras){
  Context c=getContext();
  if("cmd".equals(method)){
   return MediaService.runCommand(c,arg,extras);
  }
  if("state".equals(method)){
   return MediaService.runCommand(c,"state",null);
  }
  if("reset".equals(method)){
   Bundle b=new Bundle();b.putString("json","{\"ok\":true}");return b;
  }
  Bundle b=new Bundle();
  b.putString("json","{\"ok\":false,\"error\":\"UNKNOWN_METHOD\"}");
  return b;
 }

 @Override public Cursor query(Uri uri,String[] p,String s,String[] a,String o){return null;}
 @Override public String getType(Uri uri){return null;}
 @Override public Uri insert(Uri uri,ContentValues v){return null;}
 @Override public int delete(Uri uri,String s,String[] a){return 0;}
 @Override public int update(Uri uri,ContentValues v,String s,String[] a){return 0;}
}
