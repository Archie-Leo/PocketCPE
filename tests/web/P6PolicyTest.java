package io.github.archieleo.pocketcpe;

import java.util.Calendar;

/**
 * P6.0 显示策略纯逻辑测试（可注入时间，不依赖 Android 设备）。
 * 覆盖：23:59 / 00:00 / 05:59 / 06:00 边界、跨午夜、15 秒临时唤醒、断电保护与优先级。
 */
public class P6PolicyTest {
 static int pass=0,fail=0;
 static void check(String name,boolean cond){
  if(cond){pass++;System.out.println("PASS "+name);}
  else{fail++;System.out.println("FAIL "+name);}
 }
 static long at(int y,int mo,int d,int h,int mi,int sec,int ms){
  Calendar c=Calendar.getInstance();
  c.set(y,mo-1,d,h,mi,sec);c.set(Calendar.MILLISECOND,ms);
  return c.getTimeInMillis();
 }
 public static void main(String[] args){
  int S=DisplayPolicy.DEFAULT_NIGHT_START_MIN,E=DisplayPolicy.DEFAULT_NIGHT_END_MIN;
  // 1) 默认 00:00～06:00 边界
  check("23:59 outside default night",!DisplayPolicy.inNightWindow(true,23*60+59,S,E));
  check("00:00 inside default night",DisplayPolicy.inNightWindow(true,0,S,E));
  check("05:59 inside default night",DisplayPolicy.inNightWindow(true,5*60+59,S,E));
  check("06:00 outside default night",!DisplayPolicy.inNightWindow(true,6*60,S,E));
  check("disabled 02:00 not active",!DisplayPolicy.inNightWindow(false,120,S,E));
  // 2) 跨午夜通用区间 22:00～06:00
  check("cross-midnight 21:59 outside",!DisplayPolicy.inRange(21*60+59,22*60,6*60));
  check("cross-midnight 22:00 inside",DisplayPolicy.inRange(22*60,22*60,6*60));
  check("cross-midnight 23:59 inside",DisplayPolicy.inRange(23*60+59,22*60,6*60));
  check("cross-midnight 00:00 inside",DisplayPolicy.inRange(0,22*60,6*60));
  check("cross-midnight 05:59 inside",DisplayPolicy.inRange(5*60+59,22*60,6*60));
  check("cross-midnight 06:00 outside",!DisplayPolicy.inRange(6*60,22*60,6*60));
  // 3) 下一次边界一次性定时（不做每秒轮询）
  check("23:59:30.500 -> 00:00 29.5s",DisplayPolicy.nextBoundaryDelayMs(at(2026,12,24,23,59,30,500),S,E)==29500L);
  check("00:00:00.000 -> 06:00 6h",DisplayPolicy.nextBoundaryDelayMs(at(2026,12,24,0,0,0,0),S,E)==6L*3600L*1000L);
  check("05:59:30.000 -> 06:00 30s",DisplayPolicy.nextBoundaryDelayMs(at(2026,12,24,5,59,30,0),S,E)==30000L);
  check("06:00:00.000 -> next 00:00 18h",DisplayPolicy.nextBoundaryDelayMs(at(2026,12,24,6,0,0,0),S,E)==18L*3600L*1000L);
  check("12:00 -> next 00:00 12h",DisplayPolicy.nextBoundaryDelayMs(at(2026,12,24,12,0,0,0),S,E)==12L*3600L*1000L);
  // 4) 夜间自动软熄屏 + 15 秒临时唤醒
  check("night sleep at 00:00 plugged",DisplayPolicy.shouldNightSoftSleep(true,0,S,E,true,1000L,0L));
  check("night sleep at 05:59 plugged",DisplayPolicy.shouldNightSoftSleep(true,5*60+59,S,E,true,1000L,0L));
  check("night sleep off at 06:00",!DisplayPolicy.shouldNightSoftSleep(true,6*60,S,E,true,1000L,0L));
  check("night sleep off at 23:59",!DisplayPolicy.shouldNightSoftSleep(true,23*60+59,S,E,true,1000L,0L));
  check("night sleep off when unplugged",!DisplayPolicy.shouldNightSoftSleep(true,2*60,S,E,false,1000L,0L));
  check("night sleep off when disabled",!DisplayPolicy.shouldNightSoftSleep(false,2*60,S,E,true,1000L,0L));
  long t0=5000L;
  long until=t0+DisplayPolicy.NIGHT_WAKE_MS;
  check("temp wake 15s constant",DisplayPolicy.NIGHT_WAKE_MS==15000L);
  check("temp awake at +0ms",DisplayPolicy.tempAwake(t0,until));
  check("temp awake at +14999ms",DisplayPolicy.tempAwake(t0+14999L,until));
  check("temp awake ends at +15000ms",!DisplayPolicy.tempAwake(t0+15000L,until));
  check("no temporary awake suppresses night sleep",!DisplayPolicy.shouldNightSoftSleep(true,2*60,S,E,true,t0+14999L,until));
  check("after 15s returns to night sleep",DisplayPolicy.shouldNightSoftSleep(true,2*60,S,E,true,t0+15000L,until));
  check("can temp wake during night plugged",DisplayPolicy.canNightTempWake(true,2*60,S,E,true));
  check("cannot temp wake outside night",!DisplayPolicy.canNightTempWake(true,6*60,S,E,true));
  check("cannot temp wake unplugged",!DisplayPolicy.canNightTempWake(true,2*60,S,E,false));
  // 5) 始终常亮 vs 默认 / 断电保护
  check("default TIMED sleeps at 120s",DisplayPolicy.shouldNormalSoftSleep(PowerPolicy.ScreenMode.TIMED,false,120000L,true));
  check("default TIMED not before 120s",!DisplayPolicy.shouldNormalSoftSleep(PowerPolicy.ScreenMode.TIMED,false,119999L,true));
  check("always-on overrides TIMED sleep",!DisplayPolicy.shouldNormalSoftSleep(PowerPolicy.ScreenMode.TIMED,true,9999999L,true));
  check("always-on not on battery",!DisplayPolicy.shouldNormalSoftSleep(PowerPolicy.ScreenMode.TIMED,true,9999999L,false));
  check("power loss disables night sleep",!DisplayPolicy.shouldNightSoftSleep(true,2*60,S,E,false,t0,0L));
  check("priority power_save",DisplayPolicy.describe(false,true,true,true,2*60).equals("power_save"));
  check("priority night_soft_sleep",DisplayPolicy.describe(true,true,true,true,2*60).equals("night_soft_sleep"));
  check("priority always_on",DisplayPolicy.describe(true,true,false,false,12*60).equals("always_on"));
  check("priority default",DisplayPolicy.describe(true,false,false,false,12*60).equals("default"));
  check("priority default despite night switch outside window",DisplayPolicy.describe(true,false,true,false,12*60).equals("default"));
  // 6) 配置独立持久化模型与 copy
  CoreSettings cs=new CoreSettings();
  check("default alwaysOn false",!cs.alwaysOnPolicy);
  check("default nightAuto false",!cs.nightAutoOff);
  check("set alwaysOn changed",cs.setAlwaysOnPolicy(true));
  check("set alwaysOn idempotent",!cs.setAlwaysOnPolicy(true));
  check("set nightAuto changed",cs.setNightAutoOff(true));
  check("set nightAuto idempotent",!cs.setNightAutoOff(true));
  cs.setBrightness(0.6f,0.12f);
  CoreSettings cp=cs.copy();
  check("copy preserves alwaysOn/nightAuto",cp.alwaysOnPolicy&&cp.nightAutoOff&&cp.dayBrightness==0.6f&&cp.nightBrightness==0.12f);
  cp.setAlwaysOnPolicy(false);
  check("copy independent",cs.alwaysOnPolicy&&!cp.alwaysOnPolicy);
  check("existing screenMode default TIMED",cs.screenMode==PowerPolicy.ScreenMode.TIMED);
  System.out.println("P6PolicyTest pass="+pass+" fail="+fail);
  if(fail>0)System.exit(1);
 }
}
