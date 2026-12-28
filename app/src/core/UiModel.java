package io.github.archieleo.pocketcpe;

import java.util.Calendar;
import java.util.Locale;

/**
 * 纯 Java 的界面数据模型：不依赖 Android，方便在电脑端单元测试。
 * 只做格式化与状态计算，不读取任何系统数据，也不伪造数据。
 */
public final class UiModel {
 private UiModel(){}

 public static final int PAGES=3;
 public static final int PAGE_CLOCK=0,PAGE_NETWORK=1,PAGE_TRAFFIC=2;

 /** 页面索引夹取到 0..PAGES-1。 */
 public static int clampPage(int p){return p<0?0:(p>=PAGES?PAGES-1:p);}

 /** 左右切换页面，dir=-1 上一页，+1 下一页，不循环。 */
 public static int swipePage(int p,int dir){return clampPage(p+dir);}

 static final String[] WEEK={"","星期日","星期一","星期二","星期三","星期四","星期五","星期六"};

 /** 时钟文本 HH:mm。 */
 public static String clockText(long ms){
  Calendar c=Calendar.getInstance();
  c.setTimeInMillis(ms);
  return String.format(Locale.ROOT,"%02d:%02d",c.get(Calendar.HOUR_OF_DAY),c.get(Calendar.MINUTE));
 }

 /** 日期文本，例如 12月23日 星期三。 */
 public static String dateText(long ms){
  Calendar c=Calendar.getInstance();
  c.setTimeInMillis(ms);
  return (c.get(Calendar.MONTH)+1)+"月"+c.get(Calendar.DAY_OF_MONTH)+"日 "+WEEK[c.get(Calendar.DAY_OF_WEEK)];
 }

 /** 距离下一个整分钟边界的毫秒数，至少 1 秒，避免同一分钟内重复触发。 */
 public static long nextMinuteDelay(long now){
  long mod=now%60000L;
  long d=60000L-mod+80L;
  return d<1000L?d+60000L:d;
 }

 /** 电池百分比夹取 0..100，未知返回 -1。 */
 public static int batteryPercent(int level){
  if(level<0)return -1;
  return level>100?100:level;
 }

 /** 电池行文本，例如 80% · 32°C；温度未知时省略温度，电量未知返回 null。 */
 public static String batteryLine(int level,float temp){
  int p=batteryPercent(level);
  if(p<0)return null;
  if(Float.isNaN(temp))return p+"%";
  return p+"% · "+Math.round(temp)+"°C";
 }

 /** 网速数值（Mb/s），未知返回 "--"；保留两位小数，大值降低精度。 */
 public static String speedValue(double mbps){
  if(Double.isNaN(mbps)||mbps<0)return "--";
  if(mbps>=100)return String.format(Locale.ROOT,"%.0f",mbps);
  if(mbps>=10)return String.format(Locale.ROOT,"%.1f",mbps);
  return String.format(Locale.ROOT,"%.2f",mbps);
 }

 /** 流量 GB 数值，未知返回 "--"；大值降低小数位。 */
 public static String gbValue(long bytes){
  if(bytes<0)return "--";
  return gbValue(bytes/1e9);
 }

 public static String gbValue(double gb){
  if(Double.isNaN(gb)||gb<0)return "--";
  if(gb>=1000)return String.format(Locale.ROOT,"%.0f",gb);
  if(gb>=100)return String.format(Locale.ROOT,"%.1f",gb);
  return String.format(Locale.ROOT,"%.2f",gb);
 }

 /** 套餐额度对应的字节数；无效额度返回 -1。 */
 public static long planBytes(double gb){
  if(Double.isNaN(gb)||gb<=0)return -1;
  return (long)(gb*1e9);
 }

 /** 剩余字节数；套餐无效或已用未知返回 -1；超出套餐夹取为 0。 */
 public static long remainingBytes(long usedBytes,double planGb){
  long plan=planBytes(planGb);
  if(plan<0||usedBytes<0)return -1;
  long r=plan-usedBytes;
  return r<0?0:r;
 }

 /** 已用比例百分比 0..100；无效返回 -1。 */
 public static int usedPercent(long usedBytes,double planGb){
  long plan=planBytes(planGb);
  if(plan<0||usedBytes<0)return -1;
  long pct=usedBytes*100L/plan;
  return pct>100?100:(int)pct;
 }

 /** 网络制式名称，未知返回空串。 */
 public static String netTypeName(int type){
  switch(type){
   case 20:return "5G"; // NR
   case 13:return "4G"; // LTE
   case 15:case 10:case 9:case 12:case 11:case 3:case 14:return "3G";
   case 16:case 2:case 1:case 4:case 7:case 5:case 6:return "2G";
   default:return "";
  }
 }

 /** 信号等级夹取 0..4，未知返回 -1。 */
 public static int signalLevel(int raw){
  if(raw<0)return -1;
  return raw>4?4:raw;
 }

 /** 已连接设备数量文本，未知返回 null（界面隐藏该行）。 */
 public static String clientsText(int count){
  if(count<0)return null;
  return count+" 台设备";
 }

 /** 自动熄屏判定。 */
 public static boolean shouldSleep(long idleMs,boolean enabled,long timeoutMs){
  return enabled&&idleMs>=timeoutMs;
 }

 /** 判定手势是否构成水平翻页（设计坐标像素）。 */
 public static boolean isHorizontalSwipe(float dx,float dy){
  return Math.abs(dx)>=90f&&Math.abs(dx)>Math.abs(dy)*1.5f&&Math.abs(dy)<160f;
 }

 // ---------- P3.1 分页跟手动画模型 ----------

 /** 边缘阻尼系数：超出第一页/最后一页时只移动 28%。 */
 public static final float OVERSCROLL_RESISTANCE=0.28f;
 /** 超过该速度（设计坐标 px/ms）视为快速甩动。 */
 public static final float FLICK_VELOCITY=0.5f;

 /** 连续滚动位置（0..PAGES-1）经边缘阻尼处理，用于跟手拖动。 */
 public static float rubber(float raw){
  if(raw<0f)return raw*OVERSCROLL_RESISTANCE;
  float last=PAGES-1;
  if(raw>last)return last+(raw-last)*OVERSCROLL_RESISTANCE;
  return raw;
 }

 /**
  * 松手后的目标页：快速甩动按方向翻页；否则按位置+速度投影后四舍五入（过 0.5 页即翻页，否则回弹）。
  * velocity 为手指速度（设计坐标 px/ms，向右为正）；scroll 向左增大。
  */
 public static int releaseTarget(float scroll,float velocity){
  float s=clampScroll(scroll);
  int target;
  if(velocity<=-FLICK_VELOCITY){
   target=(int)Math.ceil(s+0.0001f);
  }else if(velocity>=FLICK_VELOCITY){
   target=(int)Math.floor(s-0.0001f);
  }else{
   float projected=s-velocity*0.2f;
   target=Math.round(projected);
  }
  return clampPage(target);
 }

 static float clampScroll(float s){
  return s<0f?0f:(s>PAGES-1?PAGES-1:s);
 }

 /** 回落/翻页过渡时长（毫秒），250~350ms：距离越远略长。 */
 public static long settleDuration(float from,float to){
  float d=Math.min(1f,Math.abs(to-from));
  return Math.round(260f+70f*d);
 }

 /** 减速曲线（与预览脚本共用）：ease-out cubic。 */
 public static float decelerate(float t){
  if(t<=0f)return 0f;
  if(t>=1f)return 1f;
  float u=1f-t;
  return 1f-u*u*u;
 }

 /** 分页圆点激活权重 0..1，随连续滚动位置变化。 */
 public static float dotWeight(float scroll,int index){
  float d=Math.abs(scroll-index);
  return d>=1f?0f:1f-d;
 }

 /** 圆点颜色与半径插值用：0=未激活，1=激活。 */
 public static int mixColor(int from,int to,float t){
  if(t<=0f)return from;
  if(t>=1f)return to;
  int a=(int)(((from>>>24)&0xFF)+(((to>>>24)&0xFF)-((from>>>24)&0xFF))*t);
  int r=(int)(((from>>16)&0xFF)+(((to>>16)&0xFF)-((from>>16)&0xFF))*t);
  int g=(int)(((from>>8)&0xFF)+(((to>>8)&0xFF)-((from>>8)&0xFF))*t);
  int b=(int)((from&0xFF)+((to&0xFF)-(from&0xFF))*t);
  return (a<<24)|(r<<16)|(g<<8)|b;
 }

 /** 普通仪表盘长按唤出控制中心阈值 1 秒（P5.0；壁纸模式 3 秒退出为独立手势）。 */
 public static final long LONG_PRESS_MS=1000L;
 /** 壁纸模式退出长按 3 秒。 */
 public static final long WALLPAPER_LONG_PRESS_MS=3000L;

 /** 套餐额度文本，去掉无意义的小数尾零（20 -> "20"，20.5 -> "20.5"）。 */
 public static String trimNumber(double v){
  if(v==Math.rint(v))return String.format(Locale.ROOT,"%.0f",v);
  String s=String.format(Locale.ROOT,"%.3f",v);
  while(s.endsWith("0"))s=s.substring(0,s.length()-1);
  if(s.endsWith("."))s=s.substring(0,s.length()-1);
  return s;
 }
}
