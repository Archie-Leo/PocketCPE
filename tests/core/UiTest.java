package io.github.archieleo.pocketcpe;

import java.util.Calendar;
import java.util.Locale;

/** UiModel 电脑端纯 Java 单元测试（不需要 Android）。 */
public class UiTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}

 public static void main(String[] a){
  Calendar c=Calendar.getInstance();c.set(2026,Calendar.DECEMBER,23,12,48,30);c.set(Calendar.MILLISECOND,0);
  long t=c.getTimeInMillis();
  eq(UiModel.clockText(t),"12:48");
  eq(UiModel.dateText(t),"12月23日 星期三");
  eq(UiModel.nextMinuteDelay(t),30080L); // 距下一整分钟 30000ms + 80ms 缓冲
  check(UiModel.nextMinuteDelay(t)%60000L!=0);

  eq(UiModel.clampPage(-1),0);eq(UiModel.clampPage(5),2);
  eq(UiModel.swipePage(0,-1),0);eq(UiModel.swipePage(0,1),1);eq(UiModel.swipePage(2,1),2);
  check(UiModel.isHorizontalSwipe(-120,10));check(UiModel.isHorizontalSwipe(90,0));
  check(!UiModel.isHorizontalSwipe(40,0));check(!UiModel.isHorizontalSwipe(120,200));

  eq(UiModel.batteryPercent(80),80);eq(UiModel.batteryPercent(180),100);eq(UiModel.batteryPercent(-1),-1);
  eq(UiModel.batteryLine(80,32.0f),"80% · 32°C");eq(UiModel.batteryLine(80,Float.NaN),"80%");
  check(UiModel.batteryLine(-1,30f)==null);
  eq(UiModel.batteryLine(80,32.6f),"80% · 33°C");

  eq(UiModel.speedValue(Double.NaN),"--");eq(UiModel.speedValue(2.345),"2.35");
  eq(UiModel.speedValue(14.26),"14.3");eq(UiModel.speedValue(120.4),"120");
  eq(UiModel.gbValue(20_000_000_000L),"20.00");eq(UiModel.gbValue(-1),"--");
  eq(UiModel.gbValue(123.45),"123.5");eq(UiModel.trimNumber(20),"20");eq(UiModel.trimNumber(20.5),"20.5");
  check(UiModel.remainingBytes(7_660_000_000L,20.0)==12_340_000_000L);
  check(UiModel.remainingBytes(25_000_000_000L,20.0)==0);
  check(UiModel.remainingBytes(-1,20.0)==-1);
  eq(UiModel.usedPercent(7_660_000_000L,20.0),38);
  eq(UiModel.usedPercent(25_000_000_000L,20.0),100);
  eq(UiModel.usedPercent(1_000_000_000L,0),-1);

  eq(UiModel.netTypeName(20),"5G");eq(UiModel.netTypeName(13),"4G");
  eq(UiModel.netTypeName(15),"3G");eq(UiModel.netTypeName(2),"2G");eq(UiModel.netTypeName(0),"");
  eq(UiModel.signalLevel(3),3);eq(UiModel.signalLevel(9),4);eq(UiModel.signalLevel(-1),-1);
  check(UiModel.clientsText(-1)==null);eq(UiModel.clientsText(2),"2 台设备");

  check(UiModel.shouldSleep(120000,true,120000));check(!UiModel.shouldSleep(119999,true,120000));
  check(!UiModel.shouldSleep(999999,false,120000));

  // P3.1 分页跟手动画模型
  check(Math.abs(UiModel.rubber(-0.5f)-(-0.14f))<1e-5f);
  check(Math.abs(UiModel.rubber(2.5f)-2.14f)<1e-5f);
  check(UiModel.rubber(1.3f)==1.3f);
  eq(UiModel.releaseTarget(0.3f,0f),0);
  eq(UiModel.releaseTarget(0.4f,0f),0);
  eq(UiModel.releaseTarget(0.6f,0f),1);
  eq(UiModel.releaseTarget(0.51f,0f),1);
  eq(UiModel.releaseTarget(0.1f,-0.2f),0); // 投影 0.14，仍在原页
  eq(UiModel.releaseTarget(0.1f,-0.6f),1);
  eq(UiModel.releaseTarget(0.9f,0.6f),0);
  eq(UiModel.releaseTarget(0.0f,-0.6f),1);
  eq(UiModel.releaseTarget(2.0f,0.6f),1);
  eq(UiModel.releaseTarget(1.9f,0.6f),1);
  eq(UiModel.releaseTarget(1.0f,-0.3f),1);
  eq(UiModel.releaseTarget(-0.2f,0f),0);
  eq(UiModel.releaseTarget(2.2f,0f),2);
  check(UiModel.settleDuration(0f,1f)==330L);
  check(UiModel.settleDuration(0f,0.1f)==267L);
  check(UiModel.settleDuration(0f,0.2f)>=250L&&UiModel.settleDuration(0f,1f)<=350L);
  check(UiModel.decelerate(0f)==0f&&UiModel.decelerate(1f)==1f);
  check(UiModel.decelerate(0.5f)>0.5f); // 先快后慢
  check(UiModel.decelerate(0.3f)<UiModel.decelerate(0.6f));
  check(Math.abs(UiModel.dotWeight(0.5f,0)-0.5f)<1e-5f);
  check(Math.abs(UiModel.dotWeight(0.5f,1)-0.5f)<1e-5f);
  check(UiModel.dotWeight(0f,0)==1f&&UiModel.dotWeight(0f,1)==0f);
  eq(UiModel.mixColor(0xFF2E2E32,0xFF5CEBC0,0f),0xFF2E2E32);
  eq(UiModel.mixColor(0xFF2E2E32,0xFF5CEBC0,1f),0xFF5CEBC0);
  int mid=UiModel.mixColor(0xFF2E2E32,0xFF5CEBC0,0.5f);
  check(((mid>>16)&0xFF)==(0x2E+0x5C)/2&&((mid>>8)&0xFF)==(0x2E+0xEB)/2);
  System.out.println("PASS clock, date, minute scheduling, page clamp/swipe, battery, speed, traffic math, network type, signal, clients, sleep policy, swipe physics, settle duration, deceleration, dots");
 }
}
