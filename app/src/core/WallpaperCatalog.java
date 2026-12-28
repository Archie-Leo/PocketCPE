package io.github.archieleo.pocketcpe;

/** 壁纸目录：与 assets/wallpapers/manifest.json 一一对应，区分星球/山河两个主题及五种排版。 */
public final class WallpaperCatalog {
 public static final String THEME_PLANET="planet";
 public static final String THEME_LANDSCAPE="landscape";
 public static final String THEME_NEWYEAR="newyear";
 public static final String STYLE_HORIZON="horizon",STYLE_CLASSIC="classic",STYLE_MINIMAL="minimal",STYLE_DAWN="dawn",STYLE_ELEGANT="elegant",STYLE_NEWYEAR="newyear";
 public static final String DEFAULT_THEME=THEME_PLANET;
 public static final String DEFAULT_PLANET="P02";      // 月球
 public static final String DEFAULT_LANDSCAPE="L01";   // 印度·慕纳茶田
 public static final String DEFAULT_NEWYEAR="";        // 开源版不包含新年主题资源
 /** 上下滑双向循环顺序：星球 → 山河 → 星球。 */
 public static final String[] THEME_ORDER={THEME_PLANET,THEME_LANDSCAPE};

 public static final class Item {
  public final String id,name,style,theme,path;
  Item(String id,String name,String style,String theme){
   this.id=id;this.name=name;this.style=style;this.theme=theme;
   this.path="wallpapers/backgrounds/"+style+"/"+id+".webp";
  }
  public boolean isPlanet(){return THEME_PLANET.equals(theme);}
 }

 public static final Item[] ITEMS={
  new Item("L01","印度·慕纳茶田",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L02","中国·大理洱海",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L03","冰岛·教会山瀑布",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L04","美国·优胜美地",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L05","斯洛文尼亚·布莱德湖",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L06","新西兰·特卡波湖",STYLE_DAWN,THEME_LANDSCAPE),
  new Item("L07","日本·富士山与樱花",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("L08","中国·玉龙雪山",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("L09","挪威·雷讷",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("L10","加拿大·梦莲湖",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("L11","意大利·五渔村日落",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("L12","印度·慕纳山城",STYLE_ELEGANT,THEME_LANDSCAPE),
  new Item("P01","地球",STYLE_HORIZON,THEME_PLANET),
  new Item("P02","月球",STYLE_HORIZON,THEME_PLANET),
  new Item("P03","火星",STYLE_HORIZON,THEME_PLANET),
  new Item("P04","水星",STYLE_HORIZON,THEME_PLANET),
  new Item("P05","土星",STYLE_CLASSIC,THEME_PLANET),
  new Item("P06","木星",STYLE_CLASSIC,THEME_PLANET),
  new Item("P07","金星",STYLE_CLASSIC,THEME_PLANET),
  new Item("P08","木卫一",STYLE_CLASSIC,THEME_PLANET),
  new Item("P09","海王星",STYLE_MINIMAL,THEME_PLANET),
  new Item("P10","天王星",STYLE_MINIMAL,THEME_PLANET),
  new Item("P11","木卫二",STYLE_MINIMAL,THEME_PLANET),
  new Item("P12","木卫三",STYLE_MINIMAL,THEME_PLANET)
 };

 private WallpaperCatalog(){}

 public static Item byId(String id){
  if(id==null)return null;
  for(Item i:ITEMS)if(i.id.equals(id))return i;
  return null;
 }

 public static String themeName(String theme){
  String t=normalizeTheme(theme);
  return THEME_LANDSCAPE.equals(t)?"山河":"星球";
 }
 public static boolean isKnownTheme(String theme){return THEME_PLANET.equals(theme)||THEME_LANDSCAPE.equals(theme);}
 public static String normalizeTheme(String theme){return isKnownTheme(theme)?theme:THEME_PLANET;}
 public static boolean isNewYear(String theme){return false;}
 /** 单张静态壁纸主题：开源版仅包含星球与山河两个多图轮播主题。 */
 public static boolean isSingleImageTheme(String theme){return false;}

 /** 主题顺序中的下一个：星球→山河→新年→星球。 */
 public static String nextTheme(String theme){
  String t=normalizeTheme(theme);
  for(int i=0;i<THEME_ORDER.length;i++)if(THEME_ORDER[i].equals(t))return THEME_ORDER[(i+1)%THEME_ORDER.length];
  return THEME_LANDSCAPE;
 }
 /** 主题顺序中的上一个：星球→新年→山河→星球。 */
 public static String previousTheme(String theme){
  String t=normalizeTheme(theme);
  for(int i=0;i<THEME_ORDER.length;i++)if(THEME_ORDER[i].equals(t))return THEME_ORDER[(i+THEME_ORDER.length-1)%THEME_ORDER.length];
  return THEME_NEWYEAR;
 }
 /**
  * 垂直手势目标主题：dir=-1（上滑，下一张从下方进入）→ 顺序下一个；dir=+1（下滑，上一张从上方进入）→ 顺序上一个。
  * 三主题首尾相接，实现星球→山河→新年→星球与反向循环。
  */
 public static String themeForSwipe(String theme,int dir){return dir<0?nextTheme(theme):previousTheme(theme);}
 /** 兼容旧调用：返回顺序下一个主题。 */
 public static String otherTheme(String theme){return nextTheme(theme);}
 public static String defaultId(String theme){
  String t=normalizeTheme(theme);
  return THEME_LANDSCAPE.equals(t)?DEFAULT_LANDSCAPE:THEME_NEWYEAR.equals(t)?DEFAULT_NEWYEAR:DEFAULT_PLANET;
 }
 /** 当前主题应显示的壁纸 ID：星球取 currentPlanet、山河取 currentLandscape、新年固定 NY01。 */
 public static String currentIdForTheme(String theme,String currentPlanet,String currentLandscape){
  String t=normalizeTheme(theme);
  if(THEME_LANDSCAPE.equals(t)){
   Item it=byId(currentLandscape);return it!=null&&THEME_LANDSCAPE.equals(it.theme)?currentLandscape:DEFAULT_LANDSCAPE;
  }
  if(THEME_NEWYEAR.equals(t))return DEFAULT_NEWYEAR;
  Item it=byId(currentPlanet);return it!=null&&THEME_PLANET.equals(it.theme)?currentPlanet:DEFAULT_PLANET;
 }

 public static Item[] forTheme(String theme){
  String t=normalizeTheme(theme);
  int n=0;for(Item i:ITEMS)if(i.theme.equals(t))n++;
  Item[] out=new Item[n];int p=0;
  for(Item i:ITEMS)if(i.theme.equals(t))out[p++]=i;
  return out;
 }

 public static String[] ids(String theme){
  Item[] a=forTheme(theme);String[] out=new String[a.length];
  for(int i=0;i<a.length;i++)out[i]=a[i].id;
  return out;
 }

 /** 校验主题内壁纸数量：星球 12（3 排版×4），山河 12（2 排版×6），新年 1（单张 NY01）。 */
 public static boolean validThemeComposition(String theme){
  String t=normalizeTheme(theme);
  Item[] a=forTheme(t);
  if(THEME_NEWYEAR.equals(t))return a.length==1&&DEFAULT_NEWYEAR.equals(a[0].id)&&STYLE_NEWYEAR.equals(a[0].style);
  if(a.length!=12)return false;
  if(THEME_PLANET.equals(t)){
   int h=0,c=0,m=0;
   for(Item i:a){if(STYLE_HORIZON.equals(i.style))h++;else if(STYLE_CLASSIC.equals(i.style))c++;else if(STYLE_MINIMAL.equals(i.style))m++;}
   return h==4&&c==4&&m==4;
  }
  int d=0,e=0;
  for(Item i:a){if(STYLE_DAWN.equals(i.style))d++;else if(STYLE_ELEGANT.equals(i.style))e++;}
  return d==6&&e==6;
 }
}
