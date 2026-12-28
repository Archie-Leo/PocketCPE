package io.github.archieleo.pocketcpe;

/** P5.0 壁纸自动轮播计时：30 分钟，自最近一次成功切换起算，单调时钟，休眠恢复单次补切，不连续补播。 */
public final class WallpaperTiming {
 public static final long INTERVAL_MS=30L*60L*1000L;

 private WallpaperTiming(){}

 public static long normalizeLast(long savedElapsed,long nowElapsed){
  if(savedElapsed<=0||savedElapsed>nowElapsed)return nowElapsed;
  return savedElapsed;
 }

 public static long elapsedSince(long lastSwitchElapsed,long nowElapsed){
  if(lastSwitchElapsed<=0)return 0;
  return Math.max(0,nowElapsed-lastSwitchElapsed);
 }

 public static long remainingMs(long lastSwitchElapsed,long nowElapsed){
  return Math.max(0,INTERVAL_MS-elapsedSince(lastSwitchElapsed,nowElapsed));
 }

 /** 到点判定；只应执行一次切换并调用 reset，避免休眠恢复后连续补播。 */
 public static boolean due(long lastSwitchElapsed,long nowElapsed){
  return lastSwitchElapsed>0&&elapsedSince(lastSwitchElapsed,nowElapsed)>=INTERVAL_MS;
 }

 /** 任何成功切换（手动单击/上下切主题/自动轮播）都以当前单调时刻重置 30 分钟。 */
 public static long reset(long nowElapsed){return nowElapsed;}

 /** 分钟 tick 调度等待时间：最多 60 秒检查一次，接近截止时精确等待。 */
 public static long nextTickDelay(long lastSwitchElapsed,long nowElapsed){
  long remain=remainingMs(lastSwitchElapsed,nowElapsed);
  if(remain<=0)return 0;
  return Math.min(60000L,remain);
 }
}
