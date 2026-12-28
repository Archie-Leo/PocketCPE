package io.github.archieleo.pocketcpe;
import java.util.*;
public class ModeTest {
 static class Store implements ModePolicy.Store {Map<String,Boolean> m=new HashMap<>(); public boolean getBoolean(String k,boolean d){return m.getOrDefault(k,d);}public boolean putBoolean(String k,boolean v){m.put(k,v);return true;}}
 static class Settings implements ModePolicy.Settings {boolean allowed=true,sync=true;int writes;public boolean canRead(){return allowed;}public boolean canWrite(){return allowed;}public boolean getSync(){return sync;}public void setSync(boolean x){sync=x;writes++;}}
 static void check(boolean x){if(!x)throw new AssertionError();}
 public static void main(String[] x){
  Store s=new Store();Settings a=new Settings();ModePolicy p=new ModePolicy(s,a);
  check(p.enter(true)==ModePolicy.Result.APPLIED&&!a.sync&&p.snapshotPending());
  check(p.enter(true)==ModePolicy.Result.NO_CHANGE&&a.writes==1);
  ModePolicy restarted=new ModePolicy(s,a);check(restarted.exit()==ModePolicy.Result.APPLIED&&a.sync&&!s.getBoolean("active",true)&&!p.snapshotPending());
  a.allowed=false;check(p.enter(true)==ModePolicy.Result.DEGRADED);check(a.sync);check(p.exit()==ModePolicy.Result.APPLIED);
  a.allowed=true;a.sync=false;check(p.enter(true)==ModePolicy.Result.APPLIED);check(p.exit()==ModePolicy.Result.APPLIED&&!a.sync);
  check(ModePolicy.sampleSeconds(true,true)==10&&ModePolicy.sampleSeconds(true,false)==30&&ModePolicy.sampleSeconds(false,true)==300);
  BatteryPolicy.Decision b=new BatteryPolicy.Native().evaluate(new BatteryPolicy.Reading(80,30,BatteryPolicy.Power.EXTERNAL),60,80);check(!b.supported);
  System.out.println("PASS sync snapshot, idempotence, process restart recovery, no permission, original-off, sampling, battery stub");
 }
}
