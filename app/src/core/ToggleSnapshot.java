package io.github.archieleo.pocketcpe;

/**
 * 通用开关项快照：进入 CPE 模式前保存原值并写入目标值，退出时恢复。
 * 以布尔存储键保存，可扩展多个系统开关适配器（未验证能力不注册）。
 */
public final class ToggleSnapshot {
 public interface Store { boolean getBoolean(String key,boolean fallback); boolean putBoolean(String key,boolean value); }
 public interface Adapter {
  String key();
  boolean canRead();
  boolean canWrite();
  boolean get();
  void set(boolean value);
  /** 进入 CPE 模式时的目标值，默认关闭。 */
  default boolean cpeValue(){return false;}
 }
 public enum Result { APPLIED,NO_CHANGE,DEGRADED,FAILED }

 static final String SAVED="snap.saved.",TAKEN="snap.taken.";

 public static boolean pending(Store store,Adapter a){
  return store.getBoolean(TAKEN+a.key(),false);
 }

 /** 保存原值并应用目标值；权限不足返回 DEGRADED 且不落快照标记。 */
 public static Result apply(Store store,Adapter a,boolean target){
  if(!a.canRead()||!a.canWrite())return Result.DEGRADED;
  boolean original;
  try{original=a.get();}catch(RuntimeException e){return Result.DEGRADED;}
  if(!store.putBoolean(SAVED+a.key(),original))return Result.FAILED;
  try{
   if(original!=target)a.set(target);
   if(!store.putBoolean(TAKEN+a.key(),true))return Result.FAILED;
   return original==target?Result.NO_CHANGE:Result.APPLIED;
  }catch(RuntimeException e){
   return Result.DEGRADED;
  }
 }

 /** 按快照恢复；若当前值已被其他操作改成与快照相同则不写入。 */
 public static Result restore(Store store,Adapter a){
  if(!store.getBoolean(TAKEN+a.key(),false))return Result.NO_CHANGE;
  if(!a.canRead()||!a.canWrite())return Result.DEGRADED;
  boolean saved=store.getBoolean(SAVED+a.key(),true);
  try{
   if(a.get()!=saved)a.set(saved);
   if(!store.putBoolean(TAKEN+a.key(),false))return Result.FAILED;
   return Result.APPLIED;
  }catch(RuntimeException e){
   return Result.DEGRADED;
  }
 }
}
