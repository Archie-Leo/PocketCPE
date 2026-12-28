package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

/**
 * P6.2 家庭通话全屏界面（覆盖时钟/壁纸，不修改底层主题与配置）：
 * - VIDEO：等比例显示 iPhone 远端画面（SurfaceView 由 :media 渲染）；对方关闭摄像头时显示头像与提示；保留状态/时长/挂断。
 * - VOICE：简洁语音通话界面，仅头像、状态、时长与挂断；不创建任何视频资源。
 * 所有技术信息隐藏，红米端不需要接听/静音/开关摄像头操作。
 */
public class CallOverlayView extends FrameLayout {
 interface Listener {
  void onHangup();
  void onSurfaceAvailable(Surface surface);
  void onSurfaceDestroyed();
 }
 private static final int BG=0xFF08080A,AVATAR_BG=0xFF2C2C2E,TEXT=0xFFF5F5F7,SECONDARY=0xFF8E8E93,ACCENT=0xFF30D158,RED=0xFFFF3B30,RED_PRESS=0xFFD92D25;
 private static final RectF HANGUP_RECT=new RectF(680f,606f,920f,684f);

 private final Listener listener;
 private final SurfaceView surfaceView;
 private final HudView hud;
 private boolean videoMode=true,connected=false,peerCameraEnabled=false,remoteVideoActive=false;
 private String statusText="正在连接…",elapsed="";
 private int remoteW=0,remoteH=0;
 private boolean surfaceReady=false,surfacePassed=false,showSurface=false;
 private int lastLayoutW,lastLayoutH;

 public CallOverlayView(Context c,Listener l){
  super(c);
  listener=l;
  setBackgroundColor(Color.BLACK);
  setClickable(true);
  setFocusable(true);
  RoundedFonts.init(c);
  surfaceView=new SurfaceView(c);
  // 关键：SurfaceView 不能设置不透明背景；否则窗口层背景覆盖其 Surface，导致远端画面全黑。
  surfaceView.setBackgroundColor(Color.TRANSPARENT);
  surfaceView.setVisibility(GONE);
  surfaceView.getHolder().addCallback(new SurfaceHolder.Callback(){
   public void surfaceCreated(SurfaceHolder h){
    surfaceReady=true;
    android.util.Log.i("PocketCPE-Call","surfaceCreated frame="+h.getSurfaceFrame()+" valid="+h.getSurface().isValid());
    if(showSurface&&!surfacePassed){surfacePassed=true;if(listener!=null)listener.onSurfaceAvailable(h.getSurface());}
   }
   public void surfaceChanged(SurfaceHolder h,int f,int w,int hgt){
    android.util.Log.i("PocketCPE-Call","surfaceChanged "+w+"x"+hgt);
    if(showSurface&&!surfacePassed){surfacePassed=true;if(listener!=null)listener.onSurfaceAvailable(h.getSurface());}
   }
   public void surfaceDestroyed(SurfaceHolder h){
    surfaceReady=false;
    android.util.Log.i("PocketCPE-Call","surfaceDestroyed");
    if(surfacePassed){surfacePassed=false;if(listener!=null)listener.onSurfaceDestroyed();}
   }
  });
  addView(surfaceView,new LayoutParams(Math.round(405),LayoutParams.MATCH_PARENT,Gravity.CENTER));
  hud=new HudView(c);
  addView(hud,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
 }

 /** 由 Start.syncFromCore 每秒/状态变化时调用。 */
 void setCallState(boolean videoMode,String statusText,String elapsed,boolean connected,boolean peerCameraEnabled,boolean remoteVideoActive,int remoteW,int remoteH){
  boolean changed=this.videoMode!=videoMode||!eq(this.statusText,statusText)||!eq(this.elapsed,elapsed)
   ||this.connected!=connected||this.peerCameraEnabled!=peerCameraEnabled||this.remoteVideoActive!=remoteVideoActive
   ||this.remoteW!=remoteW||this.remoteH!=remoteH;
  this.videoMode=videoMode;this.statusText=statusText==null?"":statusText;this.elapsed=elapsed==null?"":elapsed;
  this.connected=connected;this.peerCameraEnabled=peerCameraEnabled;this.remoteVideoActive=remoteVideoActive;
  this.remoteW=remoteW;this.remoteH=remoteH;
  boolean want=videoMode&&peerCameraEnabled&&remoteVideoActive;
  if(want!=showSurface){
   showSurface=want;applySurfaceVisibility();
   android.util.Log.i("PocketCPE-Call","videoSurface "+(want?"show":"hide")+" remote="+remoteW+"x"+remoteH+" peerCam="+peerCameraEnabled+" active="+remoteVideoActive);
  }
  if(want)updateSurfaceLayout();
  if(changed)hud.invalidate();
 }

 private static boolean eq(String a,String b){return a==null?b==null:a.equals(b);}

 private void applySurfaceVisibility(){
  if(showSurface){
   surfaceView.setVisibility(VISIBLE);
   updateSurfaceLayout();
  }else{
   if(surfacePassed){surfacePassed=false;if(listener!=null)listener.onSurfaceDestroyed();}
   surfaceView.setVisibility(GONE);
  }
 }

 private void updateSurfaceLayout(){
  int w=lastLayoutW>0?lastLayoutW:getWidth(),h=lastLayoutH>0?lastLayoutH:getHeight();
  if(w<=0||h<=0)return;
  float aspect=(remoteW>0&&remoteH>0)?((float)remoteW/(float)remoteH):(9f/16f);
  float dw,dh;
  if(aspect>=1f){
   // 横屏远端画面：等比例铺满屏幕（超出部分由父容器裁剪，禁止拉伸）
   dw=w;dh=w/aspect;
   if(dh<h){dh=h;dw=h*aspect;}
  }else{
   // 竖屏远端画面：等比例完整显示，允许左右黑边
   dh=h;dw=h*aspect;
   if(dw>w){dw=w;dh=w/aspect;}
  }
  int iw=Math.max(1,Math.round(dw)),ih=Math.max(1,Math.round(dh));
  LayoutParams lp=(LayoutParams)surfaceView.getLayoutParams();
  if(lp==null)lp=new LayoutParams(iw,ih,Gravity.CENTER);
  if(lp.width!=iw||lp.height!=ih){
   lp.width=iw;lp.height=ih;lp.gravity=Gravity.CENTER;surfaceView.setLayoutParams(lp);
   android.util.Log.i("PocketCPE-Call","surfaceLayout "+iw+"x"+ih+" area="+w+"x"+h+" remote="+remoteW+"x"+remoteH);
  }
 }

 @Override protected void onSizeChanged(int w,int h,int ow,int oh){
  super.onSizeChanged(w,h,ow,oh);
  lastLayoutW=w;lastLayoutH=h;
  // 在布局过程中直接 setLayoutParams 可能被本次布局流程吞掉；post 到下一帧确保尺寸真正生效。
  if(showSurface)post(()->{if(getParent()!=null)updateSurfaceLayout();});
 }

 @Override protected void onDetachedFromWindow(){
  if(surfacePassed){surfacePassed=false;if(listener!=null)listener.onSurfaceDestroyed();}
  super.onDetachedFromWindow();
 }

 private final class HudView extends View {
  private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path path=new Path();
  private final RectF r=new RectF();
  private boolean hangupPressed;
  private float scale=1f,ox=0f,oy=0f;

  HudView(Context c){super(c);setClickable(true);setFocusable(true);}

  @Override protected void onDraw(Canvas c){
   float w=getWidth(),h=getHeight();
   scale=Math.min(w/1600f,h/720f);ox=(w-1600f*scale)/2f;oy=(h-720f*scale)/2f;
   c.save();c.translate(ox,oy);c.scale(scale,scale);
   p.setShader(null);p.setStyle(Paint.Style.FILL);p.setAlpha(255);
   boolean videoShown=videoMode&&showSurface;
   if(!videoShown){
    c.drawColor(BG);
    if(videoMode){
     drawAvatar(c,800f,300f,112f,false);
     String t;
     if(!connected)t=statusText.isEmpty()?"正在连接视频通话…":statusText;
     else if(!peerCameraEnabled)t="对方已关闭摄像头";
     else t="等待对方画面…";
     drawCentered(c,t,800f,482f,34f,RoundedFonts.rhrMedium(),TEXT);
     if(connected&&!peerCameraEnabled)drawCentered(c,"语音保持连接",800f,526f,24f,RoundedFonts.rhrMedium(),SECONDARY);
    }else{
     drawAvatar(c,800f,246f,104f,true);
     String title=connected?"语音通话中":"语音通话连接中…";
     drawCentered(c,title,800f,422f,42f,RoundedFonts.rhrBold(),TEXT);
     if(connected&&!elapsed.isEmpty())drawCentered(c,elapsed,800f,486f,38f,RoundedFonts.varela(),SECONDARY);
    }
   }
   // 顶部状态胶囊（视频显示画面时也保留通话状态）
   if(videoShown||!videoMode){
    String txt=statusText.isEmpty()?(videoMode?"视频通话中":"语音通话中"):statusText;
    if(!elapsed.isEmpty()&&connected&&(txt.indexOf(elapsed)<0))txt=txt+" · "+elapsed;
    p.setStyle(Paint.Style.FILL);p.setColor(0xAA000000);
    float tw=measure(txt,26f,RoundedFonts.rhrMedium());
    r.set(48f,32f,48f+tw+66f,84f);
    c.drawRoundRect(r,26f,26f,p);
    p.setColor(connected?ACCENT:0xFFFF9F0A);c.drawCircle(74f,58f,6f,p);
    p.setColor(TEXT);p.setTextSize(26f);p.setTypeface(RoundedFonts.rhrMedium());p.setTextAlign(Paint.Align.LEFT);
    c.drawText(txt,92f,67f,p);
   }
   // 挂断按钮：大尺寸红色胶囊，易点击
   p.setStyle(Paint.Style.FILL);p.setColor(hangupPressed?RED_PRESS:RED);
   c.drawRoundRect(HANGUP_RECT,39f,39f,p);
   drawHangupIcon(c,HANGUP_RECT.centerX()-66f,HANGUP_RECT.centerY());
   drawCentered(c,"挂断",HANGUP_RECT.centerX()+18f,HANGUP_RECT.centerY()+11f,31f,RoundedFonts.rhrBold(),Color.WHITE);
   c.restore();
  }

  private float measure(String s,float size,android.graphics.Typeface tf){
   p.setTextSize(size);p.setTypeface(tf);p.setTextAlign(Paint.Align.LEFT);return p.measureText(s);
  }
  private void drawCentered(Canvas c,String s,float cx,float baseline,float size,android.graphics.Typeface tf,int color){
   p.setStyle(Paint.Style.FILL);p.setColor(color);p.setTextSize(size);p.setTypeface(tf);p.setTextAlign(Paint.Align.CENTER);
   c.drawText(s,cx,baseline,p);
  }
  private void drawAvatar(Canvas c,float cx,float cy,float r0,boolean voice){
   p.setStyle(Paint.Style.FILL);p.setColor(AVATAR_BG);c.drawCircle(cx,cy,r0,p);
   p.setColor(0xFFE5E5EA);
   if(voice){
    // 麦克风/耳机图标（语音）
    r.set(cx-15f,cy-43f,cx+15f,cy+8f);c.drawRoundRect(r,15f,15f,p);
    p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(7f);p.setStrokeCap(Paint.Cap.ROUND);
    r.set(cx-34f,cy-12f,cx+34f,cy+34f);c.drawArc(r,0f,180f,false,p);
    c.drawLine(cx,cy+34f,cx,cy+50f,p);
    c.drawLine(cx-19f,cy+50f,cx+19f,cy+50f,p);
   }else{
    // 人物头像占位
    c.drawCircle(cx,cy-30f,31f,p);
    path.reset();path.moveTo(cx-60f,cy+66f);path.quadTo(cx-60f,cy+8f,cx,cy+8f);path.quadTo(cx+60f,cy+8f,cx+60f,cy+66f);path.close();
    c.drawPath(path,p);
   }
  }
  private void drawHangupIcon(Canvas c,float cx,float cy){
   p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(6.5f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(Color.WHITE);
   path.reset();
   path.moveTo(cx-18f,cy+7f);path.quadTo(cx,cy-9f,cx+18f,cy+7f);
   c.drawPath(path,p);
   p.setStyle(Paint.Style.FILL);p.setStrokeWidth(0f);
  }

  private boolean hitHangup(float x,float y){
   float lx=(x-ox)/scale,ly=(y-oy)/scale;
   return HANGUP_RECT.contains(lx,ly);
  }
  @Override public boolean onTouchEvent(MotionEvent e){
   if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
    hangupPressed=hitHangup(e.getX(),e.getY());invalidate();return true;
   }
   if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
    boolean hp=hitHangup(e.getX(),e.getY());
    if(hp!=hangupPressed){hangupPressed=hp;invalidate();}
    return true;
   }
   if(e.getActionMasked()==MotionEvent.ACTION_UP){
    boolean fire=hangupPressed&&hitHangup(e.getX(),e.getY());
    hangupPressed=false;invalidate();
    if(fire&&listener!=null)listener.onHangup();
    return true;
   }
   if(e.getActionMasked()==MotionEvent.ACTION_CANCEL){hangupPressed=false;invalidate();return true;}
   return true;
  }
 }
}
