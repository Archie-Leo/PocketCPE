package io.github.archieleo.pocketcpe;

/**
 * 常亮节能策略（纯 Java，可电脑端测试）。
 * 只在外部供电时接管窗口亮度并允许软件熄屏；外部供电中断后撤销亮度覆盖，
 * 交回系统正常熄屏。未验证的硬件能力（刷新率、充电控制等）不在此启用。
 */
public final class PowerPolicy {
 private PowerPolicy(){}

 public enum ScreenMode {
  ALWAYS_ON("常亮"),       // 外电期间持续显示，不软件熄屏
  TIMED("定时熄屏"),       // 无操作达到超时后熄屏，触摸唤醒
  ON_DEMAND("按需唤醒");   // 短窗口显示，无操作后很快熄灭；数据变化可触发唤醒

  public final String label;
  ScreenMode(String label){this.label=label;}

  public ScreenMode next(){
   ScreenMode[] v=values();
   return v[(ordinal()+1)%v.length];
  }

  public static ScreenMode parse(String name,ScreenMode fallback){
   if(name==null)return fallback;
   for(ScreenMode m:ScreenMode.values())if(m.name().equals(name))return m;
   return fallback;
  }
 }

 /** 日间/夜间基础亮度与操作时临时提升亮度（窗口亮度 0..1）。 */
 public static final float DAY_BRIGHTNESS=0.60f;
 public static final float NIGHT_BRIGHTNESS=0.12f;
 public static final float DAY_BOOST=0.90f;
 public static final float NIGHT_BOOST=0.42f;
 /** 操作后临时高亮度保持时间。 */
 public static final long BOOST_MS=8000L;
 /** 定时熄屏超时。 */
 public static final long TIMED_OFF_MS=120000L;
 /** 按需唤醒显示窗口。 */
 public static final long ON_DEMAND_MS=15000L;
 /** 系统亮度覆盖值：不覆盖。 */
 public static final float SYSTEM_DEFAULT=-1f;

 public static float baseBrightness(boolean night){
  return night?NIGHT_BRIGHTNESS:DAY_BRIGHTNESS;
 }

 public static float boostBrightness(boolean night){
  return night?NIGHT_BOOST:DAY_BOOST;
 }

 public static float baseBrightness(boolean night,float dayBase,float nightBase){
  return night?nightBase:dayBase;
 }

 /** 操作时临时提亮：在基础亮度上 +0.30，最高 1.0（默认 0.60→0.90，0.12→0.42）。 */
 public static float boostBrightness(boolean night,float dayBase,float nightBase){
  float base=baseBrightness(night,dayBase,nightBase);
  if(base==DAY_BRIGHTNESS)return DAY_BOOST;
  if(base==NIGHT_BRIGHTNESS)return NIGHT_BOOST;
  float b=base+0.30f;
  return b>1f?1f:b;
 }

 public static boolean isBoosted(long idleMs,long boostMs){
  return idleMs>=0&&idleMs<boostMs;
 }

 /** 当前屏幕模式对应的软件熄屏超时；常亮返回 -1。 */
 public static long sleepTimeout(ScreenMode mode){
  if(mode==null)return -1;
  switch(mode){
   case TIMED:return TIMED_OFF_MS;
   case ON_DEMAND:return ON_DEMAND_MS;
   default:return -1;
  }
 }

 /** 是否需要软件熄屏：只在外电时启用；常亮永不软件熄屏。 */
 public static boolean shouldSoftSleep(ScreenMode mode,long idleMs,boolean plugged){
  if(!plugged||mode==null||mode==ScreenMode.ALWAYS_ON)return false;
  long t=sleepTimeout(mode);
  return t>0&&idleMs>=t;
 }

 /** 是否应点亮唤醒（按需唤醒模式下，热点或供电变化时短暂唤醒）。 */
 public static boolean wakeOnEvent(ScreenMode mode,boolean asleep,boolean stateChanged){
  return mode==ScreenMode.ON_DEMAND&&asleep&&stateChanged;
 }

 /**
  * 计算窗口亮度覆盖值。
  * 返回 SYSTEM_DEFAULT(-1) 表示撤销覆盖，让系统按自身亮度与熄屏策略工作。
  * 外部供电中断时始终返回 SYSTEM_DEFAULT，确保系统可以正常熄屏。
  */
 public static float windowBrightness(boolean plugged,boolean asleep,boolean night,long idleMs){
  return windowBrightness(plugged,asleep,night,idleMs,DAY_BRIGHTNESS,NIGHT_BRIGHTNESS);
 }

 /** 支持可配置日间/夜间亮度（远程管理保存）的窗口亮度计算。 */
 public static float windowBrightness(boolean plugged,boolean asleep,boolean night,long idleMs,float dayBase,float nightBase){
  if(!plugged)return SYSTEM_DEFAULT;
  if(asleep)return 0f;
  return isBoosted(idleMs,BOOST_MS)?boostBrightness(night,dayBase,nightBase):baseBrightness(night,dayBase,nightBase);
 }

 /** 物理熄屏能力检测占位：应用无 DEVICE_POWER 权限，只能软件黑屏（亮度 0）。 */
 public static boolean physicalScreenOffSupported(boolean hasDevicePowerPermission){
  return hasDevicePowerPermission;
 }

 /** 是否保持屏幕唤醒（仅外电时由应用管理；断电后交回系统）。 */
 public static boolean keepScreenOn(boolean plugged){
  return plugged;
 }
}
