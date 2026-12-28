package io.github.archieleo.pocketcpe;

/** 核心进程统一持有的显示/屏幕配置（纯 Java，可持久化与电脑端测试）。 */
public final class CoreSettings {
 public PowerPolicy.ScreenMode screenMode=PowerPolicy.ScreenMode.TIMED;
 public boolean night=false;
 public float dayBrightness=PowerPolicy.DAY_BRIGHTNESS;
 public float nightBrightness=PowerPolicy.NIGHT_BRIGHTNESS;
 /** P6.0：独立于既有 screenMode/夜间亮度的亮屏策略与夜间自动软熄屏开关。 */
 public boolean alwaysOnPolicy=false;
 public boolean nightAutoOff=false;

 public static float clampBrightness(float v,float fallback){
  if(Float.isNaN(v))return fallback;
  if(v<0f)return 0f;
  if(v>1f)return 1f;
  return v;
 }

 public boolean setScreenMode(String name){
  PowerPolicy.ScreenMode m=PowerPolicy.ScreenMode.parse(name,null);
  if(m==null||m==screenMode)return false;
  screenMode=m;return true;
 }

 public boolean setNight(boolean v){
  if(v==night)return false;
  night=v;return true;
 }

 public boolean setBrightness(float day,float nightValue){
  float d=clampBrightness(day,dayBrightness);
  float n=clampBrightness(nightValue,nightBrightness);
  if(d==dayBrightness&&n==nightBrightness)return false;
  dayBrightness=d;nightBrightness=n;return true;
 }

 public boolean setAlwaysOnPolicy(boolean v){
  if(v==alwaysOnPolicy)return false;
  alwaysOnPolicy=v;return true;
 }

 public boolean setNightAutoOff(boolean v){
  if(v==nightAutoOff)return false;
  nightAutoOff=v;return true;
 }

 public CoreSettings copy(){
  CoreSettings s=new CoreSettings();
  s.screenMode=screenMode;s.night=night;s.dayBrightness=dayBrightness;s.nightBrightness=nightBrightness;
  s.alwaysOnPolicy=alwaysOnPolicy;s.nightAutoOff=nightAutoOff;
  return s;
 }
}
