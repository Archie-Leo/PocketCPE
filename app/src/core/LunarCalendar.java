package io.github.archieleo.pocketcpe;

import android.icu.util.ChineseCalendar;

/** P5.0 农历计算：使用 Android 系统 ICU ChineseCalendar（离线、支持闰月/跨年/时区）。 */
final class LunarCalendar {
 private LunarCalendar(){}

 static String lunarText(long ms){
  try{
   ChineseCalendar cc=new ChineseCalendar();
   cc.setTimeInMillis(ms);
   int month=cc.get(ChineseCalendar.MONTH)+1; // ICU 月份 0-based
   int day=cc.get(ChineseCalendar.DAY_OF_MONTH);
   boolean leap=cc.get(ChineseCalendar.IS_LEAP_MONTH)==1;
   return WallpaperText.lunarText(month,day,leap);
  }catch(Throwable t){
   return "";
  }
 }
}
