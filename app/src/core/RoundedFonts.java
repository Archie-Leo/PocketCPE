package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

/** P5.0 字体：控制中心圆体（Resource Han Rounded 子集 + Varela Round）+ 壁纸排版字体（素材包 OFL 字体/系统 CJK 回退）。 */
final class RoundedFonts {
 private static boolean init;
 private static Typeface rhrBold,rhrMedium,varela,inter,bodoni,barlow,sansCjk,serifCjk,baloo;
 private static final Paint M=new Paint(Paint.ANTI_ALIAS_FLAG);

 private RoundedFonts(){}

 static synchronized void init(Context c){
  if(init)return;
  init=true;
  android.content.res.AssetManager a=c.getApplicationContext().getAssets();
  rhrBold=load(a,"wallpapers/fonts/ui/RhrRounded-Bold-ui.ttf",Typeface.create("sans-serif",Typeface.BOLD));
  rhrMedium=load(a,"wallpapers/fonts/ui/RhrRounded-Medium-ui.ttf",Typeface.create("sans-serif",Typeface.NORMAL));
  varela=load(a,"wallpapers/fonts/ui/VarelaRound-Regular.ttf",Typeface.create("sans-serif",Typeface.BOLD));
  inter=load(a,"wallpapers/fonts/Inter_400Regular.ttf",Typeface.create("sans-serif",Typeface.NORMAL));
  bodoni=load(a,"wallpapers/fonts/BodoniModa_400Regular.ttf",Typeface.create("serif",Typeface.NORMAL));
  barlow=load(a,"wallpapers/fonts/BarlowCondensed_700Bold.ttf",Typeface.create("sans-serif-condensed",Typeface.BOLD));
  baloo=load(a,"wallpapers/fonts/Baloo2-ExtraBold.ttf",Typeface.create("sans-serif",Typeface.BOLD));
  sansCjk=Typeface.create("sans-serif",Typeface.BOLD);
  serifCjk=Typeface.create("serif",Typeface.BOLD);
 }

 private static Typeface load(android.content.res.AssetManager a,String path,Typeface fallback){
  try{return Typeface.createFromAsset(a,path);}catch(Throwable t){return fallback;}
 }

 static Typeface rhrBold(){return rhrBold;}
 static Typeface rhrMedium(){return rhrMedium;}
 static Typeface varela(){return varela;}
 static Typeface inter(){return inter;}
 static Typeface bodoni(){return bodoni;}
 static Typeface barlow(){return barlow;}
 static Typeface baloo(){return baloo;}
 static Typeface sansCjk(){return sansCjk;}
 static Typeface serifCjk(){return serifCjk;}

 private static boolean isLatin(char ch){return ch<0x2E80;}

 private static void prep(Paint p,float size,Typeface tf,int color){
  p.reset();p.setAntiAlias(true);p.setStyle(Paint.Style.FILL);p.setTextSize(size);p.setTypeface(tf);p.setColor(color);p.setTextAlign(Paint.Align.LEFT);
 }

 /** 计算中西文混排宽度（ASCII/数字用圆润西文字体，中文用圆体子集）。 */
 static float measureMixed(String s,float size,Typeface cjk,Typeface latin){
  if(s==null||s.isEmpty())return 0f;
  float w=0f;
  int i=0;
  while(i<s.length()){
   boolean lat=isLatin(s.charAt(i));
   int j=i+1;
   while(j<s.length()&&isLatin(s.charAt(j))==lat)j++;
   M.reset();M.setAntiAlias(true);M.setTextSize(size);M.setTypeface(lat?latin:cjk);
   w+=M.measureText(s,i,j);
   i=j;
  }
  return w;
 }

 /** 混排绘制（baseline 为基线）；align 左右/居中。 */
 static float drawMixed(Canvas c,String s,float x,float baseline,float size,Typeface cjk,Typeface latin,int color,Paint.Align align,boolean fakeBold){
  if(s==null||s.isEmpty())return 0f;
  float total=measureMixed(s,size,cjk,latin);
  float start=x;
  if(align==Paint.Align.CENTER)start=x-total/2f;
  else if(align==Paint.Align.RIGHT)start=x-total;
  float cur=start;
  int i=0;
  while(i<s.length()){
   boolean lat=isLatin(s.charAt(i));
   int j=i+1;
   while(j<s.length()&&isLatin(s.charAt(j))==lat)j++;
   prep(M,size,lat?latin:cjk,color);
   M.setFakeBoldText(fakeBold&&lat);
   c.drawText(s,i,j,cur,baseline,M);
   cur+=M.measureText(s,i,j);
   i=j;
  }
  return total;
 }
}
