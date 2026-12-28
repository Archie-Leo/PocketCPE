package io.github.archieleo.pocketcpe;

import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.TrafficStats;
import android.os.Build;
import android.os.SystemClock;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;
import java.util.Calendar;
import java.util.Collection;

/**
 * 读取设备真实状态，所有字段带能力检测。
 * 读取失败时保留为未知（-1 / NaN / 空串），由界面隐藏或降级，不伪造数值。
 */
final class DeviceData {
 int batteryLevel=-1;
 float temperature=Float.NaN;
 boolean plugged;
 int apState=-1;
 int clients=-1;
 String carrier="";
 String netType="";
 int signalLevel=-1;
 double downMbps=Double.NaN,upMbps=Double.NaN;
 long usedBytes=-1,todayBytes=-1;
 double planGb=-1;
 long planStart;
 String planDate="";

 private long lastRx=-1,lastTx=-1,lastSpeedMs;

 void refreshBattery(Context c){
  Intent b=c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
  if(b==null){batteryLevel=-1;temperature=Float.NaN;plugged=false;return;}
  batteryLevel=b.getIntExtra("level",-1);
  int t=b.getIntExtra("temperature",Integer.MIN_VALUE);
  temperature=t==Integer.MIN_VALUE?Float.NaN:t/10f;
  plugged=b.getIntExtra("plugged",0)!=0;
 }

 void refreshHotspot(Context c){
  try{
   Object w=c.getSystemService(Context.WIFI_SERVICE);
   apState=(Integer)w.getClass().getMethod("getWifiApState").invoke(w);
  }catch(Throwable e){apState=-1;}
  clients=apState==13?readClients(c):-1;
 }

 /** 尝试读取热点已连接客户端数量；系统未开放该能力时返回 -1。 */
 static int readClients(Context c){
  try{
   Object w=c.getSystemService(Context.WIFI_SERVICE);
   String[] names={"getWifiApStaList","getWifiApClients"};
   for(String name:names){
    try{
     Method m=w.getClass().getMethod(name);
     Object r=m.invoke(w);
     if(r instanceof int[])return ((int[])r).length;
     if(r instanceof Collection)return ((Collection)r).size();
    }catch(Throwable ignored){}
   }
  }catch(Throwable ignored){}
  return -1;
 }

 void refreshTelephony(Context c){
  TelephonyManager tm=(TelephonyManager)c.getSystemService(Context.TELEPHONY_SERVICE);
  if(tm==null){carrier="";netType="";signalLevel=-1;return;}
  try{
   String name=tm.getNetworkOperatorName();
   carrier=name==null?"":name;
  }catch(Throwable e){carrier="";}
  int type=TelephonyManager.NETWORK_TYPE_UNKNOWN;
  try{type=tm.getDataNetworkType();}catch(Throwable e){try{type=tm.getNetworkType();}catch(Throwable ignored){}}
  netType=UiModel.netTypeName(type);
  signalLevel=-1;
  if(Build.VERSION.SDK_INT>=28){
   try{
    SignalStrength ss=tm.getSignalStrength();
    if(ss!=null)signalLevel=UiModel.signalLevel(ss.getLevel());
   }catch(Throwable ignored){}
  }
 }

 /** 界面可见数据指纹：仅当字段变化时才重绘静态页面。 */
 long stamp(){
  long h=17;
  h=h*31+batteryLevel;
  h=h*31+Float.floatToIntBits(temperature);
  h=h*31+(plugged?1:0);
  h=h*31+apState;
  h=h*31+clients;
  h=h*31+(carrier==null?0:carrier.hashCode());
  h=h*31+(netType==null?0:netType.hashCode());
  h=h*31+signalLevel;
  h=h*31+speedBucket(downMbps);
  h=h*31+speedBucket(upMbps);
  h=h*31+usedBytes;
  h=h*31+todayBytes;
  h=h*31+Double.hashCode(planGb);
  h=h*31+(planDate==null?0:planDate.hashCode());
  return h;
 }

 private static long speedBucket(double v){
  if(Double.isNaN(v)||v<0)return -1;
  return Math.round(v*100);
 }

 /** 重置速率采样，重新进入网络页时避免把暂停期间的字节差当成瞬时速率。 */
 void resetSpeed(){
  lastRx=-1;lastTx=-1;lastSpeedMs=0;
  downMbps=Double.NaN;upMbps=Double.NaN;
 }

 /** 采样移动数据实时速率，仅返回两个字段；首次采样返回 NaN。 */
 void sampleSpeed(){
  long now=SystemClock.elapsedRealtime();
  long rx=TrafficStats.getMobileRxBytes(),tx=TrafficStats.getMobileTxBytes();
  if(lastRx>=0&&rx>=lastRx&&tx>=lastTx&&now>lastSpeedMs){
   double ms=now-lastSpeedMs;
   downMbps=(rx-lastRx)*8.0/ms/1000.0;
   upMbps=(tx-lastTx)*8.0/ms/1000.0;
  }
  lastRx=rx;lastTx=tx;lastSpeedMs=now;
 }

 /** 流量统计：planGb/planStart/planDate 由核心进程统一状态注入（UI 不直接读跨进程偏好）。 */
 void refreshTraffic(Context c){
  long now=System.currentTimeMillis();
  Calendar cal=Calendar.getInstance();
  cal.set(Calendar.DAY_OF_MONTH,1);cal.set(Calendar.HOUR_OF_DAY,0);cal.set(Calendar.MINUTE,0);cal.set(Calendar.SECOND,0);cal.set(Calendar.MILLISECOND,0);
  long monthStart=cal.getTimeInMillis();
  long start=planStart>0?planStart:monthStart;
  if(start>now)start=monthStart;
  NetworkStatsManager nsm=(NetworkStatsManager)c.getSystemService(Context.NETWORK_STATS_SERVICE);
  usedBytes=-1;todayBytes=-1;
  if(nsm!=null){
   try{
    NetworkStats.Bucket b=nsm.querySummaryForDevice(0,null,start,now);
    usedBytes=b.getRxBytes()+b.getTxBytes();
   }catch(Throwable ignored){}
   cal.setTimeInMillis(now);
   cal.set(Calendar.HOUR_OF_DAY,0);cal.set(Calendar.MINUTE,0);cal.set(Calendar.SECOND,0);cal.set(Calendar.MILLISECOND,0);
   try{
    NetworkStats.Bucket t=nsm.querySummaryForDevice(0,null,cal.getTimeInMillis(),now);
    todayBytes=t.getRxBytes()+t.getTxBytes();
   }catch(Throwable ignored){}
  }
 }
}
