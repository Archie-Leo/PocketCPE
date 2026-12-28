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
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * P3 专用模式横屏自绘界面（Apple StandBy 风格 + iOS 分页跟手交互）。
 * 逻辑坐标固定为 1600x720，按屏幕比例等比缩放并居中。
 * 所有图文均由 Canvas 动态绘制，无图片背景。
 * 动画只在手势/过渡/菜单交互期间运行，结束后停止重绘。
 */
public class StandbyView extends View {
 interface Listener {
  void onPageChanged(int page);
  void onLongPressRequested();
  void onMenuAction(int action);
  void onDismissMenu();
  void onWake();
  void onUserInteraction();
  void onHangup();
 }

 static final int ACTION_LOCK=0,ACTION_NIGHT=1,ACTION_SCREEN_MODE=2,ACTION_MODE=3,ACTION_CLOSE=4,ACTION_EXIT=5,ACTION_INTERCOM=6,ACTION_WALLPAPER=7;

 // 设计坐标常量
 static final float DW=1600f,DH=720f;
 static final float LEFT_CX=500f,RING_CX=1225f,RING_CY=290f,RING_R=190f,RING_STROKE=40f;

 // 配色
 static final int[] APRICOT={0xFFFFE6C2,0xFFFFC08F,0xFFFF8C64};
 static final int[] APRICOT_DATE={0xFFFFC299,0xFFFF9E74};
 static final int[] MINT={0xFFA6F7C5,0xFF5FF0CF,0xFF22DFC8};
 static final int[] MINT_TEXT={0xFF9CF5C1,0xFF3DE8CA};
 static final int TRACK=0xFF0E3D36;
 static final int GRAY=0xFF8E8E93,LIGHT_GRAY=0xFFB9B9BE,WHITE=0xFFFFFFFF;
 static final int DOT_OFF=0xFF2E2E32,DOT_ON=0xFF5CEBC0;

 private DeviceData data;
 private Listener listener;

 // 由 Start 写入的状态
 boolean locked,nightMode,modeActive,menuOpen,asleep;
 boolean intercomEnabled,intercomActive,intercomMuted,intercomVideo=true;
 String intercomLabel="",intercomTime="";
 private boolean hangupPressed;
 String screenModeLabel="定时熄屏";
 String screenModeName="TIMED";
 String notice;

 private float scale=1f,offX=0f,offY=0f;

 private final Paint fillPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Paint bitmapPaint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
 private final Paint strokePaint=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Paint textPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
 private final RectF arcRect=new RectF();
 private final RectF tmpRect=new RectF();
 private final RectF scaledRect=new RectF();
 private final Rect textBounds=new Rect();
 private final Rect dstRect=new Rect();
 private final Rect srcRect=new Rect();
 private final Path path=new Path();

 private final Typeface tfBlack=Typeface.create("sans-serif-black",Typeface.BOLD);
 private final Typeface tfBold=Typeface.create("sans-serif",Typeface.BOLD);
 private final Typeface tfMedium=Typeface.create("sans-serif-medium",Typeface.NORMAL);

 // 分页状态：scroll 为连续滚动位置（0..PAGES-1），page 为已停靠页
 private int page=0;
 private float scroll=0f;
 private boolean dragging,tracking;
 private float dragStartScroll;
 private VelocityTracker velocityTracker;
 private ValueAnimator settleAnim;

 // 菜单与按压动画（0..1）
 private float menuAnim=0f;
 private ValueAnimator menuAnimator;
 private float pressAnim=0f;
 private ValueAnimator pressAnimator;
 private int pressedButton=-1;

 // 手势状态
 private float downX,downY;
 private long downTime;
 private boolean pressing,longFired;
 private final float slop=24f;
 private final RectF[] menuRects=new RectF[7]; // 0=壁纸预览卡片；1..6=六张功能卡片
 private final int[] menuActions={ACTION_MODE,ACTION_NIGHT,ACTION_LOCK,ACTION_SCREEN_MODE,ACTION_INTERCOM,ACTION_EXIT};
 private static final float MENU_LEFT=72f,MENU_RIGHT=48f,MENU_TOP=108f,MENU_BOTTOM=44f,MENU_GAP=20f,MENU_ROW_GAP=18f,MENU_COL_GAP=18f;
 private static final float PREVIEW_W=590f;
 private static final float CLOSE_CX=1536f,CLOSE_CY=62f,CLOSE_R=26f;
 private static final RectF HANGUP_RECT=new RectF(1236,28,1400,74);
 private static final RectF CLOSE_HIT=new RectF(CLOSE_CX-48f,CLOSE_CY-48f,CLOSE_CX+48f,CLOSE_CY+48f);
 private static final int CARD_BG=0xFF1C1C1E,DOT_GREEN=0xFF81E68A;
 private final float[] dotAlpha=new float[6];
 private final boolean[] dotOn=new boolean[6];
 private ValueAnimator[] dotAnims=new ValueAnimator[6];
 private final Path cardPath=new Path();
 String wallpaperTheme=WallpaperCatalog.THEME_PLANET,wallpaperCurrentId=WallpaperCatalog.DEFAULT_PLANET;
 private Bitmap menuThumb;
 private String menuThumbId="";
 private ExecutorService thumbExec=Executors.newSingleThreadExecutor();
 private final Handler thumbH=new Handler(Looper.getMainLooper());

 public StandbyView(Context c,DeviceData data,Listener l){
  super(c);
  this.data=data;this.listener=l;
  setBackgroundColor(Color.BLACK);
  RoundedFonts.init(c);
  for(int i=0;i<menuRects.length;i++)menuRects[i]=new RectF();
  layoutMenu();
 }

 private void layoutMenu(){
  float contentW=DW-MENU_LEFT-MENU_RIGHT;
  float rightW=contentW-MENU_GAP-PREVIEW_W; // 870
  float cardW=(rightW-MENU_COL_GAP*2f)/3f; // 278
  float totalH=DH-MENU_TOP-MENU_BOTTOM; // 568
  float cardH=(totalH-MENU_ROW_GAP)/2f; // 275
  menuRects[0].set(MENU_LEFT,MENU_TOP,MENU_LEFT+PREVIEW_W,DH-MENU_BOTTOM);
  float rx=MENU_LEFT+PREVIEW_W+MENU_GAP;
  for(int i=0;i<6;i++){
   int col=i%3,row=i/3;
   float x=rx+col*(cardW+MENU_COL_GAP);
   float y=MENU_TOP+row*(cardH+MENU_ROW_GAP);
   menuRects[1+i].set(x,y,x+cardW,y+cardH);
  }
 }

 void setWallpaperState(String theme,String currentId){
  String t=WallpaperCatalog.normalizeTheme(theme);
  WallpaperCatalog.Item it=WallpaperCatalog.byId(currentId);
  String id=it!=null?it.id:WallpaperCatalog.defaultId(t);
  if(!t.equals(wallpaperTheme)||!id.equals(wallpaperCurrentId)){
   wallpaperTheme=t;wallpaperCurrentId=id;
   menuThumbId="";
   if(menuThumb!=null){menuThumb.recycle();menuThumb=null;}
   if(menuOpen)ensureMenuThumb();
   invalidate();
  }
 }

 void ensureMenuThumb(){
  WallpaperCatalog.Item it=WallpaperCatalog.byId(wallpaperCurrentId);
  if(it==null)it=WallpaperCatalog.byId(WallpaperCatalog.defaultId(wallpaperTheme));
  if(it==null)return;
  final String want=it.id;
  if(menuThumb!=null&&want.equals(menuThumbId))return;
  if(want.equals(menuThumbId))return; // 正在加载
  menuThumbId=want;
  final String path=it.path;
  thumbExec.execute(()->{
   Bitmap bm=null;
   try(InputStream in=getContext().getAssets().open(path)){
    BitmapFactory.Options o=new BitmapFactory.Options();
    o.inPreferredConfig=Bitmap.Config.ARGB_8888;o.inSampleSize=2;o.inScaled=false;
    bm=BitmapFactory.decodeStream(in,null,o);
   }catch(Throwable ignored){}
   final Bitmap got=bm;
   thumbH.post(()->{
    if(got==null)return;
    if(!want.equals(wallpaperCurrentId)&&!want.equals(menuThumbId)){got.recycle();return;}
    if(menuThumb!=null&&!menuThumb.isRecycled())menuThumb.recycle();
    menuThumb=got;menuThumbId=want;
    if(menuOpen)invalidate();
   });
  });
 }

 void release(){
  if(menuThumb!=null){menuThumb.recycle();menuThumb=null;}
  thumbExec.shutdownNow();
 }

 void refreshMenuDots(boolean animate){
  boolean[] target={modeActive,nightMode,locked,false,intercomEnabled,false};
  for(int i=0;i<6;i++){
   boolean on=target[i];
   boolean changed=on!=dotOn[i];
   dotOn[i]=on;
   float want=on?1f:0f;
   if(dotAnims[i]!=null){dotAnims[i].cancel();dotAnims[i]=null;}
   if(animate&&menuOpen&&(changed||Math.abs(dotAlpha[i]-want)>0.001f)){
    ValueAnimator a=ValueAnimator.ofFloat(dotAlpha[i],want);
    a.setDuration(180L);
    a.setInterpolator(new DecelerateInterpolator());
    final int idx=i;
    a.addUpdateListener(v->{dotAlpha[idx]=(Float)v.getAnimatedValue();if(menuOpen)invalidate();});
    dotAnims[i]=a;a.start();
   }else if(!menuOpen){
    dotAlpha[i]=0f;
   }else{
    dotAlpha[i]=want;
   }
  }
 }

 int page(){return page;}
 float scroll(){return scroll;}

 /** 由 Start 调用：菜单打开/关闭时的轻微缩放+淡入淡出。 */
 void setMenuOpen(boolean open){
  if(open==menuOpen)return;
  menuOpen=open;
  if(open){
   for(int i=0;i<6;i++){dotAlpha[i]=0f;if(dotAnims[i]!=null){dotAnims[i].cancel();dotAnims[i]=null;}}
   ensureMenuThumb();
   refreshMenuDots(true);
  }else{
   for(int i=0;i<6;i++){if(dotAnims[i]!=null){dotAnims[i].cancel();dotAnims[i]=null;}}
   if(pressedButton>=0){pressedButton=-1;pressAnim=0f;}
  }
  animateMenu(open?1f:0f,open?250L:180L);
 }

 void setPageImmediate(int p){
  page=UiModel.clampPage(p);
  scroll=page;
  if(settleAnim!=null){settleAnim.cancel();settleAnim=null;}
  invalidate();
 }

 private void animateMenu(float to,long dur){
  if(menuAnimator!=null)menuAnimator.cancel();
  menuAnimator=ValueAnimator.ofFloat(menuAnim,to);
  menuAnimator.setDuration(dur);
  menuAnimator.setInterpolator(new DecelerateInterpolator());
  menuAnimator.addUpdateListener(a->{menuAnim=(Float)a.getAnimatedValue();invalidate();});
  menuAnimator.start();
 }

 private void animatePress(float to,long dur){
  if(pressAnimator!=null)pressAnimator.cancel();
  pressAnimator=ValueAnimator.ofFloat(pressAnim,to);
  pressAnimator.setDuration(dur);
  pressAnimator.setInterpolator(new DecelerateInterpolator());
  final boolean clear=to<=0f;
  pressAnimator.addUpdateListener(a->{pressAnim=(Float)a.getAnimatedValue();invalidate();});
  pressAnimator.addListener(new AnimatorListenerAdapter(){
   public void onAnimationEnd(Animator a){
    if(clear){pressedButton=-1;pressAnim=0f;invalidate();}
   }
  });
  pressAnimator.start();
 }

 private void setPressedButton(int idx){
  if(idx==pressedButton)return;
  if(idx>=0){
   pressedButton=idx;
   animatePress(1f,100L);
  }else if(pressedButton>=0){
   if(pressAnimator!=null)pressAnimator.cancel();
   pressAnimator=ValueAnimator.ofFloat(pressAnim,0f);
   pressAnimator.setDuration(120L);
   pressAnimator.setInterpolator(new DecelerateInterpolator());
   pressAnimator.addUpdateListener(a->{pressAnim=(Float)a.getAnimatedValue();invalidate();});
   pressAnimator.addListener(new AnimatorListenerAdapter(){
    public void onAnimationEnd(Animator a){pressedButton=-1;pressAnim=0f;invalidate();}
   });
   pressAnimator.start();
  }
 }

 private final Runnable longPressRunnable=new Runnable(){
  public void run(){
   if(!pressing)return;
   pressing=false;longFired=true;
   invalidate();
   if(listener!=null)listener.onLongPressRequested();
  }
 };
 private final Runnable progressRunnable=new Runnable(){
  public void run(){
   if(!pressing)return;
   invalidate();
   postDelayed(this,120);
  }
 };

 // ---------- 触摸 ----------
 @Override public boolean onTouchEvent(MotionEvent e){
  float x=(e.getX()-offX)/scale,y=(e.getY()-offY)/scale;
  switch(e.getActionMasked()){
   case MotionEvent.ACTION_DOWN:
    if(asleep){if(listener!=null)listener.onWake();return true;}
    if(listener!=null)listener.onUserInteraction();
    if(intercomActive&&HANGUP_RECT.contains(x,y)){
     hangupPressed=true;invalidate();
     return true;
    }
    if(menuOpen){
     int hit=hitMenu(x,y);
     if(hit>=0)setPressedButton(hit);
     invalidate();
     return true;
    }
    // 若正在回落/翻页动画，抓住当前帧继续拖动
    if(settleAnim!=null){settleAnim.cancel();settleAnim=null;}
    dragging=false;
    downX=x;downY=y;downTime=SystemClock.uptimeMillis();
    pressing=true;longFired=false;tracking=true;
    dragStartScroll=scroll;
    if(velocityTracker==null)velocityTracker=VelocityTracker.obtain();
    velocityTracker.clear();
    velocityTracker.addMovement(e);
    removeCallbacks(longPressRunnable);removeCallbacks(progressRunnable);
    postDelayed(longPressRunnable,UiModel.LONG_PRESS_MS);
    postDelayed(progressRunnable,120);
    invalidate();
    return true;
   case MotionEvent.ACTION_MOVE:
    if(menuOpen||!tracking)return true;
    if(velocityTracker!=null)velocityTracker.addMovement(e);
    if(pressing&&(Math.abs(x-downX)>slop||Math.abs(y-downY)>slop)){
     pressing=false;removeCallbacks(longPressRunnable);removeCallbacks(progressRunnable);
    }
    if(!longFired){
     dragging=true;
     float dxDesign=x-downX;
     scroll=UiModel.rubber(dragStartScroll-dxDesign/DW);
     invalidate();
    }
    return true;
   case MotionEvent.ACTION_UP:
    if(hangupPressed){
     hangupPressed=false;
     if(listener!=null)listener.onHangup();
     invalidate();
     return true;
    }
    if(longFired){longFired=false;setPressedButton(-1);return true;}
    if(menuOpen){
     int hit=hitMenu(x,y);
     int down=pressedButton;
     setPressedButton(-1);
     if(hit>=0&&hit==down){
      if(hit==0)listener.onMenuAction(ACTION_WALLPAPER);
      else if(hit==7)listener.onMenuAction(ACTION_CLOSE);
      else if(hit>=1&&hit<=6)listener.onMenuAction(menuActions[hit-1]);
     }else if(hit<0&&down<0){
      if(listener!=null)listener.onDismissMenu();
     }
     invalidate();
     return true;
    }
    tracking=false;pressing=false;
    removeCallbacks(longPressRunnable);removeCallbacks(progressRunnable);
    float velocity=0f;
    if(velocityTracker!=null){
     velocityTracker.computeCurrentVelocity(1000);
     velocity=velocityTracker.getXVelocity()/Math.max(0.001f,scale)/1000f;
     velocityTracker.recycle();velocityTracker=null;
    }
    if(dragging){
     dragging=false;
     settleTo(UiModel.releaseTarget(scroll,velocity));
    }else{
     invalidate();
    }
    return true;
   case MotionEvent.ACTION_CANCEL:
    hangupPressed=false;
    pressing=false;longFired=false;tracking=false;
    if(velocityTracker!=null){velocityTracker.recycle();velocityTracker=null;}
    removeCallbacks(longPressRunnable);removeCallbacks(progressRunnable);
    if(dragging){dragging=false;settleTo(Math.round(scroll));}
    else invalidate();
    return true;
  }
  return true;
 }

 private int hitMenu(float x,float y){
  if(CLOSE_HIT.contains(x,y))return 7;
  for(int i=0;i<menuRects.length;i++)if(menuRects[i].contains(x,y))return i;
  return -1;
 }

 /** 松手后的过渡动画：250~350ms 减速曲线，结束后停在目标页且不再重绘。 */
 private void settleTo(int target){
  final int targetPage=UiModel.clampPage(target);
  final float from=scroll,to=targetPage;
  if(Math.abs(to-from)<0.0005f){
   scroll=to;invalidate();
   if(targetPage!=page){page=targetPage;if(listener!=null)listener.onPageChanged(page);}
   return;
  }
  if(settleAnim!=null)settleAnim.cancel();
  final ValueAnimator anim=ValueAnimator.ofFloat(from,to);
  anim.setDuration(UiModel.settleDuration(from,to));
  anim.setInterpolator(new DecelerateInterpolator(1.5f));
  anim.addUpdateListener(a->{scroll=(Float)a.getAnimatedValue();invalidate();});
  anim.addListener(new AnimatorListenerAdapter(){
   boolean canceled;
   public void onAnimationCancel(Animator a){canceled=true;}
   public void onAnimationEnd(Animator a){
    if(settleAnim==anim)settleAnim=null;
    if(canceled)return;
    scroll=targetPage;
    invalidate();
    if(targetPage!=page){page=targetPage;if(listener!=null)listener.onPageChanged(page);}
   }
  });
  settleAnim=anim;
  anim.start();
 }

 // ---------- 绘制 ----------
 @Override protected void onDraw(Canvas canvas){
  canvas.drawColor(Color.BLACK);
  if(asleep)return;
  float w=getWidth(),h=getHeight();
  if(w<=0||h<=0)return;
  scale=Math.min(w/DW,h/DH);
  offX=(w-DW*scale)/2f;offY=(h-DH*scale)/2f;
  canvas.save();
  canvas.translate(offX,offY);canvas.scale(scale,scale);

  if(data==null)data=new DeviceData();
  canvas.save();
  canvas.clipRect(0f,0f,DW,DH);
  int first=Math.max(0,(int)Math.floor(scroll));
  int last=Math.min(UiModel.PAGES-1,(int)Math.ceil(scroll));
  for(int p=first;p<=last;p++){
   canvas.save();
   canvas.translate((p-scroll)*DW,0f);
   drawPage(canvas,p);
   canvas.restore();
  }
  canvas.restore();

  drawDots(canvas);
  if(pressing)drawProgress(canvas);
  if(intercomActive)drawCallBar(canvas);
  if(notice!=null&&!menuOpen){
   setText(canvas,notice,800f,intercomActive?108f:52f,28f,tfMedium,GRAY,Paint.Align.CENTER,false);
  }
  if(menuAnim>0.005f)drawMenu(canvas,menuAnim);
  canvas.restore();
 }

 private void drawPage(Canvas c,int p){
  switch(UiModel.clampPage(p)){
   case 0:drawClockPage(c);break;
   case 1:drawNetworkPage(c);break;
   default:drawTrafficPage(c);break;
  }
 }

 // ---------- 通用绘制工具 ----------
 private LinearGradient vgrad(float y0,float y1,int...colors){
  float[] pos=new float[colors.length];
  for(int i=0;i<colors.length;i++)pos[i]=colors.length==1?0f:(float)i/(colors.length-1);
  return new LinearGradient(0,y0,0,y1,colors,pos,Shader.TileMode.CLAMP);
 }

 private void setText(Canvas c,String s,float x,float y,float size,Typeface tf,int color,Paint.Align align,boolean baselineGiven){
  textPaint.reset();
  textPaint.setAntiAlias(true);
  textPaint.setTypeface(tf);
  textPaint.setTextSize(size);
  textPaint.setColor(color);
  textPaint.setTextAlign(align);
  textPaint.setStyle(Paint.Style.FILL);
  if(baselineGiven)c.drawText(s,x,y,textPaint);
  else{
   Paint.FontMetrics fm=textPaint.getFontMetrics();
   c.drawText(s,x,y-(fm.ascent+fm.descent)/2f,textPaint);
  }
 }

 private void setTextShader(Canvas c,String s,float x,float y,float size,Typeface tf,Shader sh,Paint.Align align,boolean baselineGiven){
  textPaint.reset();
  textPaint.setAntiAlias(true);
  textPaint.setTypeface(tf);
  textPaint.setTextSize(size);
  textPaint.setShader(sh);
  textPaint.setColor(WHITE);
  textPaint.setTextAlign(align);
  textPaint.setStyle(Paint.Style.FILL);
  if(baselineGiven)c.drawText(s,x,y,textPaint);
  else{
   Paint.FontMetrics fm=textPaint.getFontMetrics();
   c.drawText(s,x,y-(fm.ascent+fm.descent)/2f,textPaint);
  }
 }

 private float measure(String s,float size,Typeface tf){
  textPaint.reset();textPaint.setAntiAlias(true);textPaint.setTypeface(tf);textPaint.setTextSize(size);
  return textPaint.measureText(s);
 }

 /** 数字以圆形小数点排版：小数点用填充圆绘制，其余字符用给定字体绘制。 */
 private float dotAdvance(float size){return size*0.26f;}
 private float dotRadius(float size){return size*0.062f;}

 private float numericWidth(String value,float size){
  textPaint.reset();textPaint.setAntiAlias(true);textPaint.setTypeface(tfBlack);textPaint.setTextSize(size);
  textPaint.setStyle(Paint.Style.FILL);
  float dot=dotAdvance(size);
  float w=0f;
  int start=0;
  for(int i=0;i<=value.length();i++){
   if(i==value.length()||value.charAt(i)=='.'){
    if(i>start)w+=textPaint.measureText(value,start,i);
    if(i<value.length())w+=dot;
    start=i+1;
   }
  }
  return w;
 }

 private void drawNumeric(Canvas c,String value,float left,float baseline,float size,float stroke,Shader sh){
  float dot=dotAdvance(size),r=dotRadius(size);
  textPaint.reset();textPaint.setAntiAlias(true);
  textPaint.setTypeface(tfBlack);textPaint.setTextSize(size);
  textPaint.setStyle(Paint.Style.FILL_AND_STROKE);
  textPaint.setStrokeJoin(Paint.Join.ROUND);textPaint.setStrokeCap(Paint.Cap.ROUND);
  textPaint.setStrokeWidth(stroke);
  textPaint.setShader(sh);textPaint.setColor(WHITE);
  textPaint.setTextAlign(Paint.Align.LEFT);
  fillPaint.reset();fillPaint.setAntiAlias(true);
  fillPaint.setShader(sh);fillPaint.setColor(WHITE);
  float x=left;int start=0;
  for(int i=0;i<=value.length();i++){
   if(i==value.length()||value.charAt(i)=='.'){
    if(i>start){c.drawText(value,start,i,x,baseline,textPaint);x+=textPaint.measureText(value,start,i);}
    if(i<value.length()){
     c.drawCircle(x+dot/2f,baseline-r,r,fillPaint);
     x+=dot;
    }
    start=i+1;
   }
  }
 }

 private void drawClockPage(Canvas c){
  long now=System.currentTimeMillis();
  drawBigClock(c,UiModel.clockText(now));
  String lunar=LunarCalendar.lunarText(now);
  String dateLine=UiModel.dateText(now)+(lunar.isEmpty()?"":"　"+lunar);
  float dateSize=56f;
  float dateW=measure(dateLine,dateSize,tfBold);
  float maxDateW=840f; // 左侧安全区：避开 60px 缺口并保持与右侧圆环间距
  if(dateW>maxDateW)dateSize=Math.max(44f,dateSize*maxDateW/dateW);
  setTextShader(c,dateLine,LEFT_CX,590f,dateSize,tfBold,vgrad(556f,628f,APRICOT_DATE),Paint.Align.CENTER,false);

  int pct=UiModel.batteryPercent(data.batteryLevel);
  drawRing(c,RING_CX,RING_CY,pct<=0?0:pct,MINT,pct<0);

  boolean online=data.apState==13;
  drawHotspotIcon(c,RING_CX,RING_CY-88f,online?MINT_TEXT[1]:0xFF2E6B60);
  String status=online?"热点在线":(data.apState==12?"热点启动中":(data.apState<0?"热点状态未知":"热点离线"));
  setText(c,status,RING_CX,RING_CY+8f,50f,tfBold,online?WHITE:LIGHT_GRAY,Paint.Align.CENTER,false);
  String clients=online?UiModel.clientsText(data.clients):null;
  if(clients!=null)setText(c,clients,RING_CX,RING_CY+70f,34f,tfMedium,0xFFB0B0B5,Paint.Align.CENTER,false);

  String line=UiModel.batteryLine(data.batteryLevel,data.temperature);
  if(line!=null){
   float textSize=50f,iconW=62f,iconH=30f,gap=16f;
   float tw=measure(line,textSize,tfBold);
   float total=iconW+gap+tw;
   float startX=RING_CX-total/2f;
   drawBatteryIcon(c,startX,RING_CY+330f,iconW,iconH,pct<=0?0:pct);
   LinearGradient sh=vgrad(RING_CY+315f,RING_CY+348f,MINT_TEXT);
   setTextShader(c,line,startX+iconW+gap,RING_CY+330f,textSize,tfBold,sh,Paint.Align.LEFT,false);
  }
 }

 /** 圆润时钟：加粗圆角描边 + 两个圆形冒号点。 */
 private void drawBigClock(Canvas c,String text){
  String hh=text.length()>=5?text.substring(0,2):text;
  String mm=text.length()>=5?text.substring(3,5):"";
  textPaint.reset();textPaint.setAntiAlias(true);textPaint.setTypeface(tfBlack);textPaint.setTextAlign(Paint.Align.LEFT);
  textPaint.setStyle(Paint.Style.FILL);
  float probe=100f;textPaint.setTextSize(probe);
  textPaint.getTextBounds("0",0,1,textBounds);
  float capRatio=textBounds.height()/probe;
  float maxW=930f,targetH=296f;
  float size=targetH/Math.max(0.1f,capRatio);
  textPaint.setTextSize(size);
  float gap=targetH*0.30f;
  float wh=textPaint.measureText(hh),wm=textPaint.measureText(mm);
  float rawW=wh+gap+wm;
  float sx=1f;
  if(rawW>maxW){
   sx=maxW/rawW;
   if(sx<0.84f){
    size*=sx/0.84f;sx=0.84f;
    gap=targetH*0.30f;
    textPaint.setTextSize(size);
    wh=textPaint.measureText(hh);wm=textPaint.measureText(mm);
    rawW=wh+gap+wm;
   }
  }
  textPaint.getTextBounds("0",0,1,textBounds);
  float baseline=350f-(textBounds.top+textBounds.bottom)/2f;
  float stroke=size*0.04f;
  LinearGradient sh=vgrad(190f,520f,APRICOT);
  textPaint.setStyle(Paint.Style.FILL_AND_STROKE);
  textPaint.setStrokeJoin(Paint.Join.ROUND);
  textPaint.setStrokeCap(Paint.Cap.ROUND);
  textPaint.setStrokeWidth(stroke);
  textPaint.setShader(sh);
  textPaint.setTextAlign(Paint.Align.LEFT);
  float hLocal=textBounds.height();
  float digitsTop=350f-hLocal/2f;
  float dotRadius=hLocal*0.105f;
  c.save();
  c.translate(LEFT_CX,0f);
  c.scale(sx,1f);
  float startX=-rawW/2f;
  c.drawText(hh,startX,baseline,textPaint);
  if(!mm.isEmpty())c.drawText(mm,startX+wh+gap,baseline,textPaint);
  c.restore();
  // 圆形冒号点：不随横向缩放变形
  float dotX=LEFT_CX+(startX+wh+gap/2f)*sx;
  fillPaint.reset();fillPaint.setAntiAlias(true);
  fillPaint.setShader(sh);fillPaint.setColor(WHITE);
  c.drawCircle(dotX,digitsTop+hLocal*0.46f,dotRadius,fillPaint);
  c.drawCircle(dotX,digitsTop+hLocal*0.765f,dotRadius,fillPaint);
 }

 private void drawRing(Canvas c,float cx,float cy,int pct,int[]palette,boolean unknown){
  arcRect.set(cx-RING_R,cy-RING_R,cx+RING_R,cy+RING_R);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(RING_STROKE);strokePaint.setStrokeCap(Paint.Cap.ROUND);
  strokePaint.setShader(null);strokePaint.setColor(TRACK);
  c.drawArc(arcRect,0f,360f,false,strokePaint);
  if(unknown||pct<=0)return;
  strokePaint.setShader(vgrad(cy-RING_R-RING_STROKE/2f,cy+RING_R+RING_STROKE/2f,palette));
  float sweep=Math.min(100,pct)/100f*360f;
  c.drawArc(arcRect,-90f,sweep,false,strokePaint);
 }

 private void drawBatteryIcon(Canvas c,float x,float cy,float w,float h,int pct){
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(5f);strokePaint.setStrokeJoin(Paint.Join.ROUND);
  strokePaint.setShader(null);strokePaint.setColor(MINT_TEXT[1]);
  tmpRect.set(x,cy-h/2f,x+w,cy+h/2f);
  c.drawRoundRect(tmpRect,10f,10f,strokePaint);
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setColor(MINT_TEXT[1]);
  tmpRect.set(x+w+5f,cy-6f,x+w+12f,cy+6f);
  c.drawRoundRect(tmpRect,3f,3f,fillPaint);
  if(pct>0){
   float inset=6f;
   float fw=(w-inset*2f)*Math.min(100,pct)/100f;
   if(fw>2f){
    fillPaint.setShader(new LinearGradient(x,0,x+w,0,0xFF8DF4BF,0xFF39E7CB,Shader.TileMode.CLAMP));
    tmpRect.set(x+inset,cy-h/2f+inset,x+inset+fw,cy+h/2f-inset);
    c.drawRoundRect(tmpRect,4f,4f,fillPaint);
   }
  }
 }

 /** 热点链环图标：两个胶囊环交错叠放，带真实缺口，非图片。 */
 private void drawHotspotIcon(Canvas c,float cx,float cy,int color){
  c.save();
  c.translate(cx,cy);
  c.rotate(-32f);
  float w=56f,h=30f,r=15f,sw=9f,ox=14f;
  Path a=new Path(),b=new Path();
  tmpRect.set(-ox-w/2f,-h/2f,-ox+w/2f,h/2f);a.addRoundRect(tmpRect,r,r,Path.Direction.CW);
  tmpRect.set(ox-w/2f,-h/2f,ox+w/2f,h/2f);b.addRoundRect(tmpRect,r,r,Path.Direction.CW);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(sw);strokePaint.setStrokeJoin(Paint.Join.ROUND);strokePaint.setStrokeCap(Paint.Cap.ROUND);
  strokePaint.setShader(null);strokePaint.setColor(color);
  c.drawPath(a,strokePaint);
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setColor(Color.BLACK);
  c.drawCircle(-ox,-h/2f,sw*0.95f,fillPaint);
  c.drawPath(b,strokePaint);
  c.drawCircle(ox,h/2f,sw*0.95f,fillPaint);
  path.reset();path.addCircle(ox,h/2f,sw*1.15f,Path.Direction.CW);
  c.save();c.clipPath(path);
  c.drawPath(a,strokePaint);
  c.restore();
  c.restore();
 }

 private void drawNetworkPage(Canvas c){
  setText(c,"实时下载",LEFT_CX,118f,34f,tfMedium,GRAY,Paint.Align.CENTER,false);
  drawSpeedValue(c,data.downMbps,LEFT_CX,272f,APRICOT,190f,370f,230f,640f,false);
  setText(c,"实时上传",LEFT_CX,452f,34f,tfMedium,GRAY,Paint.Align.CENTER,false);
  drawSpeedValue(c,data.upMbps,LEFT_CX,556f,MINT_TEXT,500f,610f,128f,420f,true);

  List<String> items=new ArrayList<>();
  if(data.signalLevel>=0)items.add("bars");
  if(data.netType!=null&&!data.netType.isEmpty())items.add("type");
  if(data.carrier!=null&&!data.carrier.isEmpty())items.add("carrier");
  if(data.apState==13&&data.clients>=0)items.add("clients");
  float total=0f;
  for(int i=0;i<items.size();i++){
   String k=items.get(i);
   total+=k.equals("bars")?86f:(k.equals("type")?108f:(k.equals("carrier")?60f:46f));
   if(i<items.size()-1)total+=26f;
  }
  float y=300f-total/2f;
  for(String k:items){
   if(k.equals("bars")){
    drawSignalBars(c,RING_CX,y+86f,data.signalLevel);
    y+=86f+26f;
   }else if(k.equals("type")){
    setTextShader(c,data.netType,RING_CX,y+54f,88f,tfBlack,vgrad(y+6f,y+104f,MINT),Paint.Align.CENTER,false);
    y+=108f+26f;
   }else if(k.equals("carrier")){
    setText(c,data.carrier,RING_CX,y+30f,42f,tfBold,WHITE,Paint.Align.CENTER,false);
    y+=60f+26f;
   }else{
    setText(c,data.clients+" 台设备已连接",RING_CX,y+23f,32f,tfMedium,LIGHT_GRAY,Paint.Align.CENTER,false);
    y+=46f+26f;
   }
  }
 }

 private void drawSpeedValue(Canvas c,double mbps,float cx,float cy,int[]palette,float gradTop,float gradBottom,float baseSize,float maxWidth,boolean smallUnit){
  drawValueUnit(c,UiModel.speedValue(mbps),"Mb/s",cx,cy,palette,gradTop,gradBottom,baseSize,smallUnit?36f:44f,maxWidth,LIGHT_GRAY,0.018f);
 }

 private void drawGbValue(Canvas c,String value,float cx,float cy,int[]palette,float gradTop,float gradBottom,float baseSize,float maxWidth){
  drawValueUnit(c,value,"GB",cx,cy,palette,gradTop,gradBottom,baseSize,44f,maxWidth,LIGHT_GRAY,0.018f);
 }

 /** 大号数字 + 小号单位组合，小数点绘制为圆点；未知显示 --。 */
 private void drawValueUnit(Canvas c,String value,String unit,float cx,float cy,int[]palette,float gradTop,float gradBottom,float baseSize,float unitSize,float maxWidth,int unitColor,float strokeRatio){
  boolean unknown=value.equals("--");
  float uw=measure(unit,unitSize,tfBold);
  if(unknown){
   float labelSize=unitSize+14f;
   float dw=measure(value,labelSize,tfBold);
   float total=dw+14f+uw;
   float startX=cx-total/2f;
   setText(c,value,startX,cy,labelSize,tfBold,LIGHT_GRAY,Paint.Align.LEFT,false);
   setText(c,unit,startX+dw+14f,cy,unitSize,tfBold,GRAY,Paint.Align.LEFT,false);
   return;
  }
  float numSize=baseSize;
  float stroke=numSize*strokeRatio;
  float vw=numericWidth(value,numSize);
  if(vw+14f+uw>maxWidth){
   numSize=baseSize*(maxWidth-uw-14f)/vw;
   stroke=numSize*strokeRatio;
   vw=numericWidth(value,numSize);
  }
  float total=vw+14f+uw;
  float startX=cx-total/2f;
  textPaint.reset();textPaint.setAntiAlias(true);textPaint.setTypeface(tfBlack);textPaint.setTextSize(numSize);
  textPaint.setStyle(Paint.Style.FILL);
  textPaint.getTextBounds("0123456789",0,10,textBounds);
  float baseline=cy-(textBounds.top+textBounds.bottom)/2f;
  drawNumeric(c,value,startX,baseline,numSize,stroke,vgrad(gradTop,gradBottom,palette));
  setText(c,unit,startX+vw+14f,baseline,unitSize,tfBold,unitColor,Paint.Align.LEFT,true);
 }

 private void drawSignalBars(Canvas c,float cx,float bottom,int level){
  float bw=16f,gap=13f,heights[]={18f,34f,52f,72f};
  float total=4*bw+3*gap;
  float x=cx-total/2f;
  LinearGradient sh=vgrad(bottom-72f,bottom,MINT_TEXT);
  for(int i=0;i<4;i++){
   float top=bottom-heights[i];
   tmpRect.set(x,top,x+bw,bottom);
   fillPaint.reset();fillPaint.setAntiAlias(true);
   if(i<level){fillPaint.setShader(sh);}else{fillPaint.setShader(null);fillPaint.setColor(0xFF26262A);}
   c.drawRoundRect(tmpRect,bw/2f,bw/2f,fillPaint);
   x+=bw+gap;
  }
 }

 private void drawTrafficPage(Canvas c){
  boolean hasPlan=data.planGb>0;
  boolean hasUsed=data.usedBytes>=0;
  boolean hasToday=data.todayBytes>=0;
  String label;String big;String sub="";
  if(hasPlan&&hasUsed){
   label="剩余流量";
   big=UiModel.gbValue(UiModel.remainingBytes(data.usedBytes,data.planGb));
   sub="已用 "+UiModel.gbValue(data.usedBytes)+" GB · 套餐 "+UiModel.trimNumber(data.planGb)+" GB";
  }else if(hasUsed){
   label="已用流量";
   big=UiModel.gbValue(data.usedBytes);
   sub="本月系统估算 · 含手机与热点";
  }else{
   label="流量统计";
   big="--";
   sub="系统统计暂不可用";
  }
  setText(c,label,LEFT_CX,118f,34f,tfMedium,GRAY,Paint.Align.CENTER,false);
  drawGbValue(c,big,LEFT_CX,268f,APRICOT,180f,360f,220f,560f);
  if(!sub.isEmpty())setText(c,sub,LEFT_CX,388f,32f,tfMedium,0xFFC2C2C7,Paint.Align.CENTER,false);
  if(hasToday){
   setText(c,"今日流量",LEFT_CX,468f,32f,tfMedium,GRAY,Paint.Align.CENTER,false);
   drawValueUnit(c,UiModel.gbValue(data.todayBytes),"GB",LEFT_CX,548f,MINT_TEXT,505f,590f,96f,40f,460f,0xFF9CF5C1,0.018f);
  }
  if(hasPlan&&hasUsed){
   int pct=UiModel.usedPercent(data.usedBytes,data.planGb);
   boolean warn=pct>=80;
   drawRing(c,RING_CX,RING_CY,pct,warn?APRICOT:MINT,false);
   setText(c,"套餐进度",RING_CX,RING_CY-62f,32f,tfMedium,GRAY,Paint.Align.CENTER,false);
   setText(c,pct+"%",RING_CX,RING_CY+10f,84f,tfBlack,WHITE,Paint.Align.CENTER,false);
   setText(c,"共 "+UiModel.trimNumber(data.planGb)+" GB",RING_CX,RING_CY+82f,30f,tfMedium,LIGHT_GRAY,Paint.Align.CENTER,false);
   if(pct>=80)setText(c,"已超出 80%",RING_CX,RING_CY+330f,32f,tfBold,0xFFFFB07A,Paint.Align.CENTER,false);
  }else if(hasUsed){
   setText(c,"未设置套餐",RING_CX,RING_CY-8f,42f,tfMedium,LIGHT_GRAY,Paint.Align.CENTER,false);
   setText(c,"可在管理网页填写额度",RING_CX,RING_CY+52f,28f,tfMedium,GRAY,Paint.Align.CENTER,false);
  }
 }

 private void drawDots(Canvas c){
  for(int i=0;i<UiModel.PAGES;i++){
   float x=800f+(i-1)*22f;
   float w=UiModel.dotWeight(scroll,i);
   fillPaint.reset();fillPaint.setAntiAlias(true);
   fillPaint.setShader(null);
   fillPaint.setColor(UiModel.mixColor(DOT_OFF,DOT_ON,w));
   c.drawCircle(x,694f,4.5f+1.5f*w,fillPaint);
  }
 }

 private void drawProgress(Canvas c){
  long elapsed=SystemClock.uptimeMillis()-downTime;
  float frac=Math.min(1f,elapsed/(float)UiModel.LONG_PRESS_MS);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(4.5f);strokePaint.setStrokeCap(Paint.Cap.ROUND);
  strokePaint.setShader(null);strokePaint.setColor(0x33FFFFFF);
  tmpRect.set(800f-15f,666f-15f,800f+15f,666f+15f);
  c.drawArc(tmpRect,-90f,360f,false,strokePaint);
  strokePaint.setColor(0xFF5CEBC0);
  c.drawArc(tmpRect,-90f,360f*frac,false,strokePaint);
 }

 private void drawCallBar(Canvas c){
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setColor(0xFF141416);
  tmpRect.set(440f,20f,1420f,82f);
  c.drawRoundRect(tmpRect,31f,31f,fillPaint);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(1.5f);strokePaint.setShader(null);strokePaint.setColor(0xFF2C2C30);
  c.drawRoundRect(tmpRect,31f,31f,strokePaint);
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);
  fillPaint.setColor(0xFF5CEBC0);
  c.drawCircle(478f,51f,6f,fillPaint);
  String txt=intercomLabel+(intercomTime.isEmpty()?"":" · "+intercomTime)+(intercomMuted?" · 已静音":"")+(intercomVideo?"":" · 视频已关");
  setText(c,txt,500f,51f,26f,tfBold,0xFFF2F2F7,Paint.Align.LEFT,false);
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);
  fillPaint.setColor(hangupPressed?0xFF5A2323:0xFF3A1A1A);
  c.drawRoundRect(HANGUP_RECT,23f,23f,fillPaint);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);
  strokePaint.setStrokeWidth(1.5f);strokePaint.setShader(null);strokePaint.setColor(0xFF7A2E2E);
  c.drawRoundRect(HANGUP_RECT,23f,23f,strokePaint);
  setText(c,"挂断",HANGUP_RECT.centerX(),HANGUP_RECT.centerY(),26f,tfBold,0xFFFF8B8B,Paint.Align.CENTER,false);
 }

 private RectF pressedRect(RectF r,int pressIndex){
  if(pressedButton==pressIndex&&pressAnim>0f){
   float s=1f-0.04f*pressAnim;
   scaledRect.set(r.centerX()-(r.width()/2f)*s,r.centerY()-(r.height()/2f)*s,
    r.centerX()+(r.width()/2f)*s,r.centerY()+(r.height()/2f)*s);
   return scaledRect;
  }
  scaledRect.set(r);
  return scaledRect;
 }

 private void drawMenu(Canvas c,float t){
  float tt=Math.max(0f,Math.min(1f,t));
  int alpha=(int)(255f*tt);
  // 纯黑背景 #000000 淡入并完全遮住仪表盘
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setColor(Color.BLACK);fillPaint.setAlpha(alpha);
  c.drawRect(0,0,DW,DH,fillPaint);
  int layer=c.saveLayerAlpha(0f,0f,DW,DH,alpha);
  // 250ms 淡入 + 0.96→1.00 轻微缩放
  float sc=0.96f+0.04f*tt;
  c.save();
  c.translate(800f,360f);c.scale(sc,sc);c.translate(-800f,-360f);

  drawPreviewCard(c,pressedRect(menuRects[0],0));
  String[] labels={
   "CPE 模式","夜间亮度","锁定触控",
   WallpaperText.screenModeCardLabel(screenModeName,screenModeLabel),
   "家庭对讲","退出界面"
  };
  boolean[] active={modeActive,nightMode,locked,false,intercomEnabled,false};
  for(int i=0;i<6;i++){
   drawMenuCard(c,i,pressedRect(menuRects[1+i],1+i),labels[i],active[i]);
  }
  drawCloseButton(c);
  c.restore();
  c.restoreToCount(layer);
 }

 private float centeredBaseline(float cy,float size,Typeface tf){
  textPaint.reset();textPaint.setAntiAlias(true);textPaint.setTypeface(tf);textPaint.setTextSize(size);
  Paint.FontMetrics m=textPaint.getFontMetrics();
  return cy-(m.ascent+m.descent)/2f;
 }

 private void drawPreviewCard(Canvas c,RectF r){
  cardPath.reset();cardPath.addRoundRect(r,30f,30f,Path.Direction.CW);
  c.save();c.clipPath(cardPath);
  c.drawColor(CARD_BG);
  WallpaperCatalog.Item it=WallpaperCatalog.byId(wallpaperCurrentId);
  if(it==null)it=WallpaperCatalog.byId(WallpaperCatalog.defaultId(wallpaperTheme));
  if(menuThumb!=null&&!menuThumb.isRecycled()&&it!=null&&it.id.equals(menuThumbId)){
   drawPreviewCover(c,menuThumb,r,it);
  }
  // 文字区域轻微暗色遮罩，保证可读性
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setShader(null);
  fillPaint.setShader(new LinearGradient(0f,r.top,0f,r.top+r.height()*0.58f,0x99000000,0x00000000,Shader.TileMode.CLAMP));
  c.drawRect(r,fillPaint);
  fillPaint.setShader(new LinearGradient(r.left,0f,r.left+r.width()*0.58f,0f,0x80000000,0x00000000,Shader.TileMode.CLAMP));
  c.drawRect(r,fillPaint);
  fillPaint.setShader(null);
  c.restore();

  float x=r.left+38f;
  float titleBase=r.top+94f;
  RoundedFonts.drawMixed(c,"壁纸模式",x,titleBase,52f,RoundedFonts.rhrBold(),RoundedFonts.varela(),Color.WHITE,Paint.Align.LEFT,true);
  float subBase=r.top+145f;
  RoundedFonts.drawMixed(c,WallpaperCatalog.themeName(wallpaperTheme),x,subBase,36f,RoundedFonts.rhrMedium(),RoundedFonts.varela(),0xFFB0B0B5,Paint.Align.LEFT,false);
 }

 /** 等比例裁切壁纸缩略图，保持主体构图（不拉伸）。 */
 private void drawPreviewCover(Canvas c,Bitmap bmp,RectF dst,WallpaperCatalog.Item it){
  float iw=bmp.getWidth(),ih=bmp.getHeight();
  float dstAspect=dst.width()/dst.height();
  float cropW,cropH;
  if(iw/ih>dstAspect){cropH=ih;cropW=ih*dstAspect;}
  else{cropW=iw;cropH=iw/dstAspect;}
  float zoom=1.05f,fx=0.5f,fy=0.5f;
  if(WallpaperCatalog.STYLE_HORIZON.equals(it.style)){
   boolean moon="P02".equals(it.id);
   zoom=moon?3.4f:2.8f;fx=moon?0.20f:0.25f;fy=moon?0.90f:0.88f;
  }else if(WallpaperCatalog.STYLE_CLASSIC.equals(it.style)||WallpaperCatalog.STYLE_MINIMAL.equals(it.style)){
   zoom=1.22f;fx=0.76f;fy=0.48f;
  }else{
   zoom=1.12f;fx=0.62f;fy=0.5f;
  }
  cropW/=zoom;cropH/=zoom;
  float px=iw*fx,py=ih*fy;
  float sx=Math.max(0f,Math.min(iw-cropW,px-cropW/2f));
  float sy=Math.max(0f,Math.min(ih-cropH,py-cropH/2f));
  srcRect.set((int)sx,(int)sy,(int)(sx+cropW),(int)(sy+cropH));
  dstRect.set((int)Math.ceil(dst.left),(int)Math.ceil(dst.top),(int)Math.floor(dst.right),(int)Math.floor(dst.bottom));
  c.drawBitmap(bmp,srcRect,dstRect,bitmapPaint);
 }

 private void drawMenuCard(Canvas c,int idx,RectF r,String label,boolean active){
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setColor(CARD_BG);fillPaint.setAlpha(255);
  c.drawRoundRect(r,30f,30f,fillPaint);
  float cx=r.centerX(),cy=r.centerY();
  drawMenuIcon(c,idx,cx,cy-26f);
  float base=centeredBaseline(cy+48f,42f,RoundedFonts.rhrBold());
  RoundedFonts.drawMixed(c,label,cx,base,42f,RoundedFonts.rhrBold(),RoundedFonts.varela(),Color.WHITE,Paint.Align.CENTER,true);
  float da=Math.max(0f,Math.min(1f,dotAlpha[idx]));
  if(idx<dotAlpha.length&&da>0.001f){
   fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setStyle(Paint.Style.FILL);
   fillPaint.setColor(DOT_GREEN);fillPaint.setAlpha((int)(255f*da));
   c.drawCircle(r.right-30f,r.top+30f,7.5f,fillPaint);
  }
 }

 private void drawCloseButton(Canvas c){
  float s=1f;
  if(pressedButton==7&&pressAnim>0f)s=1f-0.04f*pressAnim;
  c.save();c.translate(CLOSE_CX,CLOSE_CY);c.scale(s,s);
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setShader(null);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setColor(CARD_BG);fillPaint.setAlpha(255);
  c.drawCircle(0f,0f,CLOSE_R,fillPaint);
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);strokePaint.setShader(null);
  strokePaint.setColor(Color.WHITE);strokePaint.setStrokeWidth(3.4f);strokePaint.setStrokeCap(Paint.Cap.ROUND);
  c.drawLine(-8.5f,-8.5f,8.5f,8.5f,strokePaint);
  c.drawLine(8.5f,-8.5f,-8.5f,8.5f,strokePaint);
  c.restore();
 }

 private void iconStroke(Canvas c){
  strokePaint.reset();strokePaint.setAntiAlias(true);strokePaint.setStyle(Paint.Style.STROKE);strokePaint.setShader(null);
  strokePaint.setColor(Color.WHITE);strokePaint.setStrokeWidth(5f);strokePaint.setStrokeCap(Paint.Cap.ROUND);strokePaint.setStrokeJoin(Paint.Join.ROUND);
 }
 private void iconFill(Canvas c){
  fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setShader(null);fillPaint.setColor(Color.WHITE);fillPaint.setAlpha(255);
 }

 private void drawMenuIcon(Canvas c,int idx,float cx,float cy){
  c.save();c.translate(cx,cy);
  if(idx==0){
   // CPE 模式：链环
   c.save();c.rotate(-32f);
   float w=44f,h=24f,r=12f,sw=5.2f,ox=10f;
   Path a=new Path(),b=new Path();
   tmpRect.set(-ox-w/2f,-h/2f,-ox+w/2f,h/2f);a.addRoundRect(tmpRect,r,r,Path.Direction.CW);
   tmpRect.set(ox-w/2f,-h/2f,ox+w/2f,h/2f);b.addRoundRect(tmpRect,r,r,Path.Direction.CW);
   iconStroke(c);strokePaint.setStrokeWidth(sw);
   c.drawPath(a,strokePaint);
   fillPaint.reset();fillPaint.setAntiAlias(true);fillPaint.setStyle(Paint.Style.FILL);fillPaint.setShader(null);fillPaint.setColor(CARD_BG);
   c.drawCircle(-ox,-h/2f,sw*0.95f,fillPaint);
   c.drawPath(b,strokePaint);
   c.drawCircle(ox,h/2f,sw*0.95f,fillPaint);
   path.reset();path.addCircle(ox,h/2f,sw*1.12f,Path.Direction.CW);
   c.save();c.clipPath(path);c.drawPath(a,strokePaint);c.restore();
   c.restore();
  }else if(idx==1){
   // 夜间亮度：月牙
   c.rotate(-22f);
   Path outer=new Path();outer.addCircle(0f,0f,26f,Path.Direction.CW);
   Path inner=new Path();inner.addCircle(10f,-7f,23f,Path.Direction.CW);
   path.reset();path.op(outer,inner,Path.Op.DIFFERENCE);
   iconStroke(c);c.drawPath(path,strokePaint);
  }else if(idx==2){
   // 锁定触控：锁
   iconStroke(c);
   tmpRect.set(-24f,-1f,24f,28f);c.drawRoundRect(tmpRect,8f,8f,strokePaint);
   Path sh=new Path();
   sh.moveTo(-15f,-1f);sh.lineTo(-15f,-16f);
   sh.cubicTo(-15f,-29f,-7f,-32f,0f,-32f);
   sh.cubicTo(7f,-32f,15f,-29f,15f,-16f);
   sh.lineTo(15f,-1f);
   c.drawPath(sh,strokePaint);
   iconFill(c);c.drawCircle(0f,12f,3.6f,fillPaint);
  }else if(idx==3){
   // 显示策略：时钟
   iconStroke(c);
   c.drawCircle(0f,0f,27f,strokePaint);
   c.drawLine(0f,0f,0f,-15f,strokePaint);
   c.drawLine(0f,0f,12f,0f,strokePaint);
  }else if(idx==4){
   // 家庭对讲：音频波形
   iconStroke(c);
   float[] xs={-22f,-11f,0f,11f,22f};
   float[] hs={12f,26f,44f,28f,14f};
   for(int i=0;i<xs.length;i++)c.drawLine(xs[i],-hs[i]/2f,xs[i],hs[i]/2f,strokePaint);
  }else{
   // 退出界面：门框 + 退出箭头
   iconStroke(c);
   Path door=new Path();
   door.moveTo(0f,-25f);door.lineTo(-18f,-25f);
   door.quadTo(-28f,-25f,-28f,-15f);
   door.lineTo(-28f,15f);
   door.quadTo(-28f,25f,-18f,25f);
   door.lineTo(0f,25f);
   c.drawPath(door,strokePaint);
   c.drawLine(-5f,0f,23f,0f,strokePaint);
   c.drawLine(13f,-9f,23f,0f,strokePaint);
   c.drawLine(13f,9f,23f,0f,strokePaint);
  }
  c.restore();
 }
}
