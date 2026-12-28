package io.github.archieleo.pocketcpe;

import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 核心进程（:core）统一状态：模式、显示配置、套餐、热点用户意愿、网络守护状态与滚动日志。
 * 仅由 :core 进程（Guard / Panel / CoreProvider）持有和写入；UI 进程通过 CoreProvider 访问。
 */
final class Core {
 static final String TAG="RedmiCPE-Core";
 static final long MAX_LOG_BYTES=128*1024L;
 static final String[] RESTRICTED_APPS={"com.netease.edu.ucmooc","com.netease.cloudmusic"};

 private static Core INSTANCE;

 final Context app,de;
 final SharedPreferences uiPrefs,planPrefs,corePrefs;
 final AndroidMode mode;
 final ChargeManager charge;
 final CoreSettings settings=new CoreSettings();
 private volatile NetMonitor net;
 private volatile String mediaStateJson="{\"state\":\"DISABLED\"}";
 private volatile long mediaUpdatedAt;
 private volatile String lastMediaLogged="";
 private final Object logLock=new Object();

 static synchronized Core get(Context c){
  if(INSTANCE==null)INSTANCE=new Core(c.getApplicationContext());
  return INSTANCE;
 }

 private Core(Context c){
  app=c;
  de=c.createDeviceProtectedStorageContext();
  uiPrefs=de.getSharedPreferences("cpe_ui",Context.MODE_PRIVATE);
  planPrefs=de.getSharedPreferences("plan",Context.MODE_PRIVATE);
  corePrefs=de.getSharedPreferences("cpe_core",Context.MODE_PRIVATE);
  mode=new AndroidMode(c);
  loadSettings();
  migrateWeatherPrefs();
  if(!mode.active()&&corePrefs.getBoolean("snap_display_saved",false))restoreDisplaySnapshot();
  ChargeManager cm=null;
  try{
   cm=new ChargeManager(c,mode.active(),new ChargeManager.Listener(){
    public void onLog(String msg){Core.this.log(msg);}
   });
  }catch(Throwable t){
   log("charge manager unavailable "+t.getClass().getSimpleName());
  }
  charge=cm;
 }

 /** P5.1 迁移：已有手动天气配置保留为 manual；否则默认 auto 自动定位。 */
 private void migrateWeatherPrefs(){
  if(corePrefs.contains(WP_W_MODE))return;
  boolean manual=corePrefs.getBoolean(WP_W_CONFIGURED,false)
   &&AutoWeatherPolicy.hasValidLocation(corePrefs.getFloat(WP_W_LAT,0f),corePrefs.getFloat(WP_W_LON,0f));
  corePrefs.edit().putString(WP_W_MODE,manual?"manual":"auto").commit();
  log("wallpaper weather migrated mode="+(manual?"manual":"auto"));
 }

 void attachNetMonitor(NetMonitor m){net=m;}
 NetMonitor netMonitor(){return net;}

 // ---------- 统一显示设置 ----------
 static final String ACTION_DISPLAY_CONFIG="io.github.archieleo.pocketcpe.action.DISPLAY_CONFIG";

 private void loadSettings(){
  settings.setScreenMode(uiPrefs.getString("screenMode",PowerPolicy.ScreenMode.TIMED.name()));
  settings.night=uiPrefs.getBoolean("night",false);
  settings.dayBrightness=CoreSettings.clampBrightness(uiPrefs.getFloat("dayBrightness",PowerPolicy.DAY_BRIGHTNESS),PowerPolicy.DAY_BRIGHTNESS);
  settings.nightBrightness=CoreSettings.clampBrightness(uiPrefs.getFloat("nightBrightness",PowerPolicy.NIGHT_BRIGHTNESS),PowerPolicy.NIGHT_BRIGHTNESS);
  settings.alwaysOnPolicy=uiPrefs.getBoolean("alwaysOnPolicy",false);
  settings.nightAutoOff=uiPrefs.getBoolean("nightAutoOff",false);
 }

 private void saveSettings(){
  uiPrefs.edit()
   .putString("screenMode",settings.screenMode.name())
   .putBoolean("night",settings.night)
   .putFloat("dayBrightness",settings.dayBrightness)
   .putFloat("nightBrightness",settings.nightBrightness)
   .putBoolean("alwaysOnPolicy",settings.alwaysOnPolicy)
   .putBoolean("nightAutoOff",settings.nightAutoOff)
   .commit();
 }

 private void broadcastDisplayConfig(){
  try{app.sendBroadcast(new Intent(ACTION_DISPLAY_CONFIG).setPackage(app.getPackageName()));}catch(Throwable ignored){}
 }

 /** 兼容旧调用：仅更新屏幕模式/夜间亮度/亮度。 */
 synchronized String updateDisplay(String screenMode,Boolean night,Float dayB,Float nightB){
  return updateDisplayFull(screenMode,night,dayB,nightB,null,null);
 }

 /** P6.0：统一更新显示设置（含亮屏策略与夜间自动软熄屏），持久化并通知 UI 立即重算。 */
 synchronized String updateDisplayFull(String screenMode,Boolean night,Float dayB,Float nightB,Boolean alwaysOn,Boolean nightAutoOff){
  boolean changed=false;
  if(screenMode!=null&&settings.setScreenMode(screenMode))changed=true;
  if(night!=null&&settings.setNight(night))changed=true;
  if(dayB!=null||nightB!=null){
   float d=dayB==null?settings.dayBrightness:dayB;
   float n=nightB==null?settings.nightBrightness:nightB;
   if(settings.setBrightness(d,n))changed=true;
  }
  if(alwaysOn!=null&&settings.setAlwaysOnPolicy(alwaysOn))changed=true;
  if(nightAutoOff!=null&&settings.setNightAutoOff(nightAutoOff))changed=true;
  if(changed){
   saveSettings();
   log("display changed mode="+settings.screenMode+" night="+settings.night+" day="+settings.dayBrightness+" nightB="+settings.nightBrightness
    +" alwaysOn="+settings.alwaysOnPolicy+" nightAutoOff="+settings.nightAutoOff);
   broadcastDisplayConfig();
  }
  return stateJson();
 }

 // ---------- 套餐 ----------
 double planGb(){
  try{String gb=planPrefs.getString("gb","");if(gb!=null&&!gb.isEmpty())return Double.parseDouble(gb);}catch(Throwable ignored){}
  return -1;
 }
 long planStart(){return planPrefs.getLong("start",0L);}
 String planDate(){String d=planPrefs.getString("date","");return d==null?"":d;}

 synchronized boolean setPlan(String gb,String date){
  boolean emptyGb=gb==null||gb.trim().isEmpty();
  boolean emptyDate=date==null||date.trim().isEmpty();
  if(emptyGb&&emptyDate){
   boolean ok=planPrefs.edit().remove("gb").remove("date").remove("start").commit();
   if(ok)log("plan cleared");
   return ok;
  }
  if(gb==null||date==null)return false;
  gb=gb.trim();date=date.trim();
  if(!gb.matches("[0-9]{1,6}([.][0-9]{1,3})?")||"0".equals(gb)||gb.startsWith("0."))return false;
  if(!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return false;
  long t;
  try{
   SimpleDateFormat df=new SimpleDateFormat("yyyy-MM-dd",Locale.ROOT);
   df.setLenient(false);
   t=df.parse(date).getTime();
  }catch(Exception e){return false;}
  if(t>System.currentTimeMillis())return false;
  boolean ok=planPrefs.edit().putLong("start",t).putString("date",date).putString("gb",gb).commit();
  if(ok)log("plan updated gb="+gb+" date="+date);
  return ok;
 }

 // ---------- 热点用户意愿 / Guard 用户停止 ----------
 boolean hotspotUserOff(){return corePrefs.getBoolean("hotspot_user_off",false);}
 void setHotspotUserOff(boolean off){
  if(hotspotUserOff()!=off){corePrefs.edit().putBoolean("hotspot_user_off",off).commit();log("hotspot user_off="+off);}
 }
 boolean guardUserStopped(){return corePrefs.getBoolean("guard_user_stopped",false);}
 void setGuardUserStopped(boolean v){corePrefs.edit().putBoolean("guard_user_stopped",v).commit();}

 // ---------- 家庭对讲（P4） ----------
 boolean isIntercomEnabled(){return corePrefs.getBoolean("intercom_enabled",false);}

 synchronized void setIntercomEnabled(boolean v){
  if(isIntercomEnabled()!=v){
   corePrefs.edit().putBoolean("intercom_enabled",v).commit();
   log("intercom enabled="+v);
  }
 }

 void setMediaState(String json){
  if(json==null)return;
  mediaStateJson=json;
  mediaUpdatedAt=System.currentTimeMillis();
  try{
   JSONObject o=new JSONObject(json);
   String state=o.optString("state","DISABLED");
   String mode=o.isNull("mode")?"-":o.optString("mode","-");
   String err=o.isNull("error")?"-":o.optString("error","-");
   int tier=o.optInt("videoTier",0);
   String key=state+"|"+mode+"|"+err+"|"+tier;
   if(!key.equals(lastMediaLogged)){
    lastMediaLogged=key;
    log("intercom state="+state+" mode="+mode+" videoTier="+tier+(err.equals("-")?"":" error="+err));
   }
  }catch(Throwable ignored){}
  try{app.sendBroadcast(new Intent(MediaService.ACTION_STATE).setPackage(app.getPackageName()));}catch(Throwable ignored){}
 }

 JSONObject intercomStateJson(){
  try{
   JSONObject o=new JSONObject(mediaStateJson);
   long updated=mediaUpdatedAt>0?mediaUpdatedAt:o.optLong("updatedAt",0);
   if(updated>0)o.put("updatedAt",updated);
   String st=o.optString("state","DISABLED");
   boolean active="CONNECTING".equals(st)||"VIEWING".equals(st)||"VOICE_CALL".equals(st)||"VIDEO_CALL".equals(st)||"RECONNECTING".equals(st)||"STOPPING".equals(st);
   if(active&&updated>0&&System.currentTimeMillis()-updated>15000L)o.put("stale",true);
   return o;
  }catch(Throwable t){return new JSONObject();}
 }

 // ---------- P5.0/P5.1 壁纸模式与自动定位天气（持久化在 :core，跨进程/进程异常恢复） ----------
 static final String ACTION_WP_RELOCATE="io.github.archieleo.pocketcpe.action.WALLPAPER_RELOCATE";
 static final String ACTION_WP_WEATHER_REFRESH="io.github.archieleo.pocketcpe.action.WALLPAPER_WEATHER_REFRESH";
 static final String ACTION_WP_CONFIG="io.github.archieleo.pocketcpe.action.WALLPAPER_WEATHER_CONFIG";
 static final String ACTION_WP_REMOTE="io.github.archieleo.pocketcpe.action.WALLPAPER_REMOTE";
 private static final String WP_REMOTE_PENDING="wp_remote_pending",WP_REMOTE_TARGET="wp_remote_target",WP_REMOTE_AT="wp_remote_at";
 private static final String WP_ACTIVE="wp_active",WP_PRE_CPE="wp_pre_cpe",WP_PRE_SCREEN="wp_pre_screen",WP_PRE_NIGHT="wp_pre_night",
  WP_PRE_DAY="wp_pre_day",WP_PRE_NIGHTB="wp_pre_nightb",WP_THEME="wp_theme",WP_CUR_PLANET="wp_current_planet",
  WP_CUR_LANDSCAPE="wp_current_landscape",WP_BAG_PLANET="wp_bag_planet",WP_BAG_LANDSCAPE="wp_bag_landscape",
  WP_LAST_ELAPSED="wp_last_elapsed",WP_LAST_WALL="wp_last_wall",
  WP_W_CONFIGURED="wp_w_configured",WP_W_LAT="wp_w_lat",WP_W_LON="wp_w_lon",WP_W_PLACE="wp_w_place",
  WP_W_MODE="wp_w_mode",WP_AUTO_LAT="wp_auto_lat",WP_AUTO_LON="wp_auto_lon",WP_AUTO_PLACE="wp_auto_place",
  WP_AUTO_SOURCE="wp_auto_source",WP_AUTO_AT="wp_auto_at",WP_AUTO_ATTEMPT_AT="wp_auto_attempt_at",
  WP_AUTO_ERROR="wp_auto_error",WP_AUTO_FAIL_COUNT="wp_auto_fail_count",WP_LOC_PERM="wp_loc_perm",
  WP_RELOCATE_PENDING="wp_relocate_pending",WP_RELOCATE_AT="wp_relocate_at",
  WP_REFRESH_PENDING="wp_refresh_pending",WP_REFRESH_AT="wp_refresh_at",
  WP_WEATHER_UPDATED_AT="wp_weather_updated_at",WP_WEATHER_ERROR="wp_weather_error",WP_WEATHER_TEXT="wp_weather_text";

 boolean wallpaperActive(){return corePrefs.getBoolean(WP_ACTIVE,false);}

 private String wpTheme(){
  String t=corePrefs.getString(WP_THEME,WallpaperCatalog.DEFAULT_THEME);
  return WallpaperCatalog.normalizeTheme(t);
 }
 private String wpCurrentPlanet(){
  String id=corePrefs.getString(WP_CUR_PLANET,WallpaperCatalog.DEFAULT_PLANET);
  WallpaperCatalog.Item it=WallpaperCatalog.byId(id);
  return it!=null&&WallpaperCatalog.THEME_PLANET.equals(it.theme)?id:WallpaperCatalog.DEFAULT_PLANET;
 }
 private String wpCurrentLandscape(){
  String id=corePrefs.getString(WP_CUR_LANDSCAPE,WallpaperCatalog.DEFAULT_LANDSCAPE);
  WallpaperCatalog.Item it=WallpaperCatalog.byId(id);
  return it!=null&&WallpaperCatalog.THEME_LANDSCAPE.equals(it.theme)?id:WallpaperCatalog.DEFAULT_LANDSCAPE;
  }

 JSONObject wallpaperJson(){
  JSONObject o=new JSONObject();
  try{
   String theme=wpTheme();
   String cp=wpCurrentPlanet(),cl=wpCurrentLandscape();
   o.put("active",wallpaperActive());
   o.put("preCpe",corePrefs.getBoolean(WP_PRE_CPE,false));
   o.put("theme",theme);
   o.put("themeName",WallpaperCatalog.themeName(theme));
   o.put("currentPlanet",cp);
   o.put("currentLandscape",cl);
   o.put("currentId",WallpaperCatalog.currentIdForTheme(theme,cp,cl));
   o.put("bagPlanet",corePrefs.getString(WP_BAG_PLANET,""));
   o.put("bagLandscape",corePrefs.getString(WP_BAG_LANDSCAPE,""));
   o.put("lastSwitchElapsed",corePrefs.getLong(WP_LAST_ELAPSED,0L));
   o.put("lastSwitchWall",corePrefs.getLong(WP_LAST_WALL,0L));
   o.put("remotePending",corePrefs.getBoolean(WP_REMOTE_PENDING,false));
   o.put("remoteTarget",corePrefs.getString(WP_REMOTE_TARGET,""));
   o.put("remoteRequestedAt",corePrefs.getLong(WP_REMOTE_AT,0L));
   o.put("weather",wallpaperWeatherJson());
  }catch(Throwable ignored){}
  return o;
 }

 private void clearRemoteWallpaperPending(){
  if(corePrefs.getBoolean(WP_REMOTE_PENDING,false)||corePrefs.contains(WP_REMOTE_TARGET)){
   corePrefs.edit().putBoolean(WP_REMOTE_PENDING,false).remove(WP_REMOTE_TARGET).commit();
  }
 }

 /** 进入壁纸模式：保存进入前 CPE/显示策略、自动进入现有 CPE 优化模式、外电时默认常亮。 */
 synchronized String wallpaperEnter(){
  clearRemoteWallpaperPending();
  if(wallpaperActive())return stateJson();
  boolean preCpe=mode.active();
  corePrefs.edit()
   .putBoolean(WP_PRE_CPE,preCpe)
   .putString(WP_PRE_SCREEN,settings.screenMode.name())
   .putBoolean(WP_PRE_NIGHT,settings.night)
   .putFloat(WP_PRE_DAY,settings.dayBrightness)
   .putFloat(WP_PRE_NIGHTB,settings.nightBrightness)
   .putBoolean(WP_ACTIVE,true)
   .putLong(WP_LAST_WALL,System.currentTimeMillis())
   .commit();
  if(!preCpe){
   ModePolicy.Result r=modeToggle("enter");
   log("wallpaper enter preCpe=false modeResult="+r);
  }else{
   log("wallpaper enter preCpe=true keep CPE active");
  }
  // 壁纸模式外电期间保持常亮；夜间亮度、亮度配置与断电节能逻辑仍沿用现有 PowerPolicy
  if(settings.setScreenMode(PowerPolicy.ScreenMode.ALWAYS_ON.name()))saveSettings();
  // 首次唤醒主题/默认月球壁纸
  if(!corePrefs.contains(WP_THEME))corePrefs.edit().putString(WP_THEME,WallpaperCatalog.THEME_PLANET).commit();
  if(!corePrefs.contains(WP_CUR_PLANET))corePrefs.edit().putString(WP_CUR_PLANET,WallpaperCatalog.DEFAULT_PLANET).commit();
  if(!corePrefs.contains(WP_CUR_LANDSCAPE))corePrefs.edit().putString(WP_CUR_LANDSCAPE,WallpaperCatalog.DEFAULT_LANDSCAPE).commit();
  return stateJson();
 }

 /** 退出壁纸模式：恢复进入前显示策略；若进入前未开启 CPE 模式则退出 CPE（之前已开启则保持开启）。 */
 synchronized String wallpaperExit(){
  clearRemoteWallpaperPending();
  if(!wallpaperActive())return stateJson();
  boolean preCpe=corePrefs.getBoolean(WP_PRE_CPE,false);
  String preScreen=corePrefs.getString(WP_PRE_SCREEN,PowerPolicy.ScreenMode.TIMED.name());
  boolean preNight=corePrefs.getBoolean(WP_PRE_NIGHT,false);
  float preDay=CoreSettings.clampBrightness(corePrefs.getFloat(WP_PRE_DAY,PowerPolicy.DAY_BRIGHTNESS),PowerPolicy.DAY_BRIGHTNESS);
  float preNightB=CoreSettings.clampBrightness(corePrefs.getFloat(WP_PRE_NIGHTB,PowerPolicy.NIGHT_BRIGHTNESS),PowerPolicy.NIGHT_BRIGHTNESS);
  boolean changed=settings.setScreenMode(preScreen);
  changed|=settings.setNight(preNight);
  changed|=settings.setBrightness(preDay,preNightB);
  if(changed)saveSettings();
  corePrefs.edit().putBoolean(WP_ACTIVE,false).commit();
  if(!preCpe&&mode.active()){
   ModePolicy.Result r=modeToggle("exit");
   log("wallpaper exit preCpe=false modeResult="+r);
  }else{
   log("wallpaper exit preCpe="+preCpe+" keep CPE active="+mode.active());
  }
  return stateJson();
 }

 /** P6.0：远程请求进入/退出壁纸模式。仅记录待处理请求并尝试唤起 UI；实际是否成功由 UI 同步后的 wallpaper.active 判定。 */
 synchronized JSONObject wallpaperRemoteRequest(boolean active){
  JSONObject o=new JSONObject();
  try{
   boolean cur=wallpaperActive();
   boolean already=cur==active;
   boolean launched=false;
   if(already){
    clearRemoteWallpaperPending();
   }else{
    long now=System.currentTimeMillis();
    corePrefs.edit()
     .putBoolean(WP_REMOTE_PENDING,true)
     .putString(WP_REMOTE_TARGET,active?"enter":"exit")
     .putLong(WP_REMOTE_AT,now)
     .commit();
    log("wallpaper remote request target="+(active?"enter":"exit"));
    try{app.sendBroadcast(new Intent(ACTION_WP_REMOTE).setPackage(app.getPackageName()));}catch(Throwable ignored){}
    try{
     Intent i=new Intent(app,Start.class);
     i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
     app.startActivity(i);
     launched=true;
    }catch(Throwable t){
     log("wallpaper remote startActivity failed "+t.getClass().getSimpleName());
    }
   }
   o.put("ok",true);
   o.put("requested",active);
   o.put("active",cur);
   o.put("already",already);
   o.put("pending",!already);
   o.put("launched",launched);
   o.put("target",active?"enter":"exit");
  }catch(Throwable t){
   try{o.put("ok",false).put("error",t.toString());}catch(Throwable ignored){}
  }
  return o;
 }

 /** 清理远程壁纸待处理请求（UI 已在本机完成进入/退出时由 Core 自动清理；此方法用于异常兜底）。 */
 synchronized void wallpaperRemoteClear(){
  clearRemoteWallpaperPending();
 }

 /** 持久化主题、当前壁纸、随机队列与单调时钟计时状态。 */
 synchronized String wallpaperUpdate(String theme,String currentPlanet,String currentLandscape,String bagPlanet,String bagLandscape,long lastElapsed,long lastWall){
  String t=WallpaperCatalog.normalizeTheme(theme);
  WallpaperCatalog.Item cp=WallpaperCatalog.byId(currentPlanet),cl=WallpaperCatalog.byId(currentLandscape);
  String newCp=cp!=null&&WallpaperCatalog.THEME_PLANET.equals(cp.theme)?currentPlanet:wpCurrentPlanet();
  String newCl=cl!=null&&WallpaperCatalog.THEME_LANDSCAPE.equals(cl.theme)?currentLandscape:wpCurrentLandscape();
  long el=lastElapsed<0?0L:lastElapsed;
  long wall=lastWall>0?lastWall:System.currentTimeMillis();
  // 新年主题仅单张 NY01，不维护随机队列；主题本身持久化即可跨进程/重启恢复。
  SharedPreferences.Editor e=corePrefs.edit().putString(WP_THEME,t).putString(WP_CUR_PLANET,newCp).putString(WP_CUR_LANDSCAPE,newCl).putLong(WP_LAST_ELAPSED,el).putLong(WP_LAST_WALL,wall);
  if(bagPlanet!=null)e.putString(WP_BAG_PLANET,sanitizeBag(bagPlanet,WallpaperCatalog.THEME_PLANET));
  if(bagLandscape!=null)e.putString(WP_BAG_LANDSCAPE,sanitizeBag(bagLandscape,WallpaperCatalog.THEME_LANDSCAPE));
  e.commit();
  return stateJson();
 }

 private static String sanitizeBag(String csv,String theme){
  if(csv==null)return "";
  StringBuilder b=new StringBuilder();
  for(String part:csv.split(",")){
   String id=part.trim();
   WallpaperCatalog.Item it=WallpaperCatalog.byId(id);
   if(it==null||!theme.equals(it.theme))continue;
   if(b.indexOf(id)>=0)continue;
   if(b.length()>0)b.append(',');
   b.append(id);
  }
  return b.toString();
 }

 // ---------- P5.1 自动定位 / 手动城市天气状态 ----------
 private String wpWeatherMode(){
  String m=corePrefs.getString(WP_W_MODE,"auto");
  return "manual".equals(m)?"manual":"auto";
 }

 private String wpEffectiveKey(){
  try{
   JSONObject eff=wallpaperWeatherJson().optJSONObject("effective");
   if(eff==null||!eff.optBoolean("available",false))return "none";
   return String.format(java.util.Locale.ROOT,"%.5f,%.5f",eff.optDouble("lat",0),eff.optDouble("lon",0));
  }catch(Throwable t){return "none";}
 }

 JSONObject wallpaperWeatherJson(){
  JSONObject wx=new JSONObject();
  try{
   String mode=wpWeatherMode();
   wx.put("mode",mode);
   wx.put("permission",corePrefs.getString(WP_LOC_PERM,"unknown"));
   boolean manualOk=corePrefs.getBoolean(WP_W_CONFIGURED,false)&&AutoWeatherPolicy.hasValidLocation(corePrefs.getFloat(WP_W_LAT,0f),corePrefs.getFloat(WP_W_LON,0f));
   JSONObject manual=new JSONObject();
   manual.put("configured",manualOk);
   manual.put("lat",manualOk?corePrefs.getFloat(WP_W_LAT,0f):0f);
   manual.put("lon",manualOk?corePrefs.getFloat(WP_W_LON,0f):0f);
   manual.put("place",corePrefs.getString(WP_W_PLACE,""));
   wx.put("manual",manual);
   double autoLat=corePrefs.getFloat(WP_AUTO_LAT,0f),autoLon=corePrefs.getFloat(WP_AUTO_LON,0f);
   long autoAt=corePrefs.getLong(WP_AUTO_AT,0L);
   boolean autoOk=autoAt>0L&&AutoWeatherPolicy.hasValidLocation(autoLat,autoLon);
   JSONObject auto=new JSONObject();
   auto.put("available",autoOk);
   auto.put("lat",autoOk?autoLat:0f);
   auto.put("lon",autoOk?autoLon:0f);
   auto.put("place",corePrefs.getString(WP_AUTO_PLACE,""));
   auto.put("source",corePrefs.getString(WP_AUTO_SOURCE,""));
   auto.put("locatedAt",autoAt);
   auto.put("lastAttemptAt",corePrefs.getLong(WP_AUTO_ATTEMPT_AT,0L));
   auto.put("lastError",corePrefs.getString(WP_AUTO_ERROR,""));
   auto.put("failCount",corePrefs.getInt(WP_AUTO_FAIL_COUNT,0));
   wx.put("auto",auto);
   JSONObject eff=new JSONObject();
   boolean effOk=false;double effLat=0,effLon=0;String effPlace="",effSource="";long effAt=0;
   if("manual".equals(mode)&&manualOk){effOk=true;effLat=manual.optDouble("lat",0);effLon=manual.optDouble("lon",0);effPlace=manual.optString("place","");effSource="手动指定城市";}
   else if("auto".equals(mode)&&autoOk){effOk=true;effLat=autoLat;effLon=autoLon;effPlace=auto.optString("place","");effSource=auto.optString("source","");effAt=autoAt;}
   eff.put("available",effOk);eff.put("lat",effLat);eff.put("lon",effLon);eff.put("place",effPlace);eff.put("source",effSource);eff.put("locatedAt",effAt);eff.put("mode",mode);
   wx.put("effective",eff);
   wx.put("configured",effOk);
   wx.put("lat",effLat);wx.put("lon",effLon);wx.put("place",effPlace);
   wx.put("relocatePending",corePrefs.getBoolean(WP_RELOCATE_PENDING,false));
   wx.put("refreshPending",corePrefs.getBoolean(WP_REFRESH_PENDING,false));
   wx.put("weatherUpdatedAt",corePrefs.getLong(WP_WEATHER_UPDATED_AT,0L));
   wx.put("weatherError",corePrefs.getString(WP_WEATHER_ERROR,""));
   wx.put("weatherText",corePrefs.getString(WP_WEATHER_TEXT,""));
  }catch(Throwable ignored){}
  return wx;
 }

 private void clearWeatherStatus(){
  corePrefs.edit().putLong(WP_WEATHER_UPDATED_AT,0L).putString(WP_WEATHER_ERROR,"").putString(WP_WEATHER_TEXT,"").commit();
 }

 /** 切换自动定位模式（保留手动配置与上次自动位置缓存）。 */
 synchronized String wallpaperWeatherSetAuto(){
  String oldKey=wpEffectiveKey();
  corePrefs.edit().putString(WP_W_MODE,"auto").putBoolean(WP_RELOCATE_PENDING,false).commit();
  if(!oldKey.equals(wpEffectiveKey()))clearWeatherStatus();
  log("wallpaper weather mode=auto key="+wpEffectiveKey());
  sendWpAction(ACTION_WP_CONFIG);
  return stateJson();
 }

 /** 手动指定城市：禁止自动定位覆盖用户设置；保留自动定位缓存。 */
 synchronized String wallpaperWeatherSetManual(double lat,double lon,String place){
  if(!AutoWeatherPolicy.hasValidLocation(lat,lon))return wallpaperWeatherErrorJson("invalid_coords","纬度需在 -90~90、经度需在 -180~180");
  String p=place==null?"":place.trim();
  if(p.length()>40)p=p.substring(0,40);
  String oldKey=wpEffectiveKey();
  corePrefs.edit().putString(WP_W_MODE,"manual")
   .putBoolean(WP_W_CONFIGURED,true).putFloat(WP_W_LAT,(float)lat).putFloat(WP_W_LON,(float)lon).putString(WP_W_PLACE,p)
   .putBoolean(WP_RELOCATE_PENDING,false).commit();
  if(!oldKey.equals(wpEffectiveKey()))clearWeatherStatus();
  log("wallpaper weather mode=manual lat="+lat+" lon="+lon+" place="+p);
  sendWpAction(ACTION_WP_CONFIG);
  return stateJson();
 }

 private String wallpaperWeatherErrorJson(String error,String message){
  try{return new JSONObject().put("ok",false).put("error",error).put("message",message).toString();}catch(Throwable t){return "{\"ok\":false}";}
 }

 /** 兼容旧入口：configured=true 视为手动城市；false 切换回自动定位默认模式。 */
 synchronized boolean wallpaperSetWeather(boolean configured,double lat,double lon,String place){
  if(configured){
   if(!AutoWeatherPolicy.hasValidLocation(lat,lon))return false;
   wallpaperWeatherSetManual(lat,lon,place);
   return true;
  }
  wallpaperWeatherSetAuto();
  return true;
 }

 synchronized String wallpaperAutoLocationSuccess(double lat,double lon,String place,String source,long locatedAt,long attemptAt){
  if(!AutoWeatherPolicy.hasValidLocation(lat,lon))return wallpaperAutoLocationFailure("定位返回无效坐标",attemptAt);
  String oldKey=wpEffectiveKey();
  String p=place==null?"":place.trim();if(p.length()>60)p=p.substring(0,60);
  String src=source==null?"":source.trim();if(src.length()>60)src=src.substring(0,60);
  long now=System.currentTimeMillis();
  corePrefs.edit()
   .putFloat(WP_AUTO_LAT,(float)lat).putFloat(WP_AUTO_LON,(float)lon).putString(WP_AUTO_PLACE,p)
   .putString(WP_AUTO_SOURCE,src).putLong(WP_AUTO_AT,locatedAt>0?locatedAt:now)
   .putLong(WP_AUTO_ATTEMPT_AT,attemptAt>0?attemptAt:now)
   .putString(WP_AUTO_ERROR,"").putInt(WP_AUTO_FAIL_COUNT,0)
   .putString(WP_LOC_PERM,"granted").putBoolean(WP_RELOCATE_PENDING,false).commit();
  boolean effChanged=!oldKey.equals(wpEffectiveKey());
  if(effChanged)clearWeatherStatus();
  log("wallpaper auto location success source="+src+" lat="+lat+" lon="+lon+" place="+p+" effChanged="+effChanged);
  return stateJson();
 }

 synchronized String wallpaperAutoLocationFailure(String error,long attemptAt){
  String e=error==null||error.trim().isEmpty()?"定位失败":error.trim();
  if(e.length()>200)e=e.substring(0,200);
  long now=System.currentTimeMillis();
  long at=attemptAt>0?attemptAt:now;
  String prev=corePrefs.getString(WP_AUTO_ERROR,"");
  long prevAt=corePrefs.getLong(WP_AUTO_ATTEMPT_AT,0L);
  boolean duplicate=e.equals(prev)&&now-prevAt<60000L&&now>=prevAt;
  int fail=corePrefs.getInt(WP_AUTO_FAIL_COUNT,0);
  if(!duplicate)fail++;
  corePrefs.edit().putLong(WP_AUTO_ATTEMPT_AT,at).putString(WP_AUTO_ERROR,e)
   .putInt(WP_AUTO_FAIL_COUNT,fail).putBoolean(WP_RELOCATE_PENDING,false).commit();
  if(!duplicate)log("wallpaper auto location failure count="+fail+" error="+e);
  return stateJson();
 }

 synchronized String wallpaperSetLocationPermission(boolean granted){
  String want=granted?"granted":"denied";
  if(!want.equals(corePrefs.getString(WP_LOC_PERM,"unknown")))
   corePrefs.edit().putString(WP_LOC_PERM,want).commit();
  return stateJson();
 }

 synchronized String wallpaperWeatherStatus(long updatedAt,String error,String text){
  String e=error==null?"":error.trim();if(e.length()>180)e=e.substring(0,180);
  String t=text==null?"":text.trim();if(t.length()>40)t=t.substring(0,40);
  boolean changed=updatedAt!=corePrefs.getLong(WP_WEATHER_UPDATED_AT,0L)
   ||!e.equals(corePrefs.getString(WP_WEATHER_ERROR,""))||!t.equals(corePrefs.getString(WP_WEATHER_TEXT,""));
  if(changed){
   corePrefs.edit().putLong(WP_WEATHER_UPDATED_AT,updatedAt>0?updatedAt:0L).putString(WP_WEATHER_ERROR,e).putString(WP_WEATHER_TEXT,t).commit();
   log("wallpaper weather status updatedAt="+updatedAt+" text="+t+" error="+e);
  }
  return stateJson();
 }

 private boolean isUiForeground(){
  try{
   android.app.ActivityManager am=(android.app.ActivityManager)app.getSystemService(Context.ACTIVITY_SERVICE);
   if(am==null)return false;
   java.util.List<android.app.ActivityManager.RunningAppProcessInfo> ps=am.getRunningAppProcesses();
   if(ps==null)return false;
   String main=app.getPackageName();
   for(android.app.ActivityManager.RunningAppProcessInfo p:ps){
    if(main.equals(p.processName))return p.importance<=android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
   }
  }catch(Throwable ignored){}
  return false;
 }

 private void sendWpAction(String action){
  try{app.sendBroadcast(new Intent(action).setPackage(app.getPackageName()));}catch(Throwable ignored){}
 }

 /** Web 后台手动重新定位：后台受 Android 前台权限限制，无法立即执行时排队并提示返回红米应用前台。 */
 synchronized String wallpaperRequestRelocate(){
  try{
   if(!"auto".equals(wpWeatherMode())){
    return new JSONObject().put("ok",false).put("error","manual_mode")
     .put("message","当前为手动指定城市模式，自动定位不会覆盖手动设置").toString();
   }
   long now=System.currentTimeMillis();
   boolean fg=isUiForeground();
   corePrefs.edit().putBoolean(WP_RELOCATE_PENDING,true).putLong(WP_RELOCATE_AT,now).commit();
   sendWpAction(ACTION_WP_RELOCATE);
   log("wallpaper relocate requested foreground="+fg);
   return new JSONObject().put("ok",true).put("needForeground",!fg)
    .put("message",fg?"已开始重新定位（请保持红米应用前台）":"红米应用不在前台，已排队；请返回红米应用前台以完成重新定位").toString();
  }catch(Throwable t){return wallpaperWeatherErrorJson("error",String.valueOf(t));}
 }

 synchronized String wallpaperRequestWeatherRefresh(){
  try{
   JSONObject wx=wallpaperWeatherJson();
   JSONObject eff=wx.optJSONObject("effective");
   if(eff==null||!eff.optBoolean("available",false)){
    return new JSONObject().put("ok",false).put("error","no_location")
     .put("message","尚无有效位置，请先完成自动定位或手动指定城市").toString();
   }
   long now=System.currentTimeMillis();
   boolean fg=isUiForeground();
   corePrefs.edit().putBoolean(WP_REFRESH_PENDING,true).putLong(WP_REFRESH_AT,now).commit();
   sendWpAction(ACTION_WP_WEATHER_REFRESH);
   log("wallpaper weather refresh requested foreground="+fg);
   return new JSONObject().put("ok",true).put("needForeground",!fg)
    .put("message",fg?"已开始刷新天气":"红米应用不在前台，已排队；请返回红米应用前台以刷新天气").toString();
  }catch(Throwable t){return wallpaperWeatherErrorJson("error",String.valueOf(t));}
 }

 synchronized String wallpaperClearRelocatePending(){
  corePrefs.edit().putBoolean(WP_RELOCATE_PENDING,false).commit();
  return stateJson();
 }
 synchronized String wallpaperClearRefreshPending(){
  corePrefs.edit().putBoolean(WP_REFRESH_PENDING,false).commit();
  return stateJson();
 }

 // ---------- 模式 ----------
 synchronized ModePolicy.Result modeToggle(String act){
  boolean active=mode.active();
  boolean wantEnter;
  if("enter".equals(act))wantEnter=true;
  else if("exit".equals(act))wantEnter=false;
  else wantEnter=!active;
  ModePolicy.Result r;
  if(wantEnter){
   if(!active){saveDisplaySnapshot();}
   r=mode.policy.enter(true);
  }else{
   r=mode.policy.exit();
   if(!mode.active())restoreDisplaySnapshot();
  }
  log("mode "+(wantEnter?"enter":"exit")+" result="+r+" active="+mode.active()+" pending="+mode.snapshotPending());
  checkAdbLowPowerAfterMode(wantEnter);
  if(charge!=null)charge.setCpeActiveAndWait(mode.active(),3500L);
  return r;
 }

 synchronized ModePolicy.Result retryRestore(){
  ModePolicy.Result r=ModePolicy.Result.NO_CHANGE;
  if(mode.active()||mode.snapshotPending())r=mode.policy.exit();
  if(!mode.active())restoreDisplaySnapshot();
  log("mode restore retry result="+r+" pending="+mode.snapshotPending());
  if(charge!=null)charge.setCpeActiveAndWait(mode.active(),3500L);
  return r;
 }

 synchronized void recoverOnStart(){
  try{
   if(!mode.active()&&mode.snapshotPending()){
    ModePolicy.Result r=mode.policy.exit();
    log("startup snapshot restore result="+r+" pending="+mode.snapshotPending());
   }
  }catch(Throwable t){log("startup restore error "+t.getClass().getSimpleName());}
 }

 private void saveDisplaySnapshot(){
  corePrefs.edit()
   .putString("snap_screenMode",settings.screenMode.name())
   .putBoolean("snap_night",settings.night)
   .putFloat("snap_dayBrightness",settings.dayBrightness)
   .putFloat("snap_nightBrightness",settings.nightBrightness)
   .putBoolean("snap_display_saved",true).commit();
 }

 private void restoreDisplaySnapshot(){
  if(!corePrefs.getBoolean("snap_display_saved",false))return;
  boolean changed=settings.setScreenMode(corePrefs.getString("snap_screenMode",settings.screenMode.name()));
  changed|=settings.setNight(corePrefs.getBoolean("snap_night",settings.night));
  changed|=settings.setBrightness(corePrefs.getFloat("snap_dayBrightness",settings.dayBrightness),
   corePrefs.getFloat("snap_nightBrightness",settings.nightBrightness));
  if(changed)saveSettings();
  corePrefs.edit().putBoolean("snap_display_saved",false).commit();
  log("display settings restored from CPE snapshot");
 }

 private void checkAdbLowPowerAfterMode(boolean entering){
  try{
   JSONObject lp=lowPowerJson();
   boolean init=lp.optBoolean("adbInitialized",false);
   log("lowpower "+(entering?"in-mode":"post-exit")+" adbInitialized="+init+" appControl=false");
  }catch(Throwable ignored){}
 }

 // ---------- 供电/电池 ----------
 boolean isPlugged(){
  try{
   Intent b=app.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
   return b!=null&&b.getIntExtra("plugged",0)!=0;
  }catch(Throwable e){return false;}
 }
 int batteryLevel(){
  try{Intent b=app.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));return b==null?-1:b.getIntExtra("level",-1);}catch(Throwable e){return -1;}
 }
 float batteryTemp(){
  try{Intent b=app.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b==null)return Float.NaN;int t=b.getIntExtra("temperature",Integer.MIN_VALUE);return t==Integer.MIN_VALUE?Float.NaN:t/10f;}catch(Throwable e){return Float.NaN;}
 }
 int chargingStatus(){
  try{Intent b=app.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));return b==null?-1:b.getIntExtra("status",-1);}catch(Throwable e){return -1;}
 }

 // ---------- P7.2 智能充电管理（独立可选模块，不成为其他功能依赖） ----------
 void onGuardStarted(){if(charge!=null)charge.setServiceAlive(true);}
 void onGuardStopped(){if(charge!=null)charge.setServiceAlive(false);}
 void onBatteryChanged(){if(charge!=null)charge.refreshBattery();}
 synchronized String setChargeEnabled(boolean enabled){
  if(charge!=null)charge.setEnabledAndWait(enabled,3500L);
  log("charge config request enabled="+enabled);
  return stateJson();
 }
 synchronized JSONObject resetChargeSafetyLock(){
  JSONObject res=new JSONObject();
  try{
   if(charge==null){
    res.put("ok",false).put("error","UNAVAILABLE").put("message","充电管理未初始化");
    return res;
   }
   ChargeController.ResetResult r=charge.resetSafetyLockAndWait(4500L);
   log("charge safety lock reset ok="+r.ok+" error="+r.error);
   res.put("ok",r.ok).put("error",r.error).put("message",r.message).put("charge",charge.snapshotJson());
  }catch(Throwable t){
   try{res.put("ok",false).put("error","RESET_ERROR").put("message","复位异常");}catch(Throwable ignored){}
  }
  return res;
 }
 JSONObject chargeJson(){
  if(charge!=null)return charge.snapshotJson();
  try{
   JSONObject o=new JSONObject();
   o.put("config",new JSONObject().put("enabled",false).put("pauseCapacity",ChargePolicy.PAUSE_CAPACITY).put("resumeCapacity",ChargePolicy.RESUME_CAPACITY));
   o.put("battery",new JSONObject());
   o.put("effective",new JSONObject().put("state","FACTORY").put("label",ChargeController.label(ChargeController.State.FACTORY)).put("active",false));
   o.put("permission",new JSONObject().put("status","unknown").put("label","尚未检查"));
   return o;
  }catch(Throwable t){return new JSONObject();}
 }

 // ---------- 热点/客户端读取 ----------
 int hotspotApState(){
  try{
   Object w=app.getSystemService(Context.WIFI_SERVICE);
   return (Integer)w.getClass().getMethod("getWifiApState").invoke(w);
  }catch(Throwable e){return -1;}
 }
 int hotspotClients(){
  return hotspotApState()==13?DeviceData.readClients(app):-1;
 }

 // ---------- 低功耗能力检测 ----------
 JSONObject lowPowerJson(){
  JSONObject o=new JSONObject();
  try{
   ContentResolver cr=app.getContentResolver();
   float win=Settings.Global.getFloat(cr,Settings.Global.WINDOW_ANIMATION_SCALE,1f);
   float trans=Settings.Global.getFloat(cr,Settings.Global.TRANSITION_ANIMATION_SCALE,1f);
   float anim=Settings.Global.getFloat(cr,Settings.Global.ANIMATOR_DURATION_SCALE,1f);
   o.put("windowAnimationScale",win);
   o.put("transitionAnimationScale",trans);
   o.put("animatorDurationScale",anim);
   o.put("animationScalesOff",win==0f&&trans==0f&&anim>0f);
   int bt=Settings.Global.getInt(cr,"bluetooth_on",-1);
   o.put("bluetoothOn",bt==1);
   o.put("bluetoothOff",bt==0);
   JSONObject apps=new JSONObject();
   boolean allRestricted=true;
   for(String pkg:RESTRICTED_APPS){
    String s=backgroundOpState(pkg);
    apps.put(pkg,s);
    if(!"ignore".equals(s))allRestricted=false;
   }
   o.put("backgroundApps",apps);
   o.put("backgroundAppsRestricted",allRestricted);
   o.put("adbInitialized",(win==0f&&trans==0f&&bt==0&&allRestricted));
   o.put("appCanControl",false);
   o.put("physicalScreenOffSupported",false);
   o.put("note","窗口动画/蓝牙/后台应用限制由一次性 ADB 脚本(tools/lowpower)配置；APP 无 WRITE_SECURE_SETTINGS/DeviceOwner，进入模式不会伪装成功修改。");
  }catch(Throwable t){try{o.put("error",t.toString());}catch(Exception ignored){}}
  return o;
 }

 private String backgroundOpState(String pkg){
  try{
   AppOpsManager aom=(AppOpsManager)app.getSystemService(Context.APP_OPS_SERVICE);
   int uid=app.getPackageManager().getApplicationInfo(pkg,0).uid;
   int mode=aom.unsafeCheckOpNoThrow("android:run_in_background",uid,pkg);
   if(mode==AppOpsManager.MODE_IGNORED)return "ignore";
   if(mode==AppOpsManager.MODE_ALLOWED)return "allow";
   if(mode==AppOpsManager.MODE_ERRORED)return "errored";
   return "default";
  }catch(Throwable e){return "unknown";}
 }

 // ---------- 状态快照 ----------
 String stateJson(){
  try{
   JSONObject o=new JSONObject();
   o.put("ok",true);
   o.put("versionCode",15);
   o.put("pid",android.os.Process.myPid());
   o.put("modeActive",mode.active());
   o.put("modeSyncPending",mode.snapshotPending());
   o.put("screenMode",settings.screenMode.name());
   o.put("screenModeLabel",settings.screenMode.label);
   o.put("night",settings.night);
   o.put("dayBrightness",settings.dayBrightness);
   o.put("nightBrightness",settings.nightBrightness);
   o.put("alwaysOnPolicy",settings.alwaysOnPolicy);
   o.put("nightAutoOff",settings.nightAutoOff);
   o.put("nightStartMin",DisplayPolicy.DEFAULT_NIGHT_START_MIN);
   o.put("nightEndMin",DisplayPolicy.DEFAULT_NIGHT_END_MIN);
   o.put("nightWakeMs",DisplayPolicy.NIGHT_WAKE_MS);
   o.put("displayPolicy",DisplayPolicy.describe(isPlugged(),settings.alwaysOnPolicy,settings.nightAutoOff,
    DisplayPolicy.inNightWindow(settings.nightAutoOff,DisplayPolicy.minuteOfDay(System.currentTimeMillis()),
     DisplayPolicy.DEFAULT_NIGHT_START_MIN,DisplayPolicy.DEFAULT_NIGHT_END_MIN),
    DisplayPolicy.minuteOfDay(System.currentTimeMillis())));
   o.put("guardUserStopped",guardUserStopped());
   o.put("hotspotUserOff",hotspotUserOff());
   o.put("uptimeSec",SystemClock.elapsedRealtime()/1000L);
   o.put("timeMs",System.currentTimeMillis());
   o.put("plugged",isPlugged());
   o.put("level",batteryLevel());
   o.put("temp",batteryTemp());
   o.put("charging",chargingStatus());
   o.put("apState",hotspotApState());
   o.put("clients",hotspotClients());
   JSONObject plan=new JSONObject();
   plan.put("gb",planGb());plan.put("date",planDate());plan.put("start",planStart());
   o.put("plan",plan);
   o.put("intercomEnabled",isIntercomEnabled());
   o.put("intercom",intercomStateJson());
   o.put("wallpaper",wallpaperJson());
   o.put("charge",chargeJson());
   NetMonitor n=net;
   o.put("net",n==null?new JSONObject():n.snapshotJson());
   o.put("lowPower",lowPowerJson());
   o.put("physicalScreenOffSupported",false);
   return o.toString();
  }catch(Throwable t){
   try{return new JSONObject().put("ok",false).put("error",t.toString()).toString();}catch(Exception e){return "{\"ok\":false}";}
  }
 }

 // ---------- 流量统计（核心进程统一计算，供远程管理） ----------
 long usedBytes(){
  long now=System.currentTimeMillis();
  long start=planStart();
  if(start<=0||start>now){
   java.util.Calendar cal=java.util.Calendar.getInstance();
   cal.set(java.util.Calendar.DAY_OF_MONTH,1);cal.set(java.util.Calendar.HOUR_OF_DAY,0);cal.set(java.util.Calendar.MINUTE,0);cal.set(java.util.Calendar.SECOND,0);cal.set(java.util.Calendar.MILLISECOND,0);
   start=cal.getTimeInMillis();
  }
  try{
   NetworkStatsManager nsm=(NetworkStatsManager)app.getSystemService(Context.NETWORK_STATS_SERVICE);
   if(nsm==null)return -1;
   NetworkStats.Bucket b=nsm.querySummaryForDevice(0,null,start,now);
   return b.getRxBytes()+b.getTxBytes();
  }catch(Throwable e){return -1;}
 }
 long todayBytes(){
  long now=System.currentTimeMillis();
  java.util.Calendar cal=java.util.Calendar.getInstance();
  cal.setTimeInMillis(now);
  cal.set(java.util.Calendar.HOUR_OF_DAY,0);cal.set(java.util.Calendar.MINUTE,0);cal.set(java.util.Calendar.SECOND,0);cal.set(java.util.Calendar.MILLISECOND,0);
  try{
   NetworkStatsManager nsm=(NetworkStatsManager)app.getSystemService(Context.NETWORK_STATS_SERVICE);
   if(nsm==null)return -1;
   NetworkStats.Bucket b=nsm.querySummaryForDevice(0,null,cal.getTimeInMillis(),now);
   return b.getRxBytes()+b.getTxBytes();
  }catch(Throwable e){return -1;}
 }

 // ---------- 持久化滚动日志 ----------
 File logFile(){return new File(de.getFilesDir(),"events");}
 File logRotated(){return new File(de.getFilesDir(),"events.1");}

 void log(String msg){
  if(msg==null||msg.isEmpty())return;
  synchronized(logLock){
   try{
    File f=logFile();
    if(f.length()>MAX_LOG_BYTES){
     File old=logRotated();
     if(old.exists())old.delete();
     f.renameTo(old);
    }
    String ts=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date());
    try(FileWriter w=new FileWriter(f,true)){
     w.write(ts+" up="+(SystemClock.elapsedRealtime()/1000L)+" "+msg+"\n");
    }
   }catch(Throwable ignored){}
  }
 }

 private static String readFileTail(File f,long maxBytes){
  try{
   long len=f.length();
   long skip=Math.max(0,len-maxBytes);
   try(FileInputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream()){
    long skipped=0;
    while(skipped<skip){long s=in.skip(skip-skipped);if(s<=0)break;skipped+=s;}
    byte[] buf=new byte[8192];int r;
    while((r=in.read(buf))>0)out.write(buf,0,r);
    return out.toString("UTF-8");
   }
  }catch(Throwable e){return "";}
 }

 /** 读取最近日志（优先包含上一次滚动文件尾部）。 */
 String tailLogs(long maxBytes){
  synchronized(logLock){
   String prev=readFileTail(logRotated(),maxBytes/3);
   String cur=readFileTail(logFile(),maxBytes);
   String all=prev+cur;
   if(all.length()>maxBytes)all=all.substring(all.length()-(int)maxBytes);
   return all;
  }
 }

 JSONObject logInfo(){
  JSONObject o=new JSONObject();
  try{o.put("bytes",logFile().length());o.put("rotatedBytes",logRotated().exists()?logRotated().length():0);}catch(Throwable ignored){}
  return o;
 }

 /** 一键导出诊断信息（不含密钥/令牌；仅 Tailnet 内网页可下载）。 */
 String diagnostics(){
  StringBuilder sb=new StringBuilder();
  sb.append("=== Redmi CPE diagnostics ===\n");
  try{
   sb.append("time=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date())).append("\n");
   sb.append("model=").append(android.os.Build.MODEL).append(" device=").append(android.os.Build.DEVICE)
    .append(" android=").append(android.os.Build.VERSION.RELEASE).append(" sdk=").append(android.os.Build.VERSION.SDK_INT).append("\n");
   sb.append("display=").append(android.os.Build.DISPLAY).append("\n");
   sb.append("selinuxEnforced=").append(selinuxStatus()).append(" kernel=").append(System.getProperty("os.version","")).append("\n");
   sb.append("state=").append(stateJson()).append("\n");
   sb.append("logs(meta)=").append(logInfo()).append("\n");
   sb.append("netdiag=").append(netDiag()).append("\n");
   sb.append("--- log tail ---\n").append(tailLogs(16384)).append("\n");
  }catch(Throwable t){sb.append("diagnostics error ").append(t).append("\n");}
  return sb.toString();
 }

 private String netDiag(){
  StringBuilder b=new StringBuilder();
  try{
   android.net.ConnectivityManager cm=(android.net.ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
   Object[] nets=(Object[])cm.getClass().getMethod("getAllNetworks").invoke(cm);
   Class<?> netCls=Class.forName("android.net.Network");
   for(Object n:nets){
    try{
     Object info=cm.getClass().getMethod("getNetworkInfo",netCls).invoke(cm,n);
     Object caps=cm.getClass().getMethod("getNetworkCapabilities",netCls).invoke(cm,n);
     android.net.NetworkInfo ni=(android.net.NetworkInfo)info;
     b.append(n).append(":info=").append(ni==null?"null":("type="+ni.getType()+",connected="+ni.isConnected()+",state="+ni.getState())).append(",caps=").append(caps).append("; ");
    }catch(Throwable e){b.append(n).append(":err=").append(e.getClass().getSimpleName()).append("; ");}
   }
  }catch(Throwable t){b.append("error=").append(t.getClass().getSimpleName());}
  return b.toString();
 }

 private static String selinuxStatus(){
  String v=readProcLine("/sys/fs/selinux/enforce").trim();
  if("1".equals(v))return "enforcing";
  if("0".equals(v))return "permissive";
  try{
   Class<?> c=Class.forName("android.os.SELinux");
   Object r=c.getMethod("isSELinuxEnforced").invoke(null);
   if(Boolean.TRUE.equals(r))return "enforcing";
  }catch(Throwable ignored){}
  return "unknown(unreadable by app)";
 }

 private static String readProcLine(String path){
  try(FileInputStream in=new FileInputStream(path)){
   byte[] b=new byte[256];int r=in.read(b);return r>0?new String(b,0,r).trim():"";
  }catch(Throwable e){return "";}
 }

 void ensureGuard(){
  try{
   if(!guardUserStopped())app.startForegroundService(new Intent(app,Guard.class).setAction("manual"));
  }catch(Throwable ignored){}
 }
}
