package io.github.archieleo.pocketcpe;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * P5.0/P6.1 独立壁纸模式（StandBy Wallpaper）：
 * - 深色沉浸、无菜单/页面指示器；超大时间+公历/星期/农历+天气信息层，按 manifest 绑定六种排版。
 * - 星球/山河：单击 Shuffle Bag 随机下一张（500ms 交叉淡化）；星球→山河→新年→星球 上下双向循环切换（跟手/惯性/回弹）；
 *   长按 3 秒圆形进度退出；严格手势互斥。
 * - 新年：单张静态底图 + 实时信息层；单击无操作、不闪现进度环、不执行 30 分钟自动轮播、不重复加载同一图片；长按 3 秒退出。
 * - 异步解码，最多保留当前与待切换两张 1600x720 ARGB_8888 位图；静止时无持续动画/重绘。
 */
public class WallpaperView extends View {
 interface Listener {
  void onWallpaperExitRequested();
  void onWallpaperStateChanged(String theme,String currentPlanet,String currentLandscape,String bagPlanet,String bagLandscape,long lastElapsed,long lastWall);
  void onWallpaperMinuteTick();
  void onUserInteraction();
  void onWake();
  void onHangup();
 }
 static final String TAG="PocketCPE-WP";
 static final float DW=1600f,DH=720f;
 static final long LONG_PRESS_MS=WallpaperGesturePolicy.LONG_PRESS_MS;
 static final long PROGRESS_DELAY_MS=WallpaperGesturePolicy.PROGRESS_DELAY_MS;
 static final long CROSSFADE_MS=500L;
 static final long THEME_SLIDE_MS=320L;
 static final long THEME_LABEL_HOLD_MS=1100L;
 static final long THEME_LABEL_FADE_MS=380L;
 private static final RectF HANGUP_RECT=new RectF(1236,28,1400,74);
 // P6.1 新年主题（1600x720 逻辑坐标；左侧信息区中心 x=257，避开 60px 水滴缺口）
 static final int NY_CREAM=0xFFFEF5DB,NY_GOLD=0xFFFBCE60,NY_ICON_GOLD=0xFFFDB70A;
 static final float NY_CX=257f,NY_TIME_CX=259.5f,NY_DATE_CX=259.5f,NY_WEATHER_CX=259f,NY_TIME_CY=231f;
 static final float NY_TIME_SIZE=236f,NY_TIME_SCALE_X=0.795f,NY_TIME_SPACING=-0.025f,NY_COLON_ZONE=53f,NY_COLON_R=17.5f;
 static final float NY_DATE_CY=361f,NY_DATE_CJK=53f,NY_DATE_LATIN=68f,NY_DATE_LATIN_SCALE_X=0.96f,NY_DATE_GAP=23f;
 static final float NY_LUNAR_CY=435f,NY_LUNAR_SIZE=60f;
 static final float NY_WEATHER_CY=527.5f,NY_WEATHER_ICON=70f,NY_WEATHER_ICON_GAP=23f,NY_WEATHER_LABEL_GAP=25f;
 static final float NY_WEATHER_CJK=48.5f,NY_WEATHER_LATIN=63f,NY_WEATHER_LATIN_SCALE_X=0.95f;
 static final float NY_INFO_MAX_W=430f;
 private final Rect inkRect=new Rect();

 private final Listener listener;
 private final Handler ui=new Handler(Looper.getMainLooper());
 private final ExecutorService loader=Executors.newSingleThreadExecutor();
 private final Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Paint stroke=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Paint text=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Paint.FontMetrics fm=new Paint.FontMetrics();
 private final RectF tmp=new RectF();
 private final Path path=new Path();

 private float scale=1f,offX=0f,offY=0f;
 private String theme=WallpaperCatalog.THEME_PLANET;
 private String curPlanet=WallpaperCatalog.DEFAULT_PLANET,curLandscape=WallpaperCatalog.DEFAULT_LANDSCAPE;
 private ShuffleBag bagPlanet,bagLandscape;
 private long lastSwitchElapsed;
 private WallpaperCatalog.Item currentItem,currentItemForBitmap;
 private Bitmap currentBmp;
 private WallpaperCatalog.Item incomingItem;
 private Bitmap incomingBmp;
 private boolean loading;
 private int loadSeq;
 private boolean destroyed;

 // 交叉淡化
 private boolean crossfading;
 private float crossAlpha;
 private ValueAnimator crossAnim;
 private boolean crossCommit;
 private WallpaperCatalog.Item crossTarget;
 private Runnable crossOnSuccess;
 // 主题垂直切换
 private boolean verticalDragging,horizontalIgnored;
 private float verticalOffset;
 private int verticalDir=1;
 private boolean verticalSwitching;
 private ValueAnimator verticalAnim;
 private boolean pendingVerticalSwitch;
 private int pendingVerticalDir;
 private boolean themeLabelAnimating;

 // 手势/长按（P5.1：0~500ms 只记录不绘制进度；500ms 确认后开始；3000ms 退出）
 private float downX,downY;private long downTime;
 private boolean pressing,longFired,tracking,hangupPressed,longPressConfirmed,progressVisible,multiTouch;
 private int progressDrawCount;
 private VelocityTracker vt;
 private final Runnable longPressR=new Runnable(){public void run(){
  if(!pressing||destroyed||verticalDragging||horizontalIgnored||!tracking)return;
  long elapsed=SystemClock.uptimeMillis()-downTime;
  if(elapsed<WallpaperGesturePolicy.LONG_PRESS_MS){
   postDelayed(this,Math.max(1L,WallpaperGesturePolicy.LONG_PRESS_MS-elapsed));
   return;
  }
  pressing=false;tracking=false;longFired=true;progressVisible=false;
  removeCallbacks(progressStartR);removeCallbacks(progressR);
  Log.i(TAG,"gesture exit longpress elapsed="+elapsed+" progressDraws="+progressDrawCount+" progress="+WallpaperGesturePolicy.progress(elapsed));
  invalidate();
  listener.onWallpaperExitRequested();
 }};
 private final Runnable progressStartR=new Runnable(){public void run(){
  if(!pressing||destroyed||longFired||verticalDragging||horizontalIgnored||!tracking)return;
  long elapsed=SystemClock.uptimeMillis()-downTime;
  if(elapsed<WallpaperGesturePolicy.PROGRESS_DELAY_MS){
   postDelayed(this,Math.max(1L,WallpaperGesturePolicy.PROGRESS_DELAY_MS-elapsed));
   return;
  }
  longPressConfirmed=true;progressVisible=true;
  Log.i(TAG,"gesture progress start elapsed="+elapsed);
  invalidate();
  postDelayed(progressR,33);
 }};
 private final Runnable progressR=new Runnable(){public void run(){
  if(!pressing||destroyed||!progressVisible||longFired)return;
  invalidate();
  postDelayed(this,33);
 }};

 // 信息与覆盖
 private WeatherRepository.Data weather=new WeatherRepository.Data();
 private boolean asleep;
 private boolean intercomActive,muted,intercomVideo=true;
 private String intercomLabel="",intercomTime="";
 private String themeLabelText;
 private float themeLabelAlpha;
 private ValueAnimator themeLabelAnim;
 private final Runnable themeLabelFadeR=new Runnable(){public void run(){fadeThemeLabel();}};
 private final Runnable minuteR=new Runnable(){public void run(){onMinuteTick();}};

 public WallpaperView(Context c,Listener l){
  super(c);
  this.listener=l;
  setBackgroundColor(Color.BLACK);
  RoundedFonts.init(c);
 }

 void configure(JSONObject wp){
  if(wp==null)wp=new JSONObject();
  theme=WallpaperCatalog.normalizeTheme(wp.optString("theme",WallpaperCatalog.THEME_PLANET));
  WallpaperCatalog.Item cp=WallpaperCatalog.byId(wp.optString("currentPlanet",WallpaperCatalog.DEFAULT_PLANET));
  WallpaperCatalog.Item cl=WallpaperCatalog.byId(wp.optString("currentLandscape",WallpaperCatalog.DEFAULT_LANDSCAPE));
  curPlanet=cp!=null&&WallpaperCatalog.THEME_PLANET.equals(cp.theme)?cp.id:WallpaperCatalog.DEFAULT_PLANET;
  curLandscape=cl!=null&&WallpaperCatalog.THEME_LANDSCAPE.equals(cl.theme)?cl.id:WallpaperCatalog.DEFAULT_LANDSCAPE;
  bagPlanet=new ShuffleBag(WallpaperCatalog.ids(WallpaperCatalog.THEME_PLANET),curPlanet,wp.optString("bagPlanet",""),null);
  bagLandscape=new ShuffleBag(WallpaperCatalog.ids(WallpaperCatalog.THEME_LANDSCAPE),curLandscape,wp.optString("bagLandscape",""),null);
  long nowElapsed=SystemClock.elapsedRealtime();
  lastSwitchElapsed=WallpaperTiming.normalizeLast(wp.optLong("lastSwitchElapsed",0L),nowElapsed);
  if(lastSwitchElapsed<=0)lastSwitchElapsed=nowElapsed;
  currentItem=WallpaperCatalog.byId(activeCurrentId());
  if(currentItem==null||!theme.equals(currentItem.theme))currentItem=WallpaperCatalog.byId(WallpaperCatalog.defaultId(theme));
  publishState();
  loadInitial(currentItem);
 }

 void setWeather(WeatherRepository.Data d){
  if(d==null)return;
  WeatherRepository.Data n=new WeatherRepository.Data();
  n.configured=d.configured;n.hasData=d.hasData;n.text=d.text;n.icon=d.icon;n.tempC=d.tempC;n.code=d.code;n.isDay=d.isDay;n.updatedAt=d.updatedAt;
  weather=n;
  invalidate();
 }

 void setIntercom(boolean active,String label,String time,boolean muted,boolean video){
  boolean ch=active!=intercomActive||muted!=this.muted||video!=intercomVideo||(label!=null&&!label.equals(intercomLabel))||(time!=null&&!time.equals(intercomTime));
  intercomActive=active;
  if(label!=null)intercomLabel=label;
  if(time!=null)intercomTime=time;
  this.muted=muted;intercomVideo=video;
  if(ch)invalidate();
 }

 void onResume(){invalidate();}
 void onPause(){
  boolean wasV=verticalDragging;
  cancelGesture();
  if(wasV){if(verticalAnim!=null)verticalAnim.cancel();verticalOffset=0f;}
  progressVisible=false;
 }
 void setAsleep(boolean v){
  asleep=v;
  if(v){
   boolean wasV=verticalDragging;
   cancelGesture();
   removeCallbacks(themeLabelFadeR);
   if(themeLabelAnim!=null){themeLabelAnim.cancel();themeLabelAnim=null;themeLabelText=null;themeLabelAlpha=0f;themeLabelAnimating=false;}
   if(wasV){if(verticalAnim!=null)verticalAnim.cancel();verticalOffset=0f;}
  }
  invalidate();
 }
 private void invalid(){invalidate();}

 /** 每分钟 tick：刷新时间/农历并检查 30 分钟自动轮播；休眠恢复只补切一次。 */
 void onMinuteTick(){
  if(destroyed)return;
  invalidate();
  if(listener!=null)listener.onWallpaperMinuteTick();
  long now=SystemClock.elapsedRealtime();
  // 新年为单张静态壁纸：只按分钟刷新信息层，不执行 30 分钟自动轮播、不重新解码图片。
  if(!WallpaperCatalog.isSingleImageTheme(theme)&&!crossfading&&!verticalSwitching&&!verticalDragging&&!loading&&WallpaperTiming.due(lastSwitchElapsed,now)){
   autoSwitch();
  }
 }

 void refreshTime(){invalidate();}

 // ---------- 状态与持久化 ----------
 private String activeCurrentId(){return WallpaperCatalog.currentIdForTheme(theme,curPlanet,curLandscape);}
 private ShuffleBag activeBag(){return WallpaperCatalog.THEME_LANDSCAPE.equals(theme)?bagLandscape:bagPlanet;}
 private void setActiveCurrent(String id){
  if(WallpaperCatalog.THEME_LANDSCAPE.equals(theme))curLandscape=id;else curPlanet=id;
 }
 private void publishState(){
  if(listener==null)return;
  listener.onWallpaperStateChanged(theme,curPlanet,curLandscape,bagPlanet==null?"":bagPlanet.remainingCsv(),bagLandscape==null?"":bagLandscape.remainingCsv(),lastSwitchElapsed,System.currentTimeMillis());
 }

 private void onSwitchSucceeded(){
  lastSwitchElapsed=WallpaperTiming.reset(SystemClock.elapsedRealtime());
  publishState();
 }

 // ---------- 图像异步解码（最多当前+待切换 2 张） ----------
 private Bitmap decode(String path){
  long t0=SystemClock.uptimeMillis();
  try(InputStream in=getContext().getAssets().open(path)){
   BitmapFactory.Options o=new BitmapFactory.Options();
   o.inPreferredConfig=Bitmap.Config.ARGB_8888;
   o.inScaled=false;
   Bitmap b=BitmapFactory.decodeStream(in,null,o);
   Log.i(TAG,"decode "+path+" "+(b==null?"failed":(b.getWidth()+"x"+b.getHeight()+" "+b.getConfig()))+" "+(SystemClock.uptimeMillis()-t0)+"ms");
   return b;
  }catch(Throwable t){
   Log.w(TAG,"decode error "+path+" "+t.getClass().getSimpleName());
   return null;
  }
 }

 private void loadInitial(WallpaperCatalog.Item item){
  final int seq=++loadSeq;
  loading=true;
  loader.execute(()->{
   final Bitmap bm=decode(item.path);
   ui.post(()->{
    if(destroyed||seq!=loadSeq)return;
    loading=false;
    if(bm!=null){
     if(currentBmp!=null&&currentBmp!=bm)currentBmp.recycle();
     currentBmp=bm;currentItemForBitmap=item;invalidate();
     // 初始图加载期间已开始滑动手势：补加载相邻主题，避免 pending 卡住。
     if(pendingVerticalSwitch||verticalDragging)ensureThemeLoaded(WallpaperCatalog.themeForSwipe(theme,verticalDir));
    }
   });
  });
 }

 /** 确保 incoming 缓存为指定壁纸；加载完成后回调主线程。 */
 private void ensureIncoming(final WallpaperCatalog.Item target,final Runnable onReady,final Runnable onFail){
  if(target==null)return;
  if(incomingItem!=null&&incomingItem.id.equals(target.id)&&incomingBmp!=null){
   if(onReady!=null)onReady.run();
   return;
  }
  final int seq=++loadSeq;
  loading=true;
  if(incomingBmp!=null&&(incomingItem==null||!incomingItem.id.equals(target.id))){incomingBmp.recycle();incomingBmp=null;}
  incomingItem=target;
  loader.execute(()->{
   final Bitmap bm=decode(target.path);
   ui.post(()->{
    if(destroyed||seq!=loadSeq)return;
    loading=false;
    if(bm==null){
     if(pendingVerticalSwitch){pendingVerticalSwitch=false;verticalDragging=false;animateVerticalBack();}
     else if(onFail!=null)onFail.run();
     return;
    }
    if(incomingBmp!=null&&incomingBmp!=bm)incomingBmp.recycle();
    incomingBmp=bm;
    if(pendingVerticalSwitch){
     pendingVerticalSwitch=false;
     startVerticalSwitch(pendingVerticalDir);
    }else if(onReady!=null){
     onReady.run();
    }else{
     invalidate();
    }
   });
  });
 }

 // ---------- 切换 ----------
 private void beginRandomSwitch(boolean auto){
  if(WallpaperCatalog.isSingleImageTheme(theme))return; // 新年单张：不轮播、不切换
  if(crossfading||verticalSwitching||verticalDragging||loading)return;
  final ShuffleBag bag=activeBag();
  if(bag==null)return;
  final String prevCurrent=bag.currentId(),prevCsv=bag.remainingCsv();
  final String nextId=bag.next();
  final WallpaperCatalog.Item target=WallpaperCatalog.byId(nextId);
  if(target==null){restoreBag(bag,prevCurrent,prevCsv);return;}
  crossTarget=target;
  final String oldTheme=theme;
  Runnable start=()->{
   if(destroyed)return;
   startCrossfade(target,()->{
    if(auto)Log.i(TAG,"auto switch "+target.id);
    setActiveCurrent(target.id);
    onSwitchSucceeded();
   },()->{
    // 解码失败：沿用上一张，恢复队列状态，不重置计时
    restoreBag(bag,prevCurrent,prevCsv);
    crossTarget=null;
    invalidate();
   });
  };
  ensureIncoming(target,start,()->{
   restoreBag(bag,prevCurrent,prevCsv);
   crossTarget=null;
   invalidate();
  });
 }

 private void restoreBag(ShuffleBag bag,String cur,String csv){
  String[] ids=WallpaperCatalog.ids(theme);
  ShuffleBag nb=new ShuffleBag(ids,cur,csv,null);
  if(WallpaperCatalog.THEME_LANDSCAPE.equals(theme))bagLandscape=nb;else bagPlanet=nb;
 }

 private void autoSwitch(){beginRandomSwitch(true);}

 private void tapSwitch(){
  if(WallpaperCatalog.isSingleImageTheme(theme)){
   Log.i(TAG,"gesture tap ignored single theme="+theme);
   return;
  }
  if(crossfading||verticalSwitching)return;
  Log.i(TAG,"tap switch theme="+theme+" loading="+loading+" progressDraws=0");
  beginRandomSwitch(false);
 }

 private void startCrossfade(final WallpaperCatalog.Item target,final Runnable onSuccess,final Runnable onFail){
  if(incomingItem==null||!incomingItem.id.equals(target.id)||incomingBmp==null){if(onFail!=null)onFail.run();return;}
  crossfading=true;crossAlpha=0f;crossTarget=target;
  final Runnable success=onSuccess,fail=onFail;
  if(crossAnim!=null)crossAnim.cancel();
  crossAnim=ValueAnimator.ofFloat(0f,1f);
  crossAnim.setDuration(CROSSFADE_MS);
  crossAnim.setInterpolator(new DecelerateInterpolator(1.2f));
  crossAnim.addUpdateListener(a->{crossAlpha=(Float)a.getAnimatedValue();invalidate();});
  crossAnim.addListener(new AnimatorListenerAdapter(){
   boolean canceled;
   public void onAnimationCancel(Animator a){canceled=true;}
   public void onAnimationEnd(Animator a){
    if(canceled)return;
    crossfading=false;crossAlpha=0f;
    Bitmap old=currentBmp;
    currentBmp=incomingBmp;incomingBmp=null;
    currentItem=incomingItem;incomingItem=null;currentItemForBitmap=currentItem;
    if(old!=null&&old!=currentBmp)old.recycle();
    if(success!=null)success.run();
    invalidate();
   }
  });
  crossAnim.start();
 }

 /** 按主题顺序预加载相邻主题的当前壁纸（三主题循环，不重复加载同一张）。 */
 private void ensureThemeLoaded(String targetTheme){
  if(targetTheme==null||currentBmp==null)return;
  String targetId=WallpaperCatalog.currentIdForTheme(targetTheme,curPlanet,curLandscape);
  WallpaperCatalog.Item target=WallpaperCatalog.byId(targetId);
  if(target==null||theme.equals(target.theme))return;
  if(incomingItem!=null&&incomingItem.id.equals(target.id)&&incomingBmp!=null)return;
  ensureIncoming(target,null,null);
 }

 private void startVerticalSwitch(int dir){
  String expected=WallpaperCatalog.themeForSwipe(theme,dir);
  if(incomingBmp==null||incomingItem==null||!expected.equals(incomingItem.theme)){
   pendingVerticalSwitch=true;pendingVerticalDir=dir;ensureThemeLoaded(expected);return;
  }
  verticalSwitching=true;verticalDragging=false;horizontalIgnored=false;
  verticalDir=dir>=0?1:-1;
  float from=verticalOffset;
  float to=verticalDir*DH;
  if(verticalAnim!=null)verticalAnim.cancel();
  verticalAnim=ValueAnimator.ofFloat(from,to);
  verticalAnim.setDuration(THEME_SLIDE_MS);
  verticalAnim.setInterpolator(new DecelerateInterpolator(1.4f));
  verticalAnim.addUpdateListener(a->{verticalOffset=(Float)a.getAnimatedValue();invalidate();});
  verticalAnim.addListener(new AnimatorListenerAdapter(){
   boolean canceled;
   public void onAnimationCancel(Animator a){canceled=true;}
   public void onAnimationEnd(Animator a){
    if(canceled)return;
    verticalSwitching=false;verticalOffset=0f;
    Bitmap old=currentBmp;
    WallpaperCatalog.Item oldItem=currentItem;
    currentBmp=incomingBmp;incomingBmp=null;
    currentItem=incomingItem;incomingItem=null;currentItemForBitmap=currentItem;
    if(old!=null&&old!=currentBmp)old.recycle();
    if(currentItem!=null){
     String oldTheme=theme;
     theme=currentItem.theme;
     // 确保主题当前 ID 与目标一致
     if(WallpaperCatalog.THEME_LANDSCAPE.equals(theme))curLandscape=currentItem.id;
     else if(WallpaperCatalog.THEME_PLANET.equals(theme))curPlanet=currentItem.id;
     onSwitchSucceeded();
     showThemeLabel(WallpaperCatalog.themeName(theme));
     Log.i(TAG,"theme switch "+oldTheme+"->"+theme+" id="+currentItem.id);
    }
    invalidate();
   }
  });
  verticalAnim.start();
 }

 private void animateVerticalBack(){
  if(verticalDragging)return;
  verticalSwitching=true;
  float from=verticalOffset;
  if(Math.abs(from)<0.5f){verticalOffset=0f;verticalSwitching=false;invalidate();return;}
  if(verticalAnim!=null)verticalAnim.cancel();
  verticalAnim=ValueAnimator.ofFloat(from,0f);
  verticalAnim.setDuration(300L);
  verticalAnim.setInterpolator(new OvershootInterpolator(1.1f));
  verticalAnim.addUpdateListener(a->{verticalOffset=(Float)a.getAnimatedValue();invalidate();});
  verticalAnim.addListener(new AnimatorListenerAdapter(){
   public void onAnimationEnd(Animator a){verticalSwitching=false;verticalOffset=0f;invalidate();}
  });
  verticalAnim.start();
 }

 private void showThemeLabel(String name){
  themeLabelText=name;themeLabelAlpha=1f;
  ui.removeCallbacks(themeLabelFadeR);ui.removeCallbacks(themeLabelFadeR);
  if(themeLabelAnim!=null){themeLabelAnim.cancel();themeLabelAnim=null;}
  invalidate();
  ui.postDelayed(themeLabelFadeR,THEME_LABEL_HOLD_MS);
 }

 private void fadeThemeLabel(){
  if(destroyed||themeLabelText==null)return;
  if(themeLabelAnim!=null)themeLabelAnim.cancel();
  themeLabelAnimating=true;
  themeLabelAnim=ValueAnimator.ofFloat(themeLabelAlpha,0f);
  themeLabelAnim.setDuration(THEME_LABEL_FADE_MS);
  themeLabelAnim.addUpdateListener(a->{themeLabelAlpha=(Float)a.getAnimatedValue();invalidate();});
  themeLabelAnim.addListener(new AnimatorListenerAdapter(){
   public void onAnimationEnd(Animator a){
    themeLabelAnimating=false;themeLabelText=null;themeLabelAlpha=0f;invalidate();
   }
  });
  themeLabelAnim.start();
 }

 // ---------- 触摸（P5.1：0~500ms 仅记录；500ms 起进度；3000ms 退出；严格互斥） ----------
 private float touchSlopDesign(){
  float slop=ViewConfiguration.get(getContext()).getScaledTouchSlop()/Math.max(0.1f,scale);
  return Math.max(8f,slop);
 }
 private static float hypot(float x,float y){return (float)Math.sqrt(x*x+y*y);}

 @Override public boolean onTouchEvent(MotionEvent e){
  if(destroyed)return true;
  float x=(e.getX()-offX)/scale,y=(e.getY()-offY)/scale;
  switch(e.getActionMasked()){
   case MotionEvent.ACTION_DOWN:
    if(asleep||getVisibility()!=VISIBLE){if(listener!=null)listener.onWake();return true;}
    if(e.getPointerCount()>1){multiTouch=true;cancelGesture();return true;}
    if(listener!=null)listener.onUserInteraction();
    if(pressing)return true;
    if(verticalSwitching||crossfading)return true; // 动画中忽略新单击/长按，不启动任何计时
    if(intercomActive&&HANGUP_RECT.contains(x,y)){hangupPressed=true;invalidate();return true;}
    downX=x;downY=y;downTime=SystemClock.uptimeMillis();
    pressing=true;longFired=false;tracking=true;verticalDragging=false;horizontalIgnored=false;pendingVerticalSwitch=false;
    longPressConfirmed=false;progressVisible=false;progressDrawCount=0;multiTouch=false;verticalOffset=0f;
    if(vt==null)vt=VelocityTracker.obtain();
    vt.clear();vt.addMovement(e);
    removeCallbacks(longPressR);removeCallbacks(progressStartR);removeCallbacks(progressR);
    postDelayed(longPressR,LONG_PRESS_MS);
    postDelayed(progressStartR,PROGRESS_DELAY_MS);
    // 0~500ms 不调用 invalidate、不绘制任何按压/进度提示
    return true;
   case MotionEvent.ACTION_POINTER_DOWN:
    multiTouch=true;
    boolean wasV0=verticalDragging;
    cancelGesture();
    if(wasV0)animateVerticalBack();
    Log.i(TAG,"gesture multi cancel");
    invalidate();
    return true;
   case MotionEvent.ACTION_MOVE:
    if(multiTouch||e.getPointerCount()>1){
     multiTouch=true;boolean wasV=verticalDragging;cancelGesture();if(wasV)animateVerticalBack();
     return true;
    }
    if(hangupPressed)return true;
    if(!tracking||longFired)return true;
    float dx=x-downX,dy=y-downY;
    float slop=touchSlopDesign();
    if(vt!=null)vt.addMovement(e);
    if(pressing&&hypot(dx,dy)>slop){
     pressing=false;progressVisible=false;longPressConfirmed=false;
     removeCallbacks(longPressR);removeCallbacks(progressStartR);removeCallbacks(progressR);
    }
    if(!verticalDragging&&!horizontalIgnored&&(Math.abs(dx)>slop||Math.abs(dy)>slop)){
     if(crossfading||verticalSwitching){horizontalIgnored=true;}
     else if(Math.abs(dy)>Math.abs(dx)*1.15f){
      verticalDragging=true;verticalDir=dy>=0?1:-1;
      ensureThemeLoaded(WallpaperCatalog.themeForSwipe(theme,verticalDir));
     }else{horizontalIgnored=true;} // 水平滑动忽略，不翻页不切图
    }
    if(verticalDragging){
     verticalOffset=Math.max(-DH*1.1f,Math.min(DH*1.1f,dy));
     int liveDir=verticalOffset>=0?1:-1;
     if(liveDir!=verticalDir){
      verticalDir=liveDir;
      ensureThemeLoaded(WallpaperCatalog.themeForSwipe(theme,verticalDir));
     }
     invalidate();
    }
    return true;
   case MotionEvent.ACTION_POINTER_UP:
    return true;
   case MotionEvent.ACTION_UP:
    if(multiTouch){multiTouch=false;boolean wasVM=verticalDragging;cancelGesture();if(wasVM)animateVerticalBack();invalidate();return true;}
    if(hangupPressed){
     hangupPressed=false;
     if(listener!=null)listener.onHangup();
     invalidate();return true;
    }
    long elapsed=SystemClock.uptimeMillis()-downTime;
    boolean wasLong=longFired,wasVertical=verticalDragging,wasHorizontal=horizontalIgnored,wasConfirmed=longPressConfirmed;
    int draws=progressDrawCount;
    float vy=0f;
    if(wasVertical&&vt!=null){vt.computeCurrentVelocity(1000);vy=vt.getYVelocity()/Math.max(0.001f,scale)/1000f;}
    if(wasLong){cancelGesture();return true;}
    if(wasVertical){
     cancelGesture();
     boolean sw=Math.abs(verticalOffset)>120f||(Math.abs(vy)>0.55f&&Math.abs(verticalOffset)>36f);
     if(sw){
      int dir=Math.abs(verticalOffset)>8f?(verticalOffset>0?1:-1):(vy>=0?1:-1);
      verticalDir=dir;
      String targetTheme=WallpaperCatalog.themeForSwipe(theme,dir);
      Log.i(TAG,"gesture vertical switch elapsed="+elapsed+" progressDraws="+draws);
      if(incomingBmp!=null&&incomingItem!=null&&targetTheme.equals(incomingItem.theme))startVerticalSwitch(dir);
      else{pendingVerticalSwitch=true;pendingVerticalDir=dir;ensureThemeLoaded(targetTheme);}
     }else{
      animateVerticalBack();
     }
    }else if(wasHorizontal){
     cancelGesture();
     Log.i(TAG,"gesture horizontal ignored elapsed="+elapsed+" progressDraws="+draws);
    }else{
     cancelGesture();
     boolean tap=WallpaperGesturePolicy.isTap(elapsed)&&!wasConfirmed&&progressDrawCount==0;
     if(tap){
      Log.i(TAG,"gesture tap elapsed="+elapsed+" progressDraws="+progressDrawCount);
      tapSwitch();
     }else{
      Log.i(TAG,"gesture longpress_cancel elapsed="+elapsed+" progressDraws="+progressDrawCount);
     }
    }
    invalidate();
    return true;
   case MotionEvent.ACTION_CANCEL:
    hangupPressed=false;multiTouch=false;
    boolean wasVC=verticalDragging;
    cancelGesture();
    if(wasVC)animateVerticalBack();
    invalidate();
    return true;
  }
  return true;
 }

 private void cancelGesture(){
  pressing=false;tracking=false;longFired=false;progressVisible=false;longPressConfirmed=false;
  verticalDragging=false;horizontalIgnored=false;
  removeCallbacks(longPressR);removeCallbacks(progressStartR);removeCallbacks(progressR);
  if(vt!=null){vt.recycle();vt=null;}
 }

 @Override protected void onDetachedFromWindow(){
  super.onDetachedFromWindow();
  cancelGesture();
 }

 @Override protected void onVisibilityChanged(View changedView,int visibility){
  super.onVisibilityChanged(changedView,visibility);
  if(visibility!=VISIBLE)cancelGesture();
 }

 // ---------- 绘制 ----------
 @Override protected void onDraw(Canvas c){
  c.drawColor(Color.BLACK);
  if(asleep)return; // 夜间/普通软熄屏：纯黑界面，不绘制壁纸/信息层/进度，停止视觉刷新
  float w=getWidth(),h=getHeight();
  if(w<=0||h<=0)return;
  scale=Math.min(w/DW,h/DH);
  offX=(w-DW*scale)/2f;offY=(h-DH*scale)/2f;
  c.save();c.translate(offX,offY);c.scale(scale,scale);
  c.save();c.clipRect(0,0,DW,DH);

  long now=System.currentTimeMillis();
  String clock=WallpaperText.clock(now);
  String date=WallpaperText.dateShort(now);
  String lunar=LunarCalendar.lunarText(now);

  if(verticalDragging||verticalSwitching||Math.abs(verticalOffset)>0.5f){
   int dir=verticalSwitching?(verticalDir>=0?1:-1):(Math.abs(verticalOffset)>0.5f?(verticalOffset>0?1:-1):(verticalDir>=0?1:-1));
   boolean incomingMatches=incomingItem!=null&&WallpaperCatalog.themeForSwipe(theme,dir).equals(incomingItem.theme);
   if(currentBmp!=null&&currentItem!=null){
    c.save();c.translate(0,verticalOffset);
    drawLayer(c,currentItem,currentBmp,lunar,date,clock);
    c.restore();
   }
   if(incomingMatches&&incomingBmp!=null&&incomingItem!=null){
    c.save();c.translate(0,verticalOffset-dir*DH);
    drawLayer(c,incomingItem,incomingBmp,lunar,date,clock);
    c.restore();
   }
  }else{
   if(currentBmp!=null&&currentItem!=null){
    drawLayer(c,currentItem,currentBmp,lunar,date,clock);
   }
   if(crossAlpha>0.001f&&incomingBmp!=null&&incomingItem!=null){
    int save=c.saveLayerAlpha(0,0,DW,DH,(int)(255f*Math.max(0f,Math.min(1f,crossAlpha))));
    drawLayer(c,incomingItem,incomingBmp,lunar,date,clock);
    c.restoreToCount(save);
   }
  }

  if(themeLabelText!=null&&themeLabelAlpha>0.001f&&!intercomActive){
   text.reset();text.setAntiAlias(true);text.setTypeface(RoundedFonts.rhrMedium());text.setTextSize(38f);
   text.setColor(Color.WHITE);text.setAlpha((int)(235f*themeLabelAlpha));text.setTextAlign(Paint.Align.CENTER);
   text.setShadowLayer(8f,0f,2f,0xAA000000);
   c.drawText(themeLabelText,800f,664f,text);
   text.clearShadowLayer();
  }
  if(intercomActive)drawCallBar(c);
  if(pressing&&progressVisible)drawExitProgress(c);
  c.restore();
  c.restore();
 }

 private void drawLayer(Canvas c,WallpaperCatalog.Item item,Bitmap bmp,String lunar,String date,String clock){
  if(bmp!=null)c.drawBitmap(bmp,0,0,null);
  else c.drawColor(Color.BLACK);
  if(WallpaperCatalog.STYLE_NEWYEAR.equals(item.style)){drawNewYear(c,lunar,date,clock);return;}
  boolean mask=WallpaperCatalog.STYLE_DAWN.equals(item.style)||WallpaperCatalog.STYLE_ELEGANT.equals(item.style);
  if(mask){
   fill.reset();fill.setAntiAlias(true);
   fill.setShader(new LinearGradient(0,0,DW,0,
    new int[]{0xE0051321,0xBA051321,0x0A051321,0x00051321},
    new float[]{0f,0.43f,0.74f,1f},Shader.TileMode.CLAMP));
   c.drawRect(0,0,DW,DH,fill);
   fill.setShader(null);
  }
  if(WallpaperCatalog.STYLE_HORIZON.equals(item.style))drawHorizon(c,lunar,date,clock);
  else if(WallpaperCatalog.STYLE_CLASSIC.equals(item.style))drawClassic(c,lunar,date,clock,false);
  else if(WallpaperCatalog.STYLE_ELEGANT.equals(item.style))drawClassic(c,lunar,date,clock,true);
  else drawMinimal(c,lunar,date,clock,WallpaperCatalog.STYLE_DAWN.equals(item.style));
 }

 // ---------- P6.1 新年主题：单张静态底图 + 左侧信息区实时绘制 ----------
 private static boolean nyLatin(char ch){return ch<0x2E80;}

 private void nySetPaint(Typeface tf,float size,int color,float scaleX,float spacing){
  text.reset();text.setAntiAlias(true);text.setSubpixelText(true);text.setTypeface(tf);text.setTextSize(size);
  text.setColor(color);text.setTextAlign(Paint.Align.LEFT);text.setTextScaleX(scaleX);text.setLetterSpacing(spacing);
  // 参考图的中文笔画略粗于 RHR Bold：仅新年排版的中文 run 使用轻微合成加粗，不改其他主题。
  text.setFakeBoldText(tf==RoundedFonts.rhrBold());
  text.setStyle(Paint.Style.FILL);text.setShadowLayer(4.2f,0f,2f,0x66000000);
 }

 private float nyTextWidth(String s,Typeface tf,float size,float scaleX,float spacing){
  if(s==null||s.isEmpty())return 0f;
  nySetPaint(tf,size,NY_CREAM,scaleX,spacing);
  float w=text.measureText(s);
  text.clearShadowLayer();
  return w;
 }

 /** 混合中西文段（数字/字母用 Baloo 2 ExtraBold，中文用 Resource Han Rounded Bold）的排版宽度。 */
 private float nyMixedWidth(String s,float latinSize,float cjkSize,float latinScaleX){
  if(s==null||s.isEmpty())return 0f;
  float w=0f;int i=0;
  while(i<s.length()){
   boolean lat=nyLatin(s.charAt(i));
   int j=i+1;while(j<s.length()&&nyLatin(s.charAt(j))==lat)j++;
   nySetPaint(lat?RoundedFonts.baloo():RoundedFonts.rhrBold(),lat?latinSize:cjkSize,NY_CREAM,lat?latinScaleX:1f,0f);
   w+=text.measureText(s,i,j);i=j;
  }
  text.clearShadowLayer();
  return w;
 }

 private void nyDrawMixed(Canvas c,String s,float x,float baseline,float latinSize,float cjkSize,float latinScaleX,int color){
  if(s==null||s.isEmpty())return;
  int i=0;
  while(i<s.length()){
   boolean lat=nyLatin(s.charAt(i));
   int j=i+1;while(j<s.length()&&nyLatin(s.charAt(j))==lat)j++;
   nySetPaint(lat?RoundedFonts.baloo():RoundedFonts.rhrBold(),lat?latinSize:cjkSize,color,lat?latinScaleX:1f,0f);
   c.drawText(s,i,j,x,baseline,text);
   x+=text.measureText(s,i,j);i=j;
  }
  text.clearShadowLayer();
 }

 private void drawNewYear(Canvas c,String lunar,String date,String clock){
  drawNewYearClock(c,clock);
  drawNewYearDate(c,date);
  drawNewYearLunar(c,lunar);
  drawNewYearWeather(c);
 }

 /** 奶白色超大圆润粗体时间：Baloo 2 ExtraBold 横向收紧；冒号按参考图绘制为两枚圆点。 */
 private void drawNewYearClock(Canvas c,String clock){
  if(clock==null||clock.length()<5)return;
  String hh=clock.substring(0,2),mm=clock.substring(3,5);
  nySetPaint(RoundedFonts.baloo(),NY_TIME_SIZE,NY_CREAM,NY_TIME_SCALE_X,NY_TIME_SPACING);
  float wh=text.measureText(hh),wm=text.measureText(mm);
  float total=wh+NY_COLON_ZONE+wm;
  float left=NY_TIME_CX-total/2f;
  text.getTextBounds("08",0,2,inkRect);
  float baseline=NY_TIME_CY-(inkRect.top+inkRect.bottom)/2f;
  c.drawText(hh,left,baseline,text);
  float colonCx=left+wh+NY_COLON_ZONE/2f;
  fill.reset();fill.setAntiAlias(true);fill.setStyle(Paint.Style.FILL);fill.setShader(null);fill.setColor(NY_CREAM);
  fill.setShadowLayer(4.2f,0f,2f,0x66000000);
  c.drawCircle(colonCx,NY_TIME_CY-33f,NY_COLON_R,fill);
  c.drawCircle(colonCx,NY_TIME_CY+32.5f,NY_COLON_R,fill);
  fill.clearShadowLayer();
  c.drawText(mm,left+wh+NY_COLON_ZONE,baseline,text);
  text.clearShadowLayer();
 }

 /** 奶白色公历日期及星期：数字 Baloo 2 ExtraBold + 中文 Resource Han Rounded Bold。 */
 private void drawNewYearDate(Canvas c,String date){
  if(date==null||date.trim().isEmpty())return;
  String[] parts=date.trim().split("\\s+",2);
  float latin=NY_DATE_LATIN,cjk=NY_DATE_CJK,gap=parts.length>1?NY_DATE_GAP:0f;
  float w0=nyMixedWidth(parts[0],latin,cjk,NY_DATE_LATIN_SCALE_X);
  float w1=parts.length>1?nyMixedWidth(parts[1],latin,cjk,NY_DATE_LATIN_SCALE_X):0f;
  float total=w0+gap+w1;
  if(total>NY_INFO_MAX_W){
   float f=NY_INFO_MAX_W/total;latin*=f;cjk*=f;gap*=f;w0*=f;w1*=f;total=NY_INFO_MAX_W;
  }
  nySetPaint(RoundedFonts.rhrBold(),cjk,NY_CREAM,1f,0f);
  text.getTextBounds("星",0,1,inkRect);
  float baseline=NY_DATE_CY-(inkRect.top+inkRect.bottom)/2f;
  text.clearShadowLayer();
  float x=NY_DATE_CX-total/2f;
  nyDrawMixed(c,parts[0],x,baseline,latin,cjk,NY_DATE_LATIN_SCALE_X,NY_CREAM);
  x+=w0;
  if(parts.length>1){x+=gap;nyDrawMixed(c,parts[1],x,baseline,latin,cjk,NY_DATE_LATIN_SCALE_X,NY_CREAM);}
 }

 /** 金黄色农历日期：Resource Han Rounded Bold，长格式自动缩放适应左侧信息区。 */
 private void drawNewYearLunar(Canvas c,String lunar){
  if(lunar==null||lunar.isEmpty())return;
  float size=NY_LUNAR_SIZE;
  float w=nyTextWidth(lunar,RoundedFonts.rhrBold(),size,1f,0f);
  if(w>NY_INFO_MAX_W){float f=NY_INFO_MAX_W/w;size*=f;w*=f;}
  nySetPaint(RoundedFonts.rhrBold(),size,NY_GOLD,1f,0f);
  text.getTextBounds("农",0,1,inkRect);
  float baseline=NY_LUNAR_CY-(inkRect.top+inkRect.bottom)/2f;
  c.drawText(lunar,NY_CX-w/2f,baseline,text);
  text.clearShadowLayer();
 }

 /** 天气：金黄色天气图标 + 奶白色天气文字（晴/阴/雨/雪/雷/雾等沿用现有矢量图标）。 */
 private void drawNewYearWeather(Canvas c){
  boolean hasData=weather!=null&&weather.hasData&&weather.text!=null&&!weather.text.trim().isEmpty();
  String label,temp="";
  if(hasData){
   String wt=weather.text.trim();
   int sp=wt.lastIndexOf(' ');
   if(sp>0){label=wt.substring(0,sp).trim();temp=wt.substring(sp+1).trim();}
   else label=wt;
  }else label=WallpaperText.weatherMissing();
  boolean hasIcon=hasData&&weather.icon!=null&&!weather.icon.isEmpty();
  float scale=1f;
  float iconW=hasIcon?NY_WEATHER_ICON:0f,iconGap=hasIcon?NY_WEATHER_ICON_GAP:0f;
  float cjk=NY_WEATHER_CJK,latin=NY_WEATHER_LATIN;
  float lw=nyTextWidth(label,RoundedFonts.rhrBold(),cjk,1f,0f);
  float tw=temp.isEmpty()?0f:nyTextWidth(temp,RoundedFonts.baloo(),latin,NY_WEATHER_LATIN_SCALE_X,0f);
  float labelGap=temp.isEmpty()?0f:NY_WEATHER_LABEL_GAP;
  float total=iconW+iconGap+lw+labelGap+tw;
  if(total>NY_INFO_MAX_W){
   scale=NY_INFO_MAX_W/total;
   iconW*=scale;iconGap*=scale;cjk*=scale;latin*=scale;labelGap*=scale;
   lw=nyTextWidth(label,RoundedFonts.rhrBold(),cjk,1f,0f);
   tw=temp.isEmpty()?0f:nyTextWidth(temp,RoundedFonts.baloo(),latin,NY_WEATHER_LATIN_SCALE_X,0f);
   total=iconW+iconGap+lw+labelGap+tw;
  }
  float x=NY_WEATHER_CX-total/2f;
  if(hasIcon){
   drawWeatherIcon(c,weather.icon,x+iconW/2f,NY_WEATHER_CY,NY_ICON_GOLD,true,scale);
   x+=iconW+iconGap;
  }
  nySetPaint(RoundedFonts.rhrBold(),cjk,NY_CREAM,1f,0f);
  text.getTextBounds("晴",0,1,inkRect);
  float baseline=NY_WEATHER_CY-(inkRect.top+inkRect.bottom)/2f;
  text.clearShadowLayer();
  nyDrawMixed(c,label,x,baseline,latin,cjk,NY_WEATHER_LATIN_SCALE_X,NY_CREAM);
  x+=lw;
  if(!temp.isEmpty()){x+=labelGap;nyDrawMixed(c,temp,x,baseline,latin,cjk,NY_WEATHER_LATIN_SCALE_X,NY_CREAM);}
 }

 private void txt(Canvas c,String s,float x,float baseline,float size,Typeface tf,int color,Paint.Align align){
  text.reset();text.setAntiAlias(true);text.setTypeface(tf);text.setTextSize(size);text.setColor(color);text.setTextAlign(align);text.setStyle(Paint.Style.FILL);
  text.setShadowLayer(Math.max(1f,size*0.025f),0f,Math.max(1f,size*0.012f),0x99000000);
  c.drawText(s,x,baseline,text);
  text.clearShadowLayer();
 }

 /** 长文本自适应：先缩字距/字号，优先保证农历/日期完整。 */
 private float fitSize(String s,float size,Typeface tf,float maxW,float minSize){
  text.reset();text.setAntiAlias(true);text.setTypeface(tf);text.setTextSize(size);
  float w=text.measureText(s);
  if(w<=maxW)return size;
  float sz=size*maxW/Math.max(1f,w);
  return Math.max(minSize,sz);
 }

 private void drawFit(Canvas c,String s,float x,float baseline,float size,Typeface tf,int color,Paint.Align align,float maxW,float minSize){
  float sz=fitSize(s,size,tf,maxW,minSize);
  txt(c,s,x,baseline,sz,tf,color,align);
 }

 private void drawHorizon(Canvas c,String lunar,String date,String clock){
  String merged=date+(lunar.isEmpty()?"":"　"+lunar);
  drawFit(c,merged,800f,113f,61f,RoundedFonts.sansCjk(),Color.WHITE,Paint.Align.CENTER,1460f,42f);
  drawFit(c,clock,800f,411f,320f,RoundedFonts.inter(),0xFFBCE7FF,Paint.Align.CENTER,1460f,220f);
  drawWeather(c,686f,503f,738f,522f,49f,RoundedFonts.sansCjk(),Color.WHITE,600f);
 }

 private void drawClassic(Canvas c,String lunar,String date,String clock,boolean elegant){
  drawFit(c,clock,439f,345f,291f,RoundedFonts.bodoni(),0xFFFFF4D9,Paint.Align.CENTER,740f,210f);
  String merged=date+(lunar.isEmpty()?"":"　"+lunar);
  // 农历新格式较长：限制最大宽度在星球构图左侧安全区，避免与星球/环重叠
  drawFit(c,merged,439f,462f,55f,RoundedFonts.serifCjk(),Color.WHITE,Paint.Align.CENTER,680f,36f);
  drawWeather(c,323f,541f,375f,560f,49f,RoundedFonts.serifCjk(),elegant?0xFFFFDE8A:Color.WHITE,650f);
 }

 private void drawMinimal(Canvas c,String lunar,String date,String clock,boolean warm){
  drawFit(c,date,82f,146f,63f,RoundedFonts.sansCjk(),Color.WHITE,Paint.Align.LEFT,440f,42f);
  drawWeather(c,556f,123f,608f,142f,49f,RoundedFonts.sansCjk(),warm?0xFFFFDE8A:Color.WHITE,560f);
  drawFit(c,clock,74f,490f,411f,RoundedFonts.barlow(),warm?0xFFFFF4D9:0xFFBCE7FF,Paint.Align.LEFT,980f,280f);
  if(!lunar.isEmpty())drawFit(c,lunar,88f,625f,97f,RoundedFonts.sansCjk(),Color.WHITE,Paint.Align.LEFT,820f,60f);
 }

 private void drawWeather(Canvas c,float iconX,float iconY,float textX,float baseline,float size,Typeface tf,int color,float maxW){
  String s;
  if(weather==null||!weather.hasData||weather.text==null||weather.text.isEmpty()){
   s=WallpaperText.weatherMissing();
   drawFit(c,s,textX,baseline,size,tf,color,Paint.Align.LEFT,maxW,34f);
   return;
  }
  s=weather.text;
  if(weather.icon!=null&&!weather.icon.isEmpty())drawWeatherIcon(c,weather.icon,iconX,iconY,0xFFFFCE5C);
  drawFit(c,s,textX,baseline,size,tf,color,Paint.Align.LEFT,maxW,34f);
 }

 private void drawWeatherIcon(Canvas c,String type,float cx,float cy,int color){drawWeatherIcon(c,type,cx,cy,color,false,1f);}

 private void drawWeatherIcon(Canvas c,String type,float cx,float cy,int color,boolean newYear,float rowScale){
  fill.reset();fill.setAntiAlias(true);fill.setColor(color);fill.setStyle(Paint.Style.FILL);fill.setShader(null);
  stroke.reset();stroke.setAntiAlias(true);stroke.setColor(color);stroke.setStyle(Paint.Style.STROKE);stroke.setStrokeWidth(newYear?6.5f:4.5f);
  stroke.setStrokeCap(Paint.Cap.ROUND);stroke.setStrokeJoin(Paint.Join.ROUND);stroke.setShader(null);
  if(newYear){
   fill.setShadowLayer(4.2f,0f,2f,0x55000000);
   stroke.setShadowLayer(4.2f,0f,2f,0x55000000);
  }
  c.save();c.translate(cx,cy);
  if(newYear&&!WeatherModel.ICON_SUN.equals(type))c.scale(1.18f*rowScale,1.18f*rowScale);
  else if(newYear)c.scale(rowScale,rowScale);
  if(WeatherModel.ICON_SUN.equals(type)){
   if(newYear){
    // 参考图：实心圆 r=17，8 条圆头光芒，整体约 70×70，颜色更饱和金黄。
    c.drawCircle(0,0,17f,fill);
    for(int i=0;i<8;i++){
     double a=Math.toRadians(i*45);
     float dx=(float)Math.cos(a),dy=(float)Math.sin(a);
     c.drawLine(dx*28.5f,dy*28.5f,dx*32f,dy*32f,stroke);
    }
   }else{
    c.drawCircle(0,0,13f,fill);
    for(int i=0;i<8;i++){
     double a=Math.toRadians(i*45);
     float dx=(float)Math.cos(a),dy=(float)Math.sin(a);
     c.drawLine(dx*21f,dy*21f,dx*29f,dy*29f,stroke);
    }
   }
  }else if(WeatherModel.ICON_MOON.equals(type)){
   Path outer=new Path();outer.addCircle(0,0,19f,Path.Direction.CW);
   Path inner=new Path();inner.addCircle(8f,-5f,16f,Path.Direction.CW);
   path.reset();path.op(outer,inner,Path.Op.DIFFERENCE);
   c.drawPath(path,fill);
  }else if(WeatherModel.ICON_RAIN.equals(type)||WeatherModel.ICON_SNOW.equals(type)||WeatherModel.ICON_THUNDER.equals(type)){
   drawCloudPath(c,fill);
   if(WeatherModel.ICON_RAIN.equals(type)){
    for(int i=-1;i<=1;i++)c.drawLine(i*11f,15f,i*11f-3f,25f,stroke);
   }else if(WeatherModel.ICON_SNOW.equals(type)){
    for(int i=-1;i<=1;i++){
     float x=i*12f,y=20f;
     c.drawLine(x-4f,y,x+4f,y,stroke);c.drawLine(x,y-4f,x,y+4f,stroke);
     c.drawLine(x-3f,y-3f,x+3f,y+3f,stroke);c.drawLine(x-3f,y+3f,x+3f,y-3f,stroke);
    }
   }else{
    Path bolt=new Path();bolt.moveTo(2f,8f);bolt.lineTo(-7f,21f);bolt.lineTo(1f,21f);bolt.lineTo(-3f,32f);bolt.lineTo(10f,16f);bolt.lineTo(2f,16f);bolt.close();
    c.drawPath(bolt,fill);
   }
  }else if(WeatherModel.ICON_FOG.equals(type)){
   for(int i=0;i<3;i++)c.drawLine(-22f+i*3f,-10f+i*10f,22f-i*2f,-10f+i*10f,stroke);
  }else{
   drawCloudPath(c,fill);
  }
  c.restore();
  if(newYear){fill.clearShadowLayer();stroke.clearShadowLayer();}
 }

 private void drawCloudPath(Canvas c,Paint p){
  Path cloud=new Path();
  cloud.addCircle(-12f,0f,12f,Path.Direction.CW);
  cloud.addCircle(2f,-7f,16f,Path.Direction.CW);
  cloud.addCircle(16f,1f,11f,Path.Direction.CW);
  tmp.set(-22f,2f,24f,14f);cloud.addRoundRect(tmp,6f,6f,Path.Direction.CW);
  path.op(cloud,cloud,Path.Op.UNION);
  c.drawPath(cloud,p);
 }

 private void drawExitProgress(Canvas c){
  long elapsed=SystemClock.uptimeMillis()-downTime;
  float frac=WallpaperGesturePolicy.progress(elapsed);
  progressDrawCount++;
  fill.reset();fill.setAntiAlias(true);fill.setColor(0x66000000);fill.setShader(null);
  c.drawCircle(800f,360f,48f,fill);
  tmp.set(800f-34f,360f-34f,800f+34f,360f+34f);
  stroke.reset();stroke.setAntiAlias(true);stroke.setStyle(Paint.Style.STROKE);stroke.setStrokeWidth(5f);stroke.setStrokeCap(Paint.Cap.ROUND);stroke.setShader(null);
  stroke.setColor(0x55FFFFFF);c.drawArc(tmp,-90f,360f,false,stroke);
  stroke.setColor(0xF2FFFFFF);c.drawArc(tmp,-90f,360f*frac,false,stroke);
 }

 private void drawCallBar(Canvas c){
  fill.reset();fill.setAntiAlias(true);fill.setShader(null);fill.setColor(0xE6141416);
  tmp.set(440f,20f,1420f,82f);c.drawRoundRect(tmp,31f,31f,fill);
  fill.setColor(0xFF5CEBC0);c.drawCircle(478f,51f,6f,fill);
  String s=intercomLabel+(intercomTime.isEmpty()?"":" · "+intercomTime)+(muted?" · 已静音":"")+(intercomVideo?"":" · 视频已关");
  txt(c,s,500f,51f,26f,RoundedFonts.rhrBold(),0xFFF2F2F7,Paint.Align.LEFT);
  // 基线对齐修正
  fill.setColor(hangupPressed?0xFF5A2323:0xFF3A1A1A);
  c.drawRoundRect(HANGUP_RECT,23f,23f,fill);
  txt(c,"挂断",HANGUP_RECT.centerX(),56f,26f,RoundedFonts.rhrBold(),0xFFFF8B8B,Paint.Align.CENTER);
 }

 // ---------- 生命周期 ----------
 void destroy(){
  destroyed=true;
  cancelGesture();
  removeCallbacks(themeLabelFadeR);
  ui.removeCallbacksAndMessages(null);
  if(crossAnim!=null)crossAnim.cancel();
  if(verticalAnim!=null)verticalAnim.cancel();
  if(themeLabelAnim!=null)themeLabelAnim.cancel();
  loader.shutdownNow();
  if(currentBmp!=null){currentBmp.recycle();currentBmp=null;}
  if(incomingBmp!=null){incomingBmp.recycle();incomingBmp=null;}
 }
}
