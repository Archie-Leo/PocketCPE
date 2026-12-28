package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * P5.1 壁纸天气：使用 Core 的“生效位置”（自动定位或手动城市）；
 * 30 分钟低频刷新、失败最小 5 分钟重试、本地缓存最长可信 6 小时；未获取有效位置/无缓存时显示“天气暂缺”，绝不伪造天气。
 */
final class WeatherRepository {
 static final String TAG="PocketCPE-Weather";
 static final long REFRESH_MS=AutoWeatherPolicy.WEATHER_REFRESH_MS;
 static final long RETRY_MIN_MS=AutoWeatherPolicy.WEATHER_RETRY_MIN_MS;
 static final long CACHE_MAX_AGE_MS=AutoWeatherPolicy.WEATHER_CACHE_MAX_AGE_MS;

 static final class Data {
  boolean configured;
  boolean hasData;
  String text=WallpaperText.weatherMissing();
  String icon="";
  double tempC=Double.NaN;
  int code=-1;
  int isDay=1;
  long updatedAt=0;
  long lastAttemptAt=0;
  String error="";
  String place="";
 }

 interface Listener { void onWeather(Data data); }

 private final Context app;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final ExecutorService exec=Executors.newSingleThreadExecutor();
 private final SharedPreferences prefs;
 private final Listener listener;
 private boolean closed,fetching,forceAfter;
 private boolean active;
 private double lat,lon;
 private String place="";
 private long lastAttemptElapsed=0,lastAttemptWall=0;
 private Data current=new Data();

 WeatherRepository(Context c,Listener l){
  app=c.getApplicationContext();
  prefs=app.getSharedPreferences("p5_weather",Context.MODE_PRIVATE);
  listener=l;
 }

 Data data(){return current;}

 private Data unavailable(String error){
  Data d=new Data();d.configured=active;d.hasData=false;d.text=WallpaperText.weatherMissing();d.icon="";d.error=error==null?"":error;
  return d;
 }

 /** 由 Core 状态同步生效位置（自动定位或手动城市）；坐标变化时重建缓存并立即尝试刷新天气。 */
 void setEffectiveLocation(boolean available,double newLat,double newLon,String newPlace){
  if(closed)return;
  String p=newPlace==null?"":newPlace;
  boolean coordChanged=available!=active||Math.abs(newLat-lat)>1e-6||Math.abs(newLon-lon)>1e-6;
  if(!available){
   if(!active&&!coordChanged)return;
   active=false;
   current=unavailable("尚未获取有效位置");
   notifyListener();
   return;
  }
  active=available;lat=newLat;lon=newLon;place=p;
  if(coordChanged){
   lastAttemptElapsed=0; // 新位置不受旧位置失败退避影响
   current=unavailable("");
   loadCache();
   notifyListener();
  }
  maybeRefresh();
 }

 private boolean coordMatchesCache(){
  long latBits=prefs.getLong("cache_lat_bits",Long.MIN_VALUE),lonBits=prefs.getLong("cache_lon_bits",Long.MIN_VALUE);
  return latBits==Double.doubleToLongBits(lat)&&lonBits==Double.doubleToLongBits(lon);
 }

 private void loadCache(){
  current=new Data();
  current.configured=active;
  current.place=place;
  if(!active)return;
  if(!coordMatchesCache())return;
  int code=prefs.getInt("cache_code",-1);
  double temp=Double.longBitsToDouble(prefs.getLong("cache_temp_bits",Double.doubleToLongBits(Double.NaN)));
  int isDay=prefs.getInt("cache_is_day",1);
  long at=prefs.getLong("cache_at",0L);
  if(!WeatherModel.isValidCode(code)||Double.isNaN(temp)||at<=0)return;
  current.code=code;current.tempC=temp;current.isDay=isDay;current.updatedAt=at;
  long now=System.currentTimeMillis();
  if(AutoWeatherPolicy.weatherCacheUsable(at,now)){
   current.hasData=true;current.text=WeatherModel.text(code,temp);current.icon=WeatherModel.iconType(code,isDay);
  }else{
   current.hasData=false;current.text=WallpaperText.weatherMissing();current.icon="";
   current.error="天气缓存已过期（超过 6 小时），等待刷新";
  }
 }

 /** 兼容方法（P5.0 调用）；新逻辑由 setEffectiveLocation 驱动。 */
 void setConfig(boolean configured,double newLat,double newLon,String newPlace){
  if(!configured){
   active=false;current=unavailable("尚未获取有效位置");notifyListener();return;
  }
  setEffectiveLocation(true,newLat,newLon,newPlace);
 }

 void maybeRefresh(){
  if(closed||!active||fetching)return;
  long nowWall=System.currentTimeMillis();
  if(current.hasData&&current.updatedAt>0&&AutoWeatherPolicy.weatherCacheUsable(current.updatedAt,nowWall)
   &&!AutoWeatherPolicy.weatherNeedsRefresh(current.updatedAt,nowWall))return;
  if(!current.hasData&&current.updatedAt>0&&!AutoWeatherPolicy.weatherCacheUsable(current.updatedAt,nowWall)
   &&!"天气缓存已过期（超过 6 小时），等待刷新".equals(current.error)){
   String prev=current.error;
   current=unavailable("天气缓存已过期（超过 6 小时），等待刷新");
   notifyListener();
  }
  long nowElapsed=SystemClock.elapsedRealtime();
  if(!AutoWeatherPolicy.canRetryWeather(lastAttemptElapsed,nowElapsed,false))return;
  fetch(false);
 }

 /** 手动刷新：前台触发，忽略 30 分钟缓存与失败退避。 */
 boolean forceRefresh(){
  if(closed)return false;
  if(!active){
   current=unavailable("尚未获取有效位置，无法刷新天气");current.configured=false;notifyListener();return false;
  }
  if(fetching){forceAfter=true;return true;}
  fetch(true);
  return true;
 }

 private void fetch(final boolean manual){
  fetching=true;
  lastAttemptElapsed=0;
  final long attemptWall=System.currentTimeMillis();
  Log.i(TAG,"fetch start manual="+manual+" lat="+lat+" lon="+lon+" prevUpdatedAt="+current.updatedAt);
  final double flat=lat,flon=lon;
  final String fplace=place;
  exec.execute(()->{
   Data got=null;String err="";
   try{
    String url=String.format(Locale.ROOT,"https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,is_day&timezone=auto",flat,flon);
    HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
    conn.setConnectTimeout(5000);conn.setReadTimeout(6000);conn.setRequestMethod("GET");
    conn.setRequestProperty("Accept","application/json");conn.setRequestProperty("User-Agent","PocketCPE/5.1");
    try{
     int http=conn.getResponseCode();
     if(http!=200){err="天气服务返回 HTTP "+http;}
     else{
      StringBuilder sb=new StringBuilder();
      try(InputStream in=conn.getInputStream();BufferedReader br=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8))){
       String line;while((line=br.readLine())!=null)sb.append(line);
      }
      JSONObject root=new JSONObject(sb.toString());
      JSONObject cur=root.optJSONObject("current");
      if(cur==null)err="天气数据缺少 current 字段";
      else{
       double temp=cur.optDouble("temperature_2m",Double.NaN);
       int wc=cur.optInt("weather_code",-1);
       int isDay=cur.optInt("is_day",1);
       if(!WeatherModel.isValidCode(wc))err="天气码无效/未知（"+wc+"）";
       else if(Double.isNaN(temp)||temp<=-100||temp>=100)err="气温数据无效";
       else{
        Data d=new Data();
        d.configured=true;d.hasData=true;d.code=wc;d.tempC=temp;d.isDay=isDay;d.updatedAt=System.currentTimeMillis();
        d.text=WeatherModel.text(wc,temp);d.icon=WeatherModel.iconType(wc,isDay);d.place=fplace;
        got=d;
       }
      }
     }
    }finally{conn.disconnect();}
   }catch(SocketTimeoutException te){err="天气服务请求超时（连接 5s / 读取 6s）";}
   catch(UnknownHostException ue){err="无法解析天气服务域名（网络不可用）";}
   catch(Throwable t){err="天气请求失败："+t.getClass().getSimpleName()+(t.getMessage()!=null?(" "+t.getMessage()):"");}

   final Data result=got;final String ferr=err;
   main.post(()->{
    if(closed)return;
    fetching=false;
    lastAttemptWall=System.currentTimeMillis();
    if(result!=null){
     Log.i(TAG,"fetch success text="+result.text+" code="+result.code+" temp="+result.tempC);
     current=result;
     current.lastAttemptAt=lastAttemptWall;
     lastAttemptElapsed=0; // 仅失败计入退避；成功不受 5 分钟重试限制
     prefs.edit()
      .putInt("cache_code",result.code)
      .putLong("cache_temp_bits",Double.doubleToLongBits(result.tempC))
      .putInt("cache_is_day",result.isDay)
      .putLong("cache_at",result.updatedAt)
      .putLong("cache_lat_bits",Double.doubleToLongBits(flat))
      .putLong("cache_lon_bits",Double.doubleToLongBits(flon))
      .putString("cache_place",fplace).commit();
     notifyListener();
    }else{
     lastAttemptElapsed=SystemClock.elapsedRealtime(); // 失败退避起点
     Log.i(TAG,"fetch failure error="+ferr);
     Data d=new Data();
     d.configured=true;d.place=fplace;d.lastAttemptAt=lastAttemptWall;d.error=ferr;
     // 合理期限（6 小时）内保留上一次可信缓存；超期/无缓存则暂缺
     long now=System.currentTimeMillis();
     long prevAt=Math.max(current.updatedAt,coordMatchesCache()?prefs.getLong("cache_at",0L):0L);
     if(prevAt>0&&AutoWeatherPolicy.weatherCacheUsable(prevAt,now)){
      d.hasData=current.hasData;d.code=current.code;d.tempC=current.tempC;d.isDay=current.isDay;d.updatedAt=prevAt;
      if(current.hasData){d.text=current.text;d.icon=current.icon;}
      else{
       // 内存无数据但磁盘有有效缓存时从磁盘恢复
       int code=prefs.getInt("cache_code",-1);
       double temp=Double.longBitsToDouble(prefs.getLong("cache_temp_bits",Double.doubleToLongBits(Double.NaN)));
       int isDay=prefs.getInt("cache_is_day",1);
       if(WeatherModel.isValidCode(code)&&!Double.isNaN(temp)){
        d.hasData=true;d.code=code;d.tempC=temp;d.isDay=isDay;d.text=WeatherModel.text(code,temp);d.icon=WeatherModel.iconType(code,isDay);
       }
      }
     }else{
      d.hasData=false;d.text=WallpaperText.weatherMissing();d.icon="";d.updatedAt=prevAt;
      if(prevAt>0)d.error="天气缓存已过期（超过 6 小时）；"+ferr;
     }
     current=d;
     notifyListener();
    }
    if(forceAfter&&!closed){forceAfter=false;if(active){
     // 强制刷新期间再次请求：启动一次立即刷新
     fetching=false;fetch(true);
    }}
   });
  });
 }

 private void notifyListener(){
  if(closed||listener==null)return;
  final Data d=new Data();
  Data s=current;
  d.configured=s.configured;d.hasData=s.hasData;d.text=s.text;d.icon=s.icon;d.tempC=s.tempC;d.code=s.code;d.isDay=s.isDay;d.updatedAt=s.updatedAt;d.lastAttemptAt=s.lastAttemptAt;d.error=s.error;d.place=s.place;
  listener.onWeather(d);
 }

 void close(){
  closed=true;
  exec.shutdownNow();
  main.removeCallbacksAndMessages(null);
 }
}
