package io.github.archieleo.pocketcpe;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** P5.1 网络地理编码：中文城市搜索（Open-Meteo Geocoding）、反向地区名（BigDataCloud）、红米本机出口 IP 粗略定位。 */
final class WallpaperGeocoder {
 static final int CONNECT_MS=5000,READ_MS=6000;

 // 常见中文城市的本地兜底索引（与 Open-Meteo 结果合并去重，改善县级市/中文简称搜索）
 private static final String[][] LOCAL_CITIES={
  {"台山市","广东省","22.2515","112.7939"},{"江门市","广东省","22.5787","113.0819"},{"开平市","广东省","22.3762","112.6981"},
  {"鹤山市","广东省","22.7654","112.9644"},{"恩平市","广东省","22.1839","112.3066"},{"佛山市","广东省","23.0268","113.1315"},
  {"广州市","广东省","23.1291","113.2644"},{"深圳市","广东省","22.5431","114.0579"},{"东莞市","广东省","23.0207","113.7518"},
  {"中山市","广东省","22.5176","113.3928"},{"珠海市","广东省","22.2710","113.5767"},{"惠州市","广东省","23.1115","114.4152"},
  {"肇庆市","广东省","23.0472","112.4651"},{"汕头市","广东省","23.3535","116.6820"},{"湛江市","广东省","21.2707","110.3594"},
  {"茂名市","广东省","21.6630","110.9254"},{"梅州市","广东省","24.2884","116.1220"},{"清远市","广东省","23.6818","113.0560"},
  {"韶关市","广东省","24.8104","113.5972"},{"阳江市","广东省","21.8579","111.9822"},{"潮州市","广东省","23.6567","116.6226"},
  {"揭阳市","广东省","23.5497","116.3728"},{"汕尾市","广东省","22.7862","115.3751"},{"河源市","广东省","23.7463","114.7007"},
  {"云浮市","广东省","22.9152","112.0444"},{"北京市","北京市","39.9075","116.39723"},{"上海市","上海市","31.2304","121.4737"},
  {"天津市","天津市","39.3434","117.3616"},{"重庆市","重庆市","29.4316","106.9123"},{"杭州市","浙江省","30.2741","120.1551"},
  {"南京市","江苏省","32.0603","118.7969"},{"苏州市","江苏省","31.2989","120.5853"},{"武汉市","湖北省","30.5928","114.3055"},
  {"成都市","四川省","30.5728","104.0668"},{"西安市","陕西省","34.3416","108.9398"},{"郑州市","河南省","34.7466","113.6254"},
  {"长沙市","湖南省","28.2282","112.9388"},{"福州市","福建省","26.0745","119.2965"},{"厦门市","福建省","24.4798","118.0894"},
  {"南宁市","广西壮族自治区","22.8170","108.3665"},{"昆明市","云南省","24.8801","102.8329"},{"贵阳市","贵州省","26.6470","106.6302"},
  {"海口市","海南省","20.0440","110.1999"},{"济南市","山东省","36.6512","117.1201"},{"青岛市","山东省","36.0671","120.3826"},
  {"沈阳市","辽宁省","41.8057","123.4315"},{"哈尔滨市","黑龙江省","45.8038","126.5350"},{"长春市","吉林省","43.8171","125.3235"}
 };

 static final class Place {
  String name="",admin1="",country="",display="";
  double lat,lon;
  JSONObject toJson(){
   try{return new JSONObject().put("name",name).put("admin1",admin1).put("country",country).put("display",display).put("lat",lat).put("lon",lon);}catch(Exception e){return new JSONObject();}
  }
 }
 static final class IpFix {
  double lat,lon;String place="",source="";
 }

 private WallpaperGeocoder(){}

 static List<Place> search(String query) throws Exception {
  String q=query==null?"":query.trim();
  if(q.isEmpty()||q.length()>40)throw new IllegalArgumentException("城市名称需为 1~40 个字符");
  List<Place> out=new ArrayList<>();
  String qn=q.replace("市","").replace("区","").replace("县","").trim();
  for(String[] c:LOCAL_CITIES){
   String n=c[0].replace("市","");
   if(n.equals(qn)||n.startsWith(qn)||qn.startsWith(n)||n.contains(qn)){
    Place p=new Place();p.name=c[0];p.admin1=c[1];p.country="中国";
    p.lat=Double.parseDouble(c[2]);p.lon=Double.parseDouble(c[3]);
    p.display=p.name+" · "+p.admin1+" · 中国";
    out.add(p);
    if(out.size()>=4)break;
   }
  }
  try{
   String url="https://geocoding-api.open-meteo.com/v1/search?name="+URLEncoder.encode(q,"UTF-8")+"&count=8&language=zh&format=json";
   String body=httpGet(url,CONNECT_MS,READ_MS);
   JSONObject root=new JSONObject(body);
   JSONArray arr=root.optJSONArray("results");
   if(arr!=null){
    for(int i=0;i<arr.length()&&out.size()<8;i++){
     JSONObject o=arr.optJSONObject(i);
     if(o==null)continue;
     double lat=o.optDouble("latitude",Double.NaN),lon=o.optDouble("longitude",Double.NaN);
     if(!AutoWeatherPolicy.hasValidLocation(lat,lon))continue;
     boolean dup=false;
     for(Place ex:out)if(Math.abs(ex.lat-lat)<0.02&&Math.abs(ex.lon-lon)<0.02){dup=true;break;}
     if(dup)continue;
     Place p=new Place();
     p.name=o.optString("name", "");
     p.admin1=o.optString("admin1","");
     p.country=o.optString("country","");
     p.lat=lat;p.lon=lon;
     StringBuilder d=new StringBuilder(p.name);
     if(!p.admin1.isEmpty()&&!p.admin1.equals(p.name))d.append(" · ").append(p.admin1);
     if(!p.country.isEmpty())d.append(" · ").append(p.country);
     p.display=d.toString();
     if(p.name.isEmpty())continue;
     out.add(p);
    }
   }
  }catch(Throwable t){
   if(out.isEmpty())throw (t instanceof Exception)?(Exception)t:new Exception(String.valueOf(t));
  }
  return out;
 }

 /** 反向地理编码为中文地区名；失败返回空串（调用方降级到坐标/城市字段）。 */
 static String reverse(double lat,double lon){
  try{
   String url=String.format(Locale.ROOT,"https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=%.5f&longitude=%.5f&localityLanguage=zh",lat,lon);
   String body=httpGet(url,CONNECT_MS,READ_MS);
   JSONObject o=new JSONObject(body);
   String city=o.optString("city","").trim();
   String sub=o.optString("principalSubdivision","").trim();
   String locality=o.optString("locality","").trim();
   if(!city.isEmpty()&&!sub.isEmpty()&&!city.equals(sub))return sub+city;
   if(!city.isEmpty())return city;
   if(!sub.isEmpty())return sub;
   if(!locality.isEmpty())return locality;
   return o.optString("countryName","").trim();
  }catch(Throwable t){return "";}
 }

 /** 使用红米本机网络出口 IP 粗略定位（仅原生定位不可用时作为降级，低频率调用）。 */
 static IpFix ipLocate() throws Exception {
  Throwable first=null;
  try{
   String body=httpGet("https://ipinfo.io/json",CONNECT_MS,READ_MS);
   JSONObject o=new JSONObject(body);
   String loc=o.optString("loc","");
   String[] parts=loc.split(",");
   if(parts.length==2){
    double lat=Double.parseDouble(parts[0].trim()),lon=Double.parseDouble(parts[1].trim());
    if(AutoWeatherPolicy.hasValidLocation(lat,lon)){
     IpFix f=new IpFix();f.lat=lat;f.lon=lon;
     String city=o.optString("city","").trim(),region=o.optString("region","").trim();
     f.place=city.isEmpty()?region:city;
     f.source="网络IP粗略定位（ipinfo.io）";
     return f;
    }
   }
  }catch(Throwable t){first=t;}
  try{
   String body=httpGet("https://ipwho.is/",CONNECT_MS,READ_MS);
   JSONObject o=new JSONObject(body);
   if(o.optBoolean("success",false)){
    double lat=o.optDouble("latitude",Double.NaN),lon=o.optDouble("longitude",Double.NaN);
    if(AutoWeatherPolicy.hasValidLocation(lat,lon)){
     IpFix f=new IpFix();f.lat=lat;f.lon=lon;
     String city=o.optString("city","").trim(),region=o.optString("region","").trim();
     f.place=city.isEmpty()?region:city;
     f.source="网络IP粗略定位（ipwho.is）";
     return f;
    }
   }
  }catch(Throwable t){if(first!=null)throw new Exception(first.getMessage()+" / "+t.getMessage());throw t;}
  throw new Exception("网络IP定位未返回有效坐标");
 }

 static String httpGet(String url,int connectMs,int readMs)throws Exception{
  HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
  conn.setConnectTimeout(connectMs);conn.setReadTimeout(readMs);conn.setRequestMethod("GET");
  conn.setRequestProperty("Accept","application/json");
  conn.setRequestProperty("User-Agent","PocketCPE/5.1");
  try{
   int code=conn.getResponseCode();
   if(code!=200)throw new Exception("HTTP "+code);
   InputStream in=conn.getInputStream();
   StringBuilder sb=new StringBuilder();
   try(BufferedReader br=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8))){
    String line;while((line=br.readLine())!=null)sb.append(line);
   }
   return sb.toString();
  }finally{conn.disconnect();}
 }
}
