package io.github.archieleo.pocketcpe;
public interface BatteryPolicy {
 enum Power { EXTERNAL, BATTERY, UNKNOWN }
 final class Reading { public final int percent; public final float temperature; public final Power power; public Reading(int p,float t,Power x){percent=p;temperature=t;power=x;} }
 final class Decision { public final boolean supported; public final String message; public Decision(boolean ok,String s){supported=ok;message=s;} }
 Decision evaluate(Reading state,int resume,int stop);
 final class Native implements BatteryPolicy {
  public Decision evaluate(Reading s,int r,int t){return new Decision(false,"系统原生充电策略");}
 }
}
