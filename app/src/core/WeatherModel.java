package io.github.archieleo.pocketcpe;

/** P5.0 天气模型纯逻辑：Open-Meteo WMO 天气码到短中文/图标类型映射，缺数据不伪造。 */
public final class WeatherModel {
 public static final String ICON_SUN="sun",ICON_MOON="moon",ICON_CLOUD="cloud",ICON_RAIN="rain",ICON_SNOW="snow",ICON_THUNDER="thunder",ICON_FOG="fog";

 private WeatherModel(){}

 public static String label(int code){
  switch(code){
   case 0:return "晴";
   case 1:return "少云";
   case 2:return "多云";
   case 3:return "阴";
   case 45:case 48:return "雾";
   case 51:case 53:case 55:return "毛毛雨";
   case 56:case 57:return "冻雨";
   case 61:return "小雨";
   case 63:return "中雨";
   case 65:return "大雨";
   case 66:case 67:return "冻雨";
   case 71:return "小雪";
   case 73:return "中雪";
   case 75:return "大雪";
   case 77:return "雪粒";
   case 80:case 81:return "阵雨";
   case 82:return "强阵雨";
   case 85:case 86:return "阵雪";
   case 95:case 96:case 99:return "雷阵雨";
   default:return "";
  }
 }

 public static String iconType(int code,int isDay){
  if(code==0||code==1)return isDay==0?ICON_MOON:ICON_SUN;
  if(code==2||code==3)return ICON_CLOUD;
  if(code==45||code==48)return ICON_FOG;
  if((code>=51&&code<=67)||(code>=80&&code<=82))return ICON_RAIN;
  if((code>=71&&code<=77)||code==85||code==86)return ICON_SNOW;
  if(code>=95&&code<=99)return ICON_THUNDER;
  return "";
 }

 public static String text(int code,double tempC){
  String l=label(code);
  if(l.isEmpty()||Double.isNaN(tempC))return WallpaperText.weatherMissing();
  return WallpaperText.weatherLine(l,tempC);
 }

 public static boolean isValidCode(int code){return !label(code).isEmpty();}

 /** 解析 Open-Meteo current JSON 的纯字符串工具（不依赖 org.json，便于单元测试）。 */
 public static double extractCurrentNumber(String json,String key){
  if(json==null||key==null)return Double.NaN;
  try{
   int i=json.indexOf("\""+key+"\"");
   if(i<0)return Double.NaN;
   int c=json.indexOf(':',i+key.length()+2);
   if(c<0)return Double.NaN;
   int end=c+1;
   while(end<json.length()&&Character.isWhitespace(json.charAt(end)))end++;
   int st=end;
   while(end<json.length()&&"-+.eE0123456789".indexOf(json.charAt(end))>=0)end++;
   if(end==st)return Double.NaN;
   return Double.parseDouble(json.substring(st,end));
  }catch(Throwable t){return Double.NaN;}
 }
}
