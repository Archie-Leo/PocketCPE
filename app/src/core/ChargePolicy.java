package io.github.archieleo.pocketcpe;

/**
 * P7.2 智能充电纯策略（无 Android / IO 依赖，可在电脑端注入电量测试）。
 * 固定上限 80%，恢复下限 60%，区间内保持上一次有效决策。
 * 首次启用（previous=null）：电量 >=80% 直接暂停，其余允许正常充电。
 */
public final class ChargePolicy {
 public static final int PAUSE_CAPACITY = 80;
 public static final int RESUME_CAPACITY = 60;

 public enum Decision { ALLOW, PAUSE }

 public enum Reason {
  INITIAL_ALLOW, INITIAL_PAUSE, REACHED_PAUSE, DROPPED_TO_RESUME, HOLD_ALLOW, HOLD_PAUSE, INVALID_LEVEL
 }

 public static final class Evaluation {
  public final Decision decision;
  public final boolean changed;
  public final boolean valid;
  public final Reason reason;

  public Evaluation(Decision decision, boolean changed, boolean valid, Reason reason) {
   this.decision = decision;
   this.changed = changed;
   this.valid = valid;
   this.reason = reason;
  }
 }

 private ChargePolicy() {}

 public static boolean validLevel(int level) {
  return level >= 0 && level <= 100;
 }

 public static Evaluation evaluate(Decision previous, int level) {
  if (!validLevel(level)) {
   return new Evaluation(previous == null ? Decision.ALLOW : previous, false, false, Reason.INVALID_LEVEL);
  }
  if (previous == null) {
   if (level >= PAUSE_CAPACITY) {
    return new Evaluation(Decision.PAUSE, true, true, Reason.INITIAL_PAUSE);
   }
   return new Evaluation(Decision.ALLOW, true, true, Reason.INITIAL_ALLOW);
  }
  if (previous == Decision.PAUSE) {
   if (level <= RESUME_CAPACITY) {
    return new Evaluation(Decision.ALLOW, true, true, Reason.DROPPED_TO_RESUME);
   }
   return new Evaluation(Decision.PAUSE, false, true, Reason.HOLD_PAUSE);
  }
  if (level >= PAUSE_CAPACITY) {
   return new Evaluation(Decision.PAUSE, true, true, Reason.REACHED_PAUSE);
  }
  return new Evaluation(Decision.ALLOW, false, true, Reason.HOLD_ALLOW);
 }
}
