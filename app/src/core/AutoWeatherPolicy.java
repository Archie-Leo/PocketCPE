package io.github.archieleo.pocketcpe;

/** P5.1 自动定位/天气更新节奏与退避（纯 Java，时间注入便于测试时钟加速验证）。 */
public final class AutoWeatherPolicy {
 public static final long LOCATION_REFRESH_MS=24L*60L*60L*1000L; // 每 24 小时前台尝试重新定位
 public static final long WEATHER_REFRESH_MS=30L*60L*1000L;       // 天气每 30 分钟刷新
 public static final long WEATHER_CACHE_MAX_AGE_MS=6L*60L*60L*1000L; // 断网时可信天气缓存合理期限
 public static final long WEATHER_RETRY_MIN_MS=5L*60L*1000L;      // 天气失败最小重试间隔
 public static final long[] LOCATION_BACKOFF_MS={
  15L*60L*1000L,   // 第 1 次失败 15 分钟
  60L*60L*1000L,   // 第 2 次失败 1 小时
  6L*60L*60L*1000L,// 第 3 次失败 6 小时
  24L*60L*60L*1000L
 };

 private AutoWeatherPolicy(){}

 public static boolean hasValidLocation(double lat,double lon){
  return !Double.isNaN(lat)&&!Double.isNaN(lon)&&lat>=-90&&lat<=90&&lon>=-180&&lon<=180;
 }

 public static boolean needsRelocate(long locatedAtMs,long nowMs){
  if(locatedAtMs<=0L)return true;
  if(nowMs<locatedAtMs)return true; // 时钟回拨
  return nowMs-locatedAtMs>=LOCATION_REFRESH_MS;
 }

 public static long backoffMs(int failCount){
  if(failCount<=0)return 0L;
  int idx=failCount-1;
  if(idx>=LOCATION_BACKOFF_MS.length)idx=LOCATION_BACKOFF_MS.length-1;
  return LOCATION_BACKOFF_MS[idx];
 }

 /** 手动重新定位 / 权限刚刚授予时绕过退避；自动重试遵守指数退避。 */
 public static boolean canAttemptLocation(long lastAttemptMs,int failCount,long nowMs,boolean manual){
  if(manual)return true;
  if(lastAttemptMs<=0L)return true;
  if(nowMs<lastAttemptMs)return true;
  return nowMs-lastAttemptMs>=backoffMs(failCount);
 }

 public static boolean shouldAutoRelocate(long locatedAtMs,long lastAttemptMs,int failCount,long nowMs,boolean manual){
  if(manual)return true;
  if(failCount>0&&!canAttemptLocation(lastAttemptMs,failCount,nowMs,false))return false;
  return needsRelocate(locatedAtMs,nowMs);
 }

 public static boolean weatherNeedsRefresh(long updatedAtMs,long nowMs){
  if(updatedAtMs<=0L)return true;
  if(nowMs<updatedAtMs)return true;
  return nowMs-updatedAtMs>=WEATHER_REFRESH_MS;
 }

 public static boolean weatherCacheUsable(long updatedAtMs,long nowMs){
  if(updatedAtMs<=0L)return false;
  if(nowMs<updatedAtMs)return false;
  return nowMs-updatedAtMs<=WEATHER_CACHE_MAX_AGE_MS;
 }

 public static boolean canRetryWeather(long lastAttemptMs,long nowMs,boolean manual){
  if(manual)return true;
  if(lastAttemptMs<=0L)return true;
  if(nowMs<lastAttemptMs)return true;
  return nowMs-lastAttemptMs>=WEATHER_RETRY_MIN_MS;
 }
}
