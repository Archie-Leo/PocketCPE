package io.github.archieleo.pocketcpe;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 独立主题 Shuffle Bag：每个主题 12 张全部轮播完成后再重新洗牌，避免相邻重复。
 * 状态可序列化为 currentId + remainingCsv，便于 Core 持久化跨进程/重启恢复。
 */
public final class ShuffleBag {
 public interface Rng { int nextInt(int bound); }
 public static final Rng DEFAULT_RNG=new Rng(){public int nextInt(int n){return new Random().nextInt(n);}};

 private final String[] ids;
 private String current;
 private final List<String> remaining=new ArrayList<>();

 public ShuffleBag(String[] ids,String currentId,String remainingCsv,Rng rng){
  if(ids==null||ids.length==0)throw new IllegalArgumentException("ids");
  this.ids=ids.clone();
  this.current=valid(currentId)?currentId:ids[0];
  Rng r=rng==null?DEFAULT_RNG:rng;
  if(remainingCsv!=null&&!remainingCsv.isEmpty()){
   String[] parts=remainingCsv.split(",");
   for(String p:parts){
    String s=p.trim();
    if(valid(s)&&!s.equals(this.current)&&!remaining.contains(s))remaining.add(s);
   }
   // 若持久化数据损坏导致当前主题剩余队列为空，下次 next 会重新洗牌
  }
  // 首次使用：初始队列为除当前壁纸外的其余 11 张，保证首轮 12 张不重复
  if(remaining.isEmpty()){
   for(String id:this.ids)if(!id.equals(this.current))remaining.add(id);
   shuffle(remaining,r);
  }
 }

 private boolean valid(String id){
  if(id==null)return false;
  for(String x:ids)if(x.equals(id))return true;
  return false;
 }

 private static void shuffle(List<String> list,Rng r){
  for(int i=list.size()-1;i>0;i--){
   int j=r.nextInt(i+1);
   String t=list.get(i);list.set(i,list.get(j));list.set(j,t);
  }
 }

 /** 切换到当前主题下一张随机壁纸；队列耗尽后重新洗牌并确保首张不等于当前张。 */
 public String next(){
  Rng r=DEFAULT_RNG;
  return next(r);
 }

 public String next(Rng rng){
  Rng r=rng==null?DEFAULT_RNG:rng;
  if(remaining.isEmpty()){
   for(String id:ids)remaining.add(id);
   shuffle(remaining,r);
   if(remaining.size()>1&&remaining.get(0).equals(current)){
    int j=1+r.nextInt(remaining.size()-1);
    String t=remaining.get(0);remaining.set(0,remaining.get(j));remaining.set(j,t);
   }
  }
  String next=remaining.remove(0);
  // 防御：极端 rng 情况下仍避免相邻重复
  if(next.equals(current)&&!remaining.isEmpty()){
   String t=remaining.remove(0);
   remaining.add(next);
   next=t;
  }
  current=next;
  return current;
 }

 public String currentId(){return current;}
 public String remainingCsv(){
  StringBuilder b=new StringBuilder();
  for(String s:remaining){if(b.length()>0)b.append(',');b.append(s);}
  return b.toString();
 }
 public int remainingCount(){return remaining.size();}
}
