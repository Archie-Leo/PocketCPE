package io.github.archieleo.pocketcpe;

/** P5.1 纯逻辑测试：0~500ms 不显示进度、500ms 起按公式增长、3000ms 退出；24h 定位/30min 天气/退避/缓存期限。 */
public class P51PolicyTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}
 static void eqf(float a,float b){if(Math.abs(a-b)>0.0005f)throw new AssertionError(a+" != "+b);}

 public static void main(String[] a){
  // ---- 手势边界：0~500ms 仅记录、不显示进度；500ms 起进度从 0 开始；3000ms 退出 ----
  long[] taps={0,50,100,200,400,499};
  for(long t:taps){
   check(WallpaperGesturePolicy.isTap(t));
   check(!WallpaperGesturePolicy.isLongPressCancelled(t));
   check(!WallpaperGesturePolicy.isExitComplete(t));
   eqf(WallpaperGesturePolicy.progress(t),0f);
  }
  // 临界 500ms：不再是单击，长按确认、进度 0%
  check(!WallpaperGesturePolicy.isTap(500));
  check(WallpaperGesturePolicy.isLongPressCancelled(500));
  check(!WallpaperGesturePolicy.isExitComplete(500));
  eqf(WallpaperGesturePolicy.progress(500),0f);
  check(!WallpaperGesturePolicy.isTap(501));
  eqf(WallpaperGesturePolicy.progress(501),1f/2500f);
  // 未到 3000ms 松手：取消退出，不切图
  for(long t:new long[]{800,1500,2500,2999}){
   check(!WallpaperGesturePolicy.isTap(t));
   check(WallpaperGesturePolicy.isLongPressCancelled(t));
   check(!WallpaperGesturePolicy.isExitComplete(t));
   float exp=(t-500)/2500f;
   eqf(WallpaperGesturePolicy.progress(t),exp);
  }
  eqf(WallpaperGesturePolicy.progress(1750),0.5f); // 500 + 1250 = 总长按中点
  eqf(WallpaperGesturePolicy.progress(3000),1f);
  eqf(WallpaperGesturePolicy.progress(3001),1f);
  eqf(WallpaperGesturePolicy.progress(99999),1f);
  check(WallpaperGesturePolicy.isExitComplete(3000));
  check(!WallpaperGesturePolicy.isTap(3000));
  check(!WallpaperGesturePolicy.isLongPressCancelled(3000));
  // 常量：总长按仍为 3000ms，进度窗口 2500ms
  eq(WallpaperGesturePolicy.LONG_PRESS_MS,3000L);
  eq(WallpaperGesturePolicy.PROGRESS_DELAY_MS,500L);
  eq(WallpaperGesturePolicy.PROGRESS_SPAN_MS,2500L);

  // ---- 自动定位：24h 前台刷新 + 失败退避；手动重定位绕过退避 ----
  long hour=60L*60L*1000L,min=60L*1000L;
  check(AutoWeatherPolicy.hasValidLocation(23.0,113.1));
  check(!AutoWeatherPolicy.hasValidLocation(0,0)==false); // 0,0 坐标本身合法
  check(!AutoWeatherPolicy.hasValidLocation(91,0));
  check(!AutoWeatherPolicy.hasValidLocation(Double.NaN,113));
  long t0=1_800_000_000_000L;
  check(AutoWeatherPolicy.needsRelocate(0,t0));
  check(!AutoWeatherPolicy.needsRelocate(t0-12*hour,t0));
  check(!AutoWeatherPolicy.needsRelocate(t0-24*hour+1,t0));
  check(AutoWeatherPolicy.needsRelocate(t0-24*hour,t0));
  check(AutoWeatherPolicy.needsRelocate(t0+1000,t0)); // 时钟回拨视为需要
  eq(AutoWeatherPolicy.backoffMs(0),0L);
  eq(AutoWeatherPolicy.backoffMs(1),15*min);
  eq(AutoWeatherPolicy.backoffMs(2),1*hour);
  eq(AutoWeatherPolicy.backoffMs(3),6*hour);
  eq(AutoWeatherPolicy.backoffMs(4),24*hour);
  eq(AutoWeatherPolicy.backoffMs(9),24*hour);
  check(AutoWeatherPolicy.canAttemptLocation(t0-15*min,1,t0,false));
  check(!AutoWeatherPolicy.canAttemptLocation(t0-15*min+1,1,t0,false));
  check(AutoWeatherPolicy.canAttemptLocation(t0-15*min+1,1,t0,true)); // 手动重定位绕过退避
  check(!AutoWeatherPolicy.shouldAutoRelocate(t0-12*hour,t0-1*min,1,t0,false));
  check(AutoWeatherPolicy.shouldAutoRelocate(t0-24*hour,t0-15*min,1,t0,false));
  check(!AutoWeatherPolicy.shouldAutoRelocate(t0-24*hour,t0-5*min,1,t0,false));
  check(AutoWeatherPolicy.shouldAutoRelocate(t0-24*hour,t0-5*min,1,t0,true));

  // ---- 天气：30 分钟刷新、5 分钟失败重试、6 小时缓存合理期限 ----
  check(AutoWeatherPolicy.weatherNeedsRefresh(0,t0));
  check(!AutoWeatherPolicy.weatherNeedsRefresh(t0-30*min+1,t0));
  check(AutoWeatherPolicy.weatherNeedsRefresh(t0-30*min,t0));
  check(AutoWeatherPolicy.weatherCacheUsable(t0-6*hour,t0));
  check(!AutoWeatherPolicy.weatherCacheUsable(t0-6*hour-1,t0));
  check(!AutoWeatherPolicy.weatherCacheUsable(0,t0));
  check(!AutoWeatherPolicy.weatherCacheUsable(t0+1000,t0));
  check(!AutoWeatherPolicy.canRetryWeather(t0-5*min+1,t0,false));
  check(AutoWeatherPolicy.canRetryWeather(t0-5*min,t0,false));
  check(AutoWeatherPolicy.canRetryWeather(t0-1000,t0,true));

  // ---- 既有普通菜单 1s / 壁纸退出 3s 阈值保持 ----
  eq(UiModel.LONG_PRESS_MS,1000L);
  eq(UiModel.WALLPAPER_LONG_PRESS_MS,3000L);

  System.out.println("PASS gesture boundaries(tap<500, cancel500-2999, progress=(e-500)/2500, exit>=3000), 24h location/backoff, 30min weather/5min retry/6h cache");
 }
}
