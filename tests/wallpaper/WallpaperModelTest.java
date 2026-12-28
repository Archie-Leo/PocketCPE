package io.github.archieleo.pocketcpe;

import java.util.HashSet;
import java.util.Set;

/** P5.0 纯逻辑测试：主题/排版目录、Shuffle Bag、30 分钟计时重置、农历/天气/菜单文案。 */
public class WallpaperModelTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}
 static void eqi(int a,int b){if(a!=b)throw new AssertionError(a+" != "+b);}

 static final class SeqRng implements ShuffleBag.Rng {
  private int s;
  SeqRng(int seed){s=seed;}
  public int nextInt(int n){
   s=(s*1103515245+12345)&0x7fffffff;
   return s%n;
  }
 }

 public static void main(String[] a){
  // 目录：24 张，星球 12（3 排版×4），山河 12（2 排版×6）；开源候选版不包含个人版新年主题
  eqi(WallpaperCatalog.ITEMS.length,24);
  check(WallpaperCatalog.validThemeComposition(WallpaperCatalog.THEME_PLANET));
  check(WallpaperCatalog.validThemeComposition(WallpaperCatalog.THEME_LANDSCAPE));
  eqi(WallpaperCatalog.forTheme(WallpaperCatalog.THEME_PLANET).length,12);
  eqi(WallpaperCatalog.forTheme(WallpaperCatalog.THEME_LANDSCAPE).length,12);
  eq(WallpaperCatalog.defaultId(WallpaperCatalog.THEME_PLANET),"P02");
  eq(WallpaperCatalog.defaultId(WallpaperCatalog.THEME_LANDSCAPE),"L01");
  eq(WallpaperCatalog.byId("P02").name,"月球");
  eq(WallpaperCatalog.byId("P02").style,WallpaperCatalog.STYLE_HORIZON);
  eq(WallpaperCatalog.byId("P05").style,WallpaperCatalog.STYLE_CLASSIC);
  eq(WallpaperCatalog.byId("P09").style,WallpaperCatalog.STYLE_MINIMAL);
  eq(WallpaperCatalog.byId("L01").style,WallpaperCatalog.STYLE_DAWN);
  eq(WallpaperCatalog.byId("L07").style,WallpaperCatalog.STYLE_ELEGANT);
  Set<String> ids=new HashSet<>();
  for(WallpaperCatalog.Item it:WallpaperCatalog.ITEMS){
   check(ids.add(it.id));
   check(it.path.equals("wallpapers/backgrounds/"+it.style+"/"+it.id+".webp"));
   check(it.isPlanet()==it.id.startsWith("P"));
  }
  eq(WallpaperCatalog.themeName(WallpaperCatalog.THEME_PLANET),"星球");
  eq(WallpaperCatalog.themeName(WallpaperCatalog.THEME_LANDSCAPE),"山河");
  eq(WallpaperCatalog.otherTheme(WallpaperCatalog.THEME_PLANET),WallpaperCatalog.THEME_LANDSCAPE);
  // 双主题循环顺序：星球→山河→星球；上滑取下一个、下滑取上一个
  eq(WallpaperCatalog.nextTheme(WallpaperCatalog.THEME_PLANET),WallpaperCatalog.THEME_LANDSCAPE);
  eq(WallpaperCatalog.nextTheme(WallpaperCatalog.THEME_LANDSCAPE),WallpaperCatalog.THEME_PLANET);
  eq(WallpaperCatalog.previousTheme(WallpaperCatalog.THEME_PLANET),WallpaperCatalog.THEME_LANDSCAPE);
  eq(WallpaperCatalog.previousTheme(WallpaperCatalog.THEME_LANDSCAPE),WallpaperCatalog.THEME_PLANET);
  eq(WallpaperCatalog.themeForSwipe(WallpaperCatalog.THEME_PLANET,-1),WallpaperCatalog.THEME_LANDSCAPE);
  eq(WallpaperCatalog.themeForSwipe(WallpaperCatalog.THEME_LANDSCAPE,-1),WallpaperCatalog.THEME_PLANET);
  eq(WallpaperCatalog.themeForSwipe(WallpaperCatalog.THEME_PLANET,1),WallpaperCatalog.THEME_LANDSCAPE);
  check(!WallpaperCatalog.isSingleImageTheme(WallpaperCatalog.THEME_PLANET));
  check(!WallpaperCatalog.isSingleImageTheme(WallpaperCatalog.THEME_LANDSCAPE));
  eq(WallpaperCatalog.currentIdForTheme(WallpaperCatalog.THEME_PLANET,"P05","L09"),"P05");
  eq(WallpaperCatalog.currentIdForTheme(WallpaperCatalog.THEME_LANDSCAPE,"P05","L09"),"L09");
  eq(WallpaperCatalog.normalizeTheme("unknown"),WallpaperCatalog.THEME_PLANET);
  eq(WallpaperCatalog.normalizeTheme("newyear"),WallpaperCatalog.THEME_PLANET);

  // 两个主题独立 Shuffle Bag：每 12 张全部轮播一次，不跨主题，不连续重复
  for(String theme:new String[]{WallpaperCatalog.THEME_PLANET,WallpaperCatalog.THEME_LANDSCAPE}){
   String[] themeIds=WallpaperCatalog.ids(theme);
   ShuffleBag bag=new ShuffleBag(themeIds,WallpaperCatalog.defaultId(theme),"",new SeqRng(42));
   Set<String> seen=new HashSet<>();
   seen.add(bag.currentId());
   String prev=bag.currentId();
   for(int i=0;i<11;i++){
    String n=bag.next(new SeqRng(100+i));
    check(!n.equals(prev)); // 相邻不重复
    check(WallpaperCatalog.byId(n).theme.equals(theme)); // 不跨主题
    check(seen.add(n));
    prev=n;
   }
   eqi(seen.size(),12);
   // 第 12 次触发重新洗牌，仍不重复且属于主题
   String n12=bag.next(new SeqRng(999));
   check(!n12.equals(prev));
   check(WallpaperCatalog.byId(n12).theme.equals(theme));
   // 持久化恢复：剩余队列与当前 ID 恢复后不立即重复
   ShuffleBag restored=new ShuffleBag(themeIds,bag.currentId(),bag.remainingCsv(),new SeqRng(7));
   String r1=restored.next(new SeqRng(8));
   check(!r1.equals(bag.currentId()));
   check(WallpaperCatalog.byId(r1).theme.equals(theme));
  }

  // 30 分钟计时：手动/切换/自动都从最近成功切换重置，使用单调时钟；休眠恢复只补切一次
  long t0=123456L;
  long last=WallpaperTiming.reset(t0);
  check(!WallpaperTiming.due(last,t0+WallpaperTiming.INTERVAL_MS-1));
  eq(WallpaperTiming.remainingMs(last,t0+60000L),29L*60L*1000L);
  check(WallpaperTiming.due(last,t0+WallpaperTiming.INTERVAL_MS));
  long perMinute=WallpaperTiming.reset(t0+60000L);
  check(!WallpaperTiming.due(perMinute,t0+WallpaperTiming.INTERVAL_MS));
  check(WallpaperTiming.due(perMinute,t0+60000L+WallpaperTiming.INTERVAL_MS));
  // 模拟休眠 3 小时恢复：只触发一次，重置后不再连续补播
  long wake=last+3L*60L*60L*1000L;
  check(WallpaperTiming.due(last,wake));
  long afterOne=WallpaperTiming.reset(wake);
  check(!WallpaperTiming.due(afterOne,wake));
  check(!WallpaperTiming.due(afterOne,wake+1000L));
  check(WallpaperTiming.nextTickDelay(afterOne,wake)<=60000L);
  // 重启后单调时钟回绕/变小：归一化到当前时刻，不立即触发
  eq(WallpaperTiming.normalizeLast(99999999L,5000L),5000L);
  eq(WallpaperTiming.normalizeLast(0L,5000L),5000L);
  eq(WallpaperTiming.normalizeLast(2000L,5000L),2000L);

  // 公历/农历/天气文本
  eq(WallpaperText.weekShort(2),"周一");
  eq(WallpaperText.weekShort(1),"周日");
  eq(WallpaperText.weekShort(5),"周四");
  eq(WallpaperText.lunarText(1,1,false),"农历一月初一");
  eq(WallpaperText.lunarText(6,1,true),"农历闰六月初一");
  eq(WallpaperText.lunarText(11,16,false),"农历十一月十六");
  eq(WallpaperText.lunarText(12,23,false),"农历十二月二十三");
  eq(WallpaperText.lunarText(6,28,false),"农历六月二十八");
  eq(WallpaperText.lunarText(6,8,true),"农历闰六月初八");
  eq(WallpaperText.lunarText(12,30,false),"农历十二月三十");
  eq(WallpaperText.lunarText(1,20,false),"农历一月二十");
  eq(WallpaperText.lunarText(1,21,false),"农历一月二十一");
  eq(WallpaperText.lunarText(7,10,false),"农历七月初十");
  check(!WallpaperText.lunarText(11,16,false).contains("冬月"));
  check(!WallpaperText.lunarText(12,23,false).contains("腊月"));
  check(!WallpaperText.lunarText(9,20,false).contains("廿"));
  eq(WallpaperText.lunarText(0,1,false),"");
  eq(WallpaperText.weatherMissing(),"天气暂缺");
  eq(WallpaperText.formatTemperature(23.4),"23°C");
  eq(WallpaperText.formatTemperature(-5.4),"-5°C");
  eq(WallpaperText.formatTemperature(100.0),"100°C");
  eq(WallpaperText.formatTemperature(-0.2),"0°C");
  eq(WallpaperText.weatherLine("晴",23),"晴 23°C");
  eq(WallpaperText.weatherLine("",23),"天气暂缺");
  eq(WallpaperText.screenModeCardLabel("ALWAYS_ON","常亮"),"常亮显示");
  eq(WallpaperText.screenModeCardLabel("TIMED","定时熄屏"),"定时熄屏");
  eq(WallpaperText.screenModeCardLabel("ON_DEMAND","按需唤醒"),"按需唤醒");
  long sample=java.util.Calendar.getInstance().getTimeInMillis();
  check(WallpaperText.dateShort(sample).matches("\\d+月\\d+日 周[一二三四五六日]"));
  check(WallpaperText.dateLine(sample,"农历一月初一",true).contains("　农历一月初一"));
  check(WallpaperText.clock(sample).matches("\\d{2}:\\d{2}"));

  // 天气 WMO 映射与无虚假数据
  eq(WeatherModel.label(0),"晴");
  eq(WeatherModel.label(3),"阴");
  eq(WeatherModel.label(63),"中雨");
  eq(WeatherModel.label(75),"大雪");
  eq(WeatherModel.label(95),"雷阵雨");
  eq(WeatherModel.iconType(0,1),WeatherModel.ICON_SUN);
  eq(WeatherModel.iconType(0,0),WeatherModel.ICON_MOON);
  eq(WeatherModel.iconType(3,1),WeatherModel.ICON_CLOUD);
  eq(WeatherModel.iconType(63,1),WeatherModel.ICON_RAIN);
  eq(WeatherModel.iconType(75,1),WeatherModel.ICON_SNOW);
  eq(WeatherModel.iconType(95,1),WeatherModel.ICON_THUNDER);
  eq(WeatherModel.iconType(45,1),WeatherModel.ICON_FOG);
  eq(WeatherModel.text(3,0.2),"阴 0°C");
  eq(WeatherModel.text(-1,20),"天气暂缺");
  check(!WeatherModel.isValidCode(123));
  eq(WeatherModel.extractCurrentNumber("{\"current\":{\"temperature_2m\":-12.5,\"weather_code\":3,\"is_day\":0}}","temperature_2m"),-12.5);
  eq(WeatherModel.extractCurrentNumber("{\"current\":{\"temperature_2m\":-12.5,\"weather_code\":3,\"is_day\":0}}","weather_code"),3.0);
  check(Double.isNaN(WeatherModel.extractCurrentNumber("{}","temperature_2m")));

  // 手势阈值：普通菜单 1 秒；壁纸退出 3 秒
  eq(UiModel.LONG_PRESS_MS,1000L);
  eq(UiModel.WALLPAPER_LONG_PRESS_MS,3000L);

  System.out.println("PASS wallpaper catalog(24/3x4+2x6), 2-theme cyclic order, independent shuffle bag, 30min monotonic timer/reset/no-catchup, lunar/weather text, 1s menu & 3s exit thresholds");
 }
}
