package io.github.archieleo.pocketcpe;

/**
 * 纯模式策略：系统变更只通过能力适配器执行。
 * 主开关（全局自动同步）通过 ToggleSnapshot 快照/恢复，并支持额外的开关项适配器。
 */
public final class ModePolicy {
 public enum Mode { NORMAL, CPE }
 public interface Store extends ToggleSnapshot.Store { }
 public interface Settings { boolean canRead(); boolean canWrite(); boolean getSync(); void setSync(boolean value); }
 public enum Result { APPLIED, NO_CHANGE, DEGRADED, FAILED }

 private final Store store; private final Settings settings; private final ToggleSnapshot.Adapter[] extras;
 private final ToggleSnapshot.Adapter sync=new ToggleSnapshot.Adapter(){
  public String key(){return "master_sync";}
  public boolean canRead(){return settings.canRead();}
  public boolean canWrite(){return settings.canWrite();}
  public boolean get(){return settings.getSync();}
  public void set(boolean v){settings.setSync(v);}
  public boolean cpeValue(){return false;}
 };

 public ModePolicy(Store s,Settings a){this(s,a,new ToggleSnapshot.Adapter[0]);}

 /** 额外开关项适配器（默认空；未验证能力不得注册）。 */
 public ModePolicy(Store s,Settings a,ToggleSnapshot.Adapter... extra){store=s;settings=a;extras=extra==null?new ToggleSnapshot.Adapter[0]:extra;}

 public Result enter(boolean disableSync){
  if(store.getBoolean("active",false))return Result.NO_CHANGE;
  // 若上次退出恢复未完成（权限不足等），先尝试恢复旧快照，避免覆盖原值
  if(snapshotPending()){
   restorePending();
   if(snapshotPending())return Result.DEGRADED;
  }
  if(!store.putBoolean("active",true))return Result.FAILED;
  boolean degraded=false;
  if(disableSync){
   ToggleSnapshot.Result r=ToggleSnapshot.apply(store,sync,false);
   if(r==ToggleSnapshot.Result.FAILED)return Result.FAILED;
   if(r==ToggleSnapshot.Result.DEGRADED)degraded=true;
  }
  for(ToggleSnapshot.Adapter a:extras){
   ToggleSnapshot.Result r=ToggleSnapshot.apply(store,a,a.cpeValue());
   if(r==ToggleSnapshot.Result.FAILED)return Result.FAILED;
   if(r==ToggleSnapshot.Result.DEGRADED)degraded=true;
  }
  return degraded?Result.DEGRADED:Result.APPLIED;
 }

 public Result exit(){
  boolean active=store.getBoolean("active",false);
  if(!active&&!snapshotPending())return Result.NO_CHANGE;
  boolean degraded=restorePending()==Result.DEGRADED;
  if(active&&!store.putBoolean("active",false))return Result.FAILED;
  return degraded?Result.DEGRADED:Result.APPLIED;
 }

 /** 无 activity 状态变化时也尝试恢复未完成的快照（退出重试）。 */
 public Result restorePending(){
  boolean degraded=false;
  if(ToggleSnapshot.pending(store,sync)){
   ToggleSnapshot.Result r=ToggleSnapshot.restore(store,sync);
   if(r==ToggleSnapshot.Result.DEGRADED)degraded=true;
   else if(r==ToggleSnapshot.Result.FAILED)return Result.FAILED;
  }
  for(ToggleSnapshot.Adapter a:extras){
   if(!ToggleSnapshot.pending(store,a))continue;
   ToggleSnapshot.Result r=ToggleSnapshot.restore(store,a);
   if(r==ToggleSnapshot.Result.DEGRADED)degraded=true;
   else if(r==ToggleSnapshot.Result.FAILED)return Result.FAILED;
  }
  return degraded?Result.DEGRADED:Result.APPLIED;
 }

 /** 当前模式进入期间是否仍有未恢复的快照（例如权限不足导致恢复延迟）。 */
 public boolean snapshotPending(){
  if(ToggleSnapshot.pending(store,sync))return true;
  for(ToggleSnapshot.Adapter a:extras)if(ToggleSnapshot.pending(store,a))return true;
  return false;
 }

 public static int sampleSeconds(boolean visible,boolean external){return !visible?300:external?10:30;}
}
