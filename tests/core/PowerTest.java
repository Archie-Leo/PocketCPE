package io.github.archieleo.pocketcpe;

import java.util.HashMap;
import java.util.Map;

/** P3.1 电源策略、开关快照、模式扩展接口的电脑端纯 Java 测试。 */
public class PowerTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}

 static class Store implements ModePolicy.Store {
  Map<String,Boolean> m=new HashMap<>();
  boolean ok=true;
  public boolean getBoolean(String k,boolean d){return m.getOrDefault(k,d);}
  public boolean putBoolean(String k,boolean v){if(!ok)return false;m.put(k,v);return true;}
 }
 static class Flag implements ToggleSnapshot.Adapter {
  final String key; boolean allowed=true; boolean value; int writes; boolean cpe=false;
  Flag(String key,boolean value){this.key=key;this.value=value;}
  public String key(){return key;}
  public boolean canRead(){return allowed;}
  public boolean canWrite(){return allowed;}
  public boolean get(){return value;}
  public void set(boolean v){value=v;writes++;}
  public boolean cpeValue(){return cpe;}
 }

 public static void main(String[] a){
  // ---- 常亮节能策略 ----
  eq(PowerPolicy.ScreenMode.TIMED.label,"定时熄屏");
  eq(PowerPolicy.ScreenMode.ALWAYS_ON.next(),PowerPolicy.ScreenMode.TIMED);
  eq(PowerPolicy.ScreenMode.TIMED.next(),PowerPolicy.ScreenMode.ON_DEMAND);
  eq(PowerPolicy.ScreenMode.ON_DEMAND.next(),PowerPolicy.ScreenMode.ALWAYS_ON);
  eq(PowerPolicy.ScreenMode.parse("ON_DEMAND",PowerPolicy.ScreenMode.TIMED),PowerPolicy.ScreenMode.ON_DEMAND);
  eq(PowerPolicy.ScreenMode.parse("bad",PowerPolicy.ScreenMode.TIMED),PowerPolicy.ScreenMode.TIMED);

  check(PowerPolicy.baseBrightness(false)==PowerPolicy.DAY_BRIGHTNESS);
  check(PowerPolicy.baseBrightness(true)==PowerPolicy.NIGHT_BRIGHTNESS);
  check(PowerPolicy.boostBrightness(false)>PowerPolicy.baseBrightness(false));
  check(PowerPolicy.boostBrightness(true)>PowerPolicy.baseBrightness(true));
  check(PowerPolicy.boostBrightness(true)<PowerPolicy.boostBrightness(false));

  // 外电：无操作有基础亮度，操作后临时提高，超时后回落
  check(PowerPolicy.windowBrightness(true,false,false,0)==PowerPolicy.DAY_BOOST);
  check(PowerPolicy.windowBrightness(true,false,false,PowerPolicy.BOOST_MS-1)==PowerPolicy.DAY_BOOST);
  check(PowerPolicy.windowBrightness(true,false,false,PowerPolicy.BOOST_MS)==PowerPolicy.DAY_BRIGHTNESS);
  check(PowerPolicy.windowBrightness(true,false,true,0)==PowerPolicy.NIGHT_BOOST);
  check(PowerPolicy.windowBrightness(true,false,true,PowerPolicy.BOOST_MS)==PowerPolicy.NIGHT_BRIGHTNESS);
  check(PowerPolicy.windowBrightness(true,true,false,0)==0f);
  // 外电中断：撤销覆盖，交回系统正常熄屏
  check(PowerPolicy.windowBrightness(false,false,false,0)==PowerPolicy.SYSTEM_DEFAULT);
  check(PowerPolicy.windowBrightness(false,true,true,0)==PowerPolicy.SYSTEM_DEFAULT);
  check(PowerPolicy.windowBrightness(false,false,false,0)==-1f);
  check(!PowerPolicy.keepScreenOn(false)&&PowerPolicy.keepScreenOn(true));

  // 屏幕模式：常亮不软熄屏；定时 120s；按需 15s；断电不软熄屏
  eq(PowerPolicy.sleepTimeout(PowerPolicy.ScreenMode.ALWAYS_ON),-1L);
  eq(PowerPolicy.sleepTimeout(PowerPolicy.ScreenMode.TIMED),PowerPolicy.TIMED_OFF_MS);
  eq(PowerPolicy.sleepTimeout(PowerPolicy.ScreenMode.ON_DEMAND),PowerPolicy.ON_DEMAND_MS);
  check(!PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.ALWAYS_ON,99999999L,true));
  check(!PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.TIMED,119999L,true));
  check(PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.TIMED,120000L,true));
  check(!PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.TIMED,99999999L,false));
  check(!PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.ON_DEMAND,14999L,true));
  check(PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.ON_DEMAND,15000L,true));
  check(!PowerPolicy.shouldSoftSleep(PowerPolicy.ScreenMode.ON_DEMAND,99999999L,false));
  check(PowerPolicy.wakeOnEvent(PowerPolicy.ScreenMode.ON_DEMAND,true,true));
  check(!PowerPolicy.wakeOnEvent(PowerPolicy.ScreenMode.ON_DEMAND,false,true));
  check(!PowerPolicy.wakeOnEvent(PowerPolicy.ScreenMode.TIMED,true,true));

  // ---- 开关快照 ----
  Store s=new Store();Flag f=new Flag("wifi_scan",true);
  eq(ToggleSnapshot.apply(s,f,false),ToggleSnapshot.Result.APPLIED);
  check(!f.value&&ToggleSnapshot.pending(s,f)&&s.getBoolean("snap.saved.wifi_scan",false));
  eq(ToggleSnapshot.restore(s,f),ToggleSnapshot.Result.APPLIED);
  check(f.value&&!ToggleSnapshot.pending(s,f));
  eq(ToggleSnapshot.restore(s,f),ToggleSnapshot.Result.NO_CHANGE);
  // 权限不足：不落快照、不写入、返回 DEGRADED
  f.allowed=false;
  eq(ToggleSnapshot.apply(s,f,false),ToggleSnapshot.Result.DEGRADED);
  check(f.value&&!ToggleSnapshot.pending(s,f));
  f.allowed=true;
  // 原值等于目标值：不写入但记录快照，仍可恢复
  Flag off=new Flag("rotation",false);int before=off.writes;
  eq(ToggleSnapshot.apply(s,off,false),ToggleSnapshot.Result.NO_CHANGE);
  check(off.writes==before&&ToggleSnapshot.pending(s,off));
  eq(ToggleSnapshot.restore(s,off),ToggleSnapshot.Result.APPLIED);
  // 存储失败
  Store bad=new Store();bad.ok=false;
  eq(ToggleSnapshot.apply(bad,new Flag("x",true),false),ToggleSnapshot.Result.FAILED);

  // 模式策略：额外开关项随进随出
  Store ms=new Store();
  final boolean[] sync={true};
  ModePolicy.Settings settings=new ModePolicy.Settings(){
   public boolean canRead(){return true;} public boolean canWrite(){return true;}
   public boolean getSync(){return sync[0];} public void setSync(boolean v){sync[0]=v;}
  };
  Flag extra=new Flag("extra_toggle",true);extra.cpe=false;
  ModePolicy mp=new ModePolicy(ms,settings,extra);
  eq(mp.enter(true),ModePolicy.Result.APPLIED);
  check(!sync[0]&&!extra.value&&mp.snapshotPending());
  eq(mp.exit(),ModePolicy.Result.APPLIED);
  check(sync[0]&&extra.value&&!mp.snapshotPending());
  // 旧构造函数兼容：仅同步快照
  Store ms2=new Store();
  ModePolicy old=new ModePolicy(ms2,new ModePolicy.Settings(){
   public boolean canRead(){return true;} public boolean canWrite(){return true;}
   public boolean getSync(){return true;} public void setSync(boolean v){}
  });
  eq(old.enter(false),ModePolicy.Result.APPLIED);

  // ---- 预留扩展接口默认全部关闭 ----
  ModeExtensions.Registry r=new ModeExtensions.Registry();
  check(!r.anySupported());
  check(!r.backgroundApps.supported()&&!r.backgroundApps.restrict()&&!r.backgroundApps.restore());
  check(!r.wirelessModules.supported()&&!r.wirelessModules.disableUnused()&&!r.wirelessModules.restore());
  check(!r.displayRefresh.supported()&&!r.displayRefresh.lower()&&!r.displayRefresh.restore());
  check(!r.chargingControl.supported());
  BatteryPolicy.Decision d=r.chargingControl.evaluate(new BatteryPolicy.Reading(80,30,BatteryPolicy.Power.EXTERNAL),60,80);
  check(!d.supported);

  System.out.println("PASS power modes, day/night brightness, boost, unplug fallback, snapshot apply/restore/degrade/fail, mode extensions default-off");
 }
}
