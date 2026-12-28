package io.github.archieleo.pocketcpe;

import java.util.Calendar;
import java.util.Locale;

/** P5.0 壁纸信息层纯文本模型：公历/星期/农历排版、天气文本、主题与菜单显示策略文案。 */
public final class WallpaperText {
 private WallpaperText(){}
 private static final String[] WEEK_SHORT={"","周日","周一","周二","周三","周四","周五","周六"};
 private static final String[] LUNAR_MONTHS={"","一月","二月","三月","四月","五月","六月","七月","八月","九月","十月","十一月","十二月"};
 // 日：初一~初十保持常规表达；十一以后使用完整中文数字（不使用廿/卅简写）
 private static final String[] LUNAR_DAYS={
  "","初一","初二","初三","初四","初五","初六","初七","初八","初九","初十",
  "十一","十二","十三","十四","十五","十六","十七","十八","十九","二十",
  "二十一","二十二","二十三","二十四","二十五","二十六","二十七","二十八","二十九","三十"
 };

 public static String clock(long ms){
  Calendar c=Calendar.getInstance();c.setTimeInMillis(ms);
  return String.format(Locale.ROOT,"%02d:%02d",c.get(Calendar.HOUR_OF_DAY),c.get(Calendar.MINUTE));
 }

 public static String weekShort(int calendarDayOfWeek){
  if(calendarDayOfWeek<1||calendarDayOfWeek>7)return "";
  return WEEK_SHORT[calendarDayOfWeek];
 }

 public static String dateShort(long ms){
  Calendar c=Calendar.getInstance();c.setTimeInMillis(ms);
  return (c.get(Calendar.MONTH)+1)+"月"+c.get(Calendar.DAY_OF_MONTH)+"日 "+weekShort(c.get(Calendar.DAY_OF_WEEK));
 }

 public static String lunarMonthName(int month){
  if(month<1||month>12)return "";
  return LUNAR_MONTHS[month];
 }

 public static String lunarDayName(int day){
  if(day<1||day>30)return "";
  return LUNAR_DAYS[day];
 }

 /** 农历文本：统一“农历＋中文月份＋中文日期”，含闰月前缀（如“农历十一月十六”“农历闰六月初八”）；无效返回空串。 */
 public static String lunarText(int month,int day,boolean leap){
  String m=lunarMonthName(month),d=lunarDayName(day);
  if(m.isEmpty()||d.isEmpty())return "";
  return "农历"+(leap?"闰":"")+m+d;
 }

 /** 合并日期行：公历日期 + 全角空格 + 农历（如“12月24日 周四　农历十一月十六”）。 */
 public static String dateLine(long ms,String lunar,boolean mergeLunar){
  String g=dateShort(ms);
  if(mergeLunar&&lunar!=null&&!lunar.isEmpty())return g+"　"+lunar;
  return g;
 }

 public static String weatherMissing(){return "天气暂缺";}

 public static String formatTemperature(double tempC){
  long r=Math.round(tempC);
  if(r==0)return "0°C";
  return r+"°C";
 }

 public static String weatherLine(String label,double tempC){
  if(label==null||label.trim().isEmpty())return weatherMissing();
  return label.trim()+" "+formatTemperature(tempC);
 }

 /** 控制中心显示策略卡片文案：常亮显示 / 定时熄屏 / 按需唤醒。 */
 public static String screenModeCardLabel(String screenModeName,String fallback){
  if("ALWAYS_ON".equals(screenModeName))return "常亮显示";
  if("TIMED".equals(screenModeName))return "定时熄屏";
  if("ON_DEMAND".equals(screenModeName))return "按需唤醒";
  return fallback==null?"定时熄屏":fallback;
 }
}
