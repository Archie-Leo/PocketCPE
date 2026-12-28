package io.github.archieleo.pocketcpe;

import java.util.Calendar;

/**
 * P6.0 显示策略纯逻辑（不依赖 Android，可注入测试时钟）。
 * 优先级：断电节能保护 > 夜间自动软熄屏 > 始终常亮 > 默认显示调度策略。
 */
public final class DisplayPolicy {
 private DisplayPolicy(){}

 /** 夜间自动软熄屏默认时间：每天 00:00～06:00（本地时间，左闭右开）。 */
 public static final int DEFAULT_NIGHT_START_MIN=0;
 public static final int DEFAULT_NIGHT_END_MIN=360;
 /** 夜间软熄屏下单击临时唤醒时长。 */
 public static final long NIGHT_WAKE_MS=15000L;

 /** 读取本地时间当天的分钟数（0..1439）。 */
 public static int minuteOfDay(long wallMs){
  Calendar c=Calendar.getInstance();
  c.setTimeInMillis(wallMs);
  return c.get(Calendar.HOUR_OF_DAY)*60+c.get(Calendar.MINUTE);
 }

 /** 本地分钟是否位于 [start,end) 夜间区间；支持跨午夜（start > end）。 */
 public static boolean inRange(int minute,int startMin,int endMin){
  int m=((minute%1440)+1440)%1440;
  int s=((startMin%1440)+1440)%1440;
  int e=((endMin%1440)+1440)%1440;
  if(s==e)return false;
  if(s<e)return m>=s&&m<e;
  return m>=s||m<e;
 }

 /** 夜间自动软熄屏是否处于生效时间段（独立开关）。 */
 public static boolean inNightWindow(boolean enabled,int minute,int startMin,int endMin){
  return enabled&&inRange(minute,startMin,endMin);
 }

 /** 当前是否仍处于单击临时唤醒的 15 秒窗口内（单调时钟）。 */
 public static boolean tempAwake(long nowElapsed,long wakeUntilElapsed){
  return wakeUntilElapsed>0&&nowElapsed<wakeUntilElapsed;
 }

 /**
  * 是否应处于夜间自动软熄屏状态：
  * 仅在外部供电、功能开启、处于夜间时段且不在临时唤醒窗口时启用；
  * 断电时由断电保护接管（不启用软件黑屏，交回系统）。
  */
 public static boolean shouldNightSoftSleep(boolean enabled,int minute,int startMin,int endMin,
  boolean plugged,long nowElapsed,long wakeUntilElapsed){
  if(!plugged)return false;
  if(!inNightWindow(enabled,minute,startMin,endMin))return false;
  return !tempAwake(nowElapsed,wakeUntilElapsed);
 }

 /** 夜间软熄屏状态下点击屏幕是否进入 15 秒临时唤醒（断电时不接管）。 */
 public static boolean canNightTempWake(boolean enabled,int minute,int startMin,int endMin,boolean plugged){
  return plugged&&inNightWindow(enabled,minute,startMin,endMin);
 }

 /**
  * 普通显示调度是否需要软件熄屏。
  * “始终常亮”只覆盖普通定时熄屏；夜间/断电由各自更高优先级逻辑处理。
  */
 public static boolean shouldNormalSoftSleep(PowerPolicy.ScreenMode mode,boolean alwaysOnPolicy,
  long idleMs,boolean plugged){
  PowerPolicy.ScreenMode effective=alwaysOnPolicy?PowerPolicy.ScreenMode.ALWAYS_ON:mode;
  return PowerPolicy.shouldSoftSleep(effective,idleMs,plugged);
 }

 /** 返回距离下一个夜间边界（开始或结束）的毫秒数，至少 1 秒；用于一次性定时，不做每秒轮询。 */
 public static long nextBoundaryDelayMs(long wallMs,int startMin,int endMin){
  Calendar c=Calendar.getInstance();
  c.setTimeInMillis(wallMs);
  int nowMin=c.get(Calendar.HOUR_OF_DAY)*60+c.get(Calendar.MINUTE);
  int nowSec=c.get(Calendar.SECOND);
  int nowMs=c.get(Calendar.MILLISECOND);
  long elapsedInMin=nowSec*1000L+nowMs;
  int s=((startMin%1440)+1440)%1440;
  int e=((endMin%1440)+1440)%1440;
  long toStart=((s-nowMin+1440)%1440)*60000L-elapsedInMin;
  long toEnd=((e-nowMin+1440)%1440)*60000L-elapsedInMin;
  if(toStart<=0)toStart+=24L*3600L*1000L;
  if(toEnd<=0)toEnd+=24L*3600L*1000L;
  long d=Math.min(toStart,toEnd);
  return d<1000L?1000L:d;
 }

 /** 显示策略摘要，供状态快照/诊断使用。 */
 public static String describe(boolean plugged,boolean alwaysOn,boolean nightAutoOff,boolean inNight,int minute){
  if(!plugged)return "power_save";
  if(inNightWindow(nightAutoOff,minute,DEFAULT_NIGHT_START_MIN,DEFAULT_NIGHT_END_MIN))return "night_soft_sleep";
  if(alwaysOn)return "always_on";
  return "default";
 }
}
