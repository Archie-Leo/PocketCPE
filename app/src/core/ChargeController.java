package local.redmi.cpe;

/**
 * P7.2/P7.3 智能充电状态机（纯 Java，无 Android/IO 依赖，可注入时钟与 MockChargeBackend 测试）。
 * 所有 now 参数必须是包含深度休眠的单调时钟（Android 使用 SystemClock.elapsedRealtime）。
 *
 * 安全原则：
 * - 只有 enabled && cpeActive && serviceAlive 同时成立时才可能请求暂停充电；
 * - 普通模式、未启用CPE、退出CPE、关闭开关、拔掉外电、读数异常、温度异常、控制失败时都优先撤销本应用请求；
 * - 暂停请求必须通过后端租约续期维持，核心服务/APP 消失后由特权服务超时恢复 current_cmd=0 0；
 * - 控制权不明确或发生异常时进入 ERROR_RECOVERING，持续尝试恢复原厂充电管理，不覆盖原厂温控/故障保护。
 */
public final class ChargeController {
 public static final long LEASE_TTL_MS = 60_000L;
 public static final long RENEW_INTERVAL_MS = 20_000L;
 public static final long VERIFY_INTERVAL_MS = 60_000L;
 public static final long ERROR_RETRY_MS = 15_000L;
 /** 控制期间允许的温度上限；达到或超过该温度时撤销本应用暂停请求，交回原厂温控。 */
 public static final float MAX_CONTROL_TEMP_C = 50.0f;

 public enum State {
  FACTORY, NORMAL_CHARGING, PAUSED, WAITING_POWER, NOT_AUTHORIZED, NOT_CPE, ERROR_RECOVERING
 }

 public enum Fault { NONE, SENSOR, CONTROL, RELEASE, STATE_MISMATCH }

 public static String label(State state) {
  if (state == null) return "原厂充电管理";
  switch (state) {
   case NORMAL_CHARGING: return "正常充电";
   case PAUSED: return "已暂停充电";
   case WAITING_POWER: return "等待外部供电";
   case NOT_AUTHORIZED: return "未获得控制权限";
   case NOT_CPE: return "未启用CPE模式";
   case ERROR_RECOVERING: return "控制异常，正在恢复";
   case FACTORY:
   default: return "原厂充电管理";
  }
 }

 public static final class Battery {
  public final int level;
  public final float tempC;
  public final boolean externalPower;

  public Battery(int level, float tempC, boolean externalPower) {
   this.level = level;
   this.tempC = tempC;
   this.externalPower = externalPower;
  }

  public boolean levelValid() {
   return ChargePolicy.validLevel(level);
  }

  public boolean tempValid() {
   return !Float.isNaN(tempC) && tempC >= -20.0f && tempC < MAX_CONTROL_TEMP_C;
  }
 }

 /** 配置与上次有效决策的持久化抽象。 */
 public interface Store {
  boolean chargeEnabled();
  void setChargeEnabled(boolean enabled);
  ChargePolicy.Decision loadDecision();
  void saveDecision(ChargePolicy.Decision decision);
 }

 private final ChargeBackend backend;
 private final Store store;

 private boolean enabled;
 private ChargePolicy.Decision decision;
 private boolean cpeActive;
 private boolean serviceAlive;
 private Battery battery;

 private State state = State.FACTORY;
 private String detail = "原厂充电管理";
 private long lastChangeAt;

 private boolean backendKnown;
 private boolean backendAvailable;
 private boolean backendSupported;
 private String backendDetail = "";
 private boolean pausedActive;
 private long leaseRemainingMs;
 private long lastLeaseUpdateAt;
 private long lastRenewAt;
 private long lastQueryAt;

 private Fault fault = Fault.NONE;
 private String errorDetail = "";

 public ChargeController(ChargeBackend backend, Store store) {
  this.backend = backend;
  this.store = store;
  this.enabled = store.chargeEnabled();
  this.decision = store.loadDecision();
  if (!enabled) {
   this.decision = null;
   state = State.FACTORY;
   detail = label(state);
  } else {
   state = State.NOT_CPE;
   detail = label(state);
  }
 }

 // ---------- 外部输入 ----------

 public synchronized void setEnabled(boolean on, long now) {
  if (enabled == on) {
   reconcile(now, true);
   return;
  }
  enabled = on;
  store.setChargeEnabled(on);
  if (!on) {
   decision = null;
   store.saveDecision(null);
  } else if (decision == null && battery != null && battery.levelValid()) {
   ChargePolicy.Evaluation ev = ChargePolicy.evaluate(null, battery.level);
   if (ev.valid) {
    decision = ev.decision;
    store.saveDecision(decision);
   }
  }
  if (on) backendKnown = false;
  reconcile(now, true);
 }

 public synchronized void setCpeActive(boolean active, long now) {
  if (cpeActive == active) return;
  cpeActive = active;
  if (active) backendKnown = false;
  reconcile(now, active);
 }

 public synchronized void setServiceAlive(boolean alive, long now) {
  if (serviceAlive == alive) return;
  serviceAlive = alive;
  if (alive) backendKnown = false;
  reconcile(now, alive);
 }

 public synchronized void onBattery(Battery b, long now) {
  battery = b;
  if (enabled && b != null && b.levelValid()) {
   ChargePolicy.Evaluation ev = ChargePolicy.evaluate(decision, b.level);
   if (ev.valid && (decision == null || ev.changed)) {
    decision = ev.decision;
    store.saveDecision(decision);
   }
  }
  reconcile(now, false);
 }

 public synchronized void tick(long now) {
  reconcile(now, true);
 }

 // ---------- 状态查询 ----------

 public synchronized State state() { return state; }
 public synchronized String stateLabel() { return label(state); }
 public synchronized String detail() { return detail; }
 public synchronized Fault fault() { return fault; }
 public synchronized String errorDetail() { return errorDetail; }
 public synchronized boolean enabled() { return enabled; }
 public synchronized ChargePolicy.Decision decision() { return decision; }
 public synchronized boolean pausedActive() { return pausedActive; }
 public synchronized boolean cpeActive() { return cpeActive; }
 public synchronized boolean serviceAlive() { return serviceAlive; }
 public synchronized boolean backendKnown() { return backendKnown; }
 public synchronized boolean backendAvailable() { return backendAvailable; }
 public synchronized boolean backendSupported() { return backendSupported; }
 public synchronized String backendDetail() { return backendDetail; }
 public synchronized Battery battery() { return battery; }
 public synchronized long lastChangeAt() { return lastChangeAt; }

 public synchronized long leaseRemainingMs(long now) {
  if (!pausedActive || !backendKnown) return 0L;
  long elapsed = Math.max(0L, now - lastLeaseUpdateAt);
  long left = leaseRemainingMs - elapsed;
  return left > 0L ? left : 0L;
 }

 /** 建议下一次低频核对间隔；<=0 表示无需定时器（等待广播或模式变化）。 */
 public synchronized long nextWakeMs(long now) {
  if (fault != Fault.NONE) return ERROR_RETRY_MS;
  if (!cpeActive || !serviceAlive) return -1L;
  if (!enabled) return VERIFY_INTERVAL_MS; // 仅 CPE 模式下的只读能力探测，不写节点
  if (state == State.WAITING_POWER) return -1L;
  if (pausedActive) {
   long d = RENEW_INTERVAL_MS - (now - lastRenewAt);
   return d < 1000L ? 1000L : d;
  }
  if (state == State.NORMAL_CHARGING || state == State.PAUSED) {
   long d = VERIFY_INTERVAL_MS - (now - lastQueryAt);
   return d < 1000L ? 1000L : d;
  }
  if (state == State.NOT_AUTHORIZED) return VERIFY_INTERVAL_MS;
  return ERROR_RETRY_MS;
 }

 public synchronized ChargePolicy.Decision evaluateNow(int level) {
  ChargePolicy.Evaluation ev = ChargePolicy.evaluate(decision, level);
  return ev.valid ? ev.decision : null;
 }

 // ---------- 状态机 ----------

 private void reconcile(long now, boolean forceQuery) {
  boolean wantControl = enabled && cpeActive && serviceAlive;

  if (!wantControl) {
   if (pausedActive && !releaseBackend(now)) {
    fault = Fault.RELEASE;
    errorDetail = "恢复原厂充电失败，正在重试";
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
   if (!enabled && cpeActive && serviceAlive) {
    // 开关关闭但处于 CPE 模式：只做低频只读能力探测，不申请暂停、不写充电节点
    if (!backendKnown || forceQuery || now - lastQueryAt >= VERIFY_INTERVAL_MS) {
     ChargeBackend.Status q = safeQuery();
     lastQueryAt = now;
     lastLeaseUpdateAt = now;
     backendKnown = true;
     backendSupported = q.supported;
     backendAvailable = q.supported && q.available;
     backendDetail = q.detail;
     leaseRemainingMs = 0L;
     if (q.foreign) {
      clearFault();
      backendDetail = "FOREIGN_PAUSE";
      setState(State.NOT_AUTHORIZED, "检测到其他来源已暂停充电，保持现状，不覆盖", now);
      return;
     }
    }
    clearFault();
    setState(State.FACTORY, label(State.FACTORY), now);
    return;
   }
   backendKnown = false;
   if (!enabled) {
    clearFault();
    setState(State.FACTORY, label(State.FACTORY), now);
   } else if (!cpeActive) {
    clearFault();
    setState(State.NOT_CPE, "未启用CPE模式，原厂充电管理", now);
   } else {
    // enabled && cpeActive && !serviceAlive：核心服务不在，不能接管/保持限制
    clearFault();
    setState(State.ERROR_RECOVERING, "CPE核心服务未运行，已恢复原厂管理", now);
   }
   return;
  }

  // 有效控制的条件：读数合法、温度在可控制范围
  if (battery == null || !battery.levelValid() || !battery.tempValid()) {
   if (pausedActive && !releaseBackend(now)) {
    fault = Fault.RELEASE;
    errorDetail = "读数异常，恢复原厂充电失败，正在重试";
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
   fault = Fault.SENSOR;
   errorDetail = battery == null ? "等待电池读数"
    : (!battery.levelValid() ? "电量读数异常（" + battery.level + "%），已恢复原厂管理"
    : "电池温度异常（" + String.format(java.util.Locale.US, "%.1f", battery.tempC) + "°C），已恢复原厂管理");
   setState(State.ERROR_RECOVERING, errorDetail, now);
   return;
  }
  if (fault == Fault.SENSOR) {
   fault = Fault.NONE;
   errorDetail = "";
  }

  // 恢复路径：任何控制/释放/状态不一致故障，先查询并确认已回到原厂管理，再重新评估
  if (fault != Fault.NONE) {
   ChargeBackend.Status q = safeQuery();
   lastQueryAt = now;
   lastLeaseUpdateAt = now;
   backendKnown = true;
   backendSupported = q.supported;
   backendAvailable = q.supported && q.available;
   backendDetail = q.detail;
   leaseRemainingMs = q.leaseRemainingMs;
   if (!backendAvailable) {
    if (pausedActive) {
     fault = Fault.RELEASE;
     errorDetail = "特权服务不可用，暂停状态未确认，正在重试恢复原厂充电";
    } else if (fault != Fault.RELEASE) {
     fault = Fault.CONTROL;
     errorDetail = "特权服务不可用，等待恢复原厂充电确认";
    } else {
     errorDetail = "等待特权服务恢复并确认原厂充电";
    }
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
   if (q.foreign) {
    pausedActive = false;
    clearFault();
    backendDetail = "FOREIGN_PAUSE";
    setState(State.NOT_AUTHORIZED, "检测到其他来源已暂停充电，保持现状，不覆盖", now);
    return;
   }
   if (q.paused) {
    pausedActive = true;
    if (!releaseBackend(now)) {
     fault = Fault.RELEASE;
     errorDetail = "恢复原厂充电失败，正在重试";
     setState(State.ERROR_RECOVERING, errorDetail, now);
     return;
    }
    // 已写回 0 0 并回读确认，仍保留一次“正在恢复”状态，下一次核对/事件继续
    setState(State.ERROR_RECOVERING, "已恢复到原厂充电，等待下一次核对", now);
    return;
   }
   pausedActive = false;
   clearFault();
   // 继续按当前策略重新评估；此时后端已确认处于原厂管理
  }

  // 续约
  if (pausedActive && now - lastRenewAt >= RENEW_INTERVAL_MS) {
   ChargeBackend.Result r = safeRenew(LEASE_TTL_MS);
   lastQueryAt = now;
   if (r != null && r.ok && r.paused) {
    lastRenewAt = now;
    leaseRemainingMs = LEASE_TTL_MS;
    lastLeaseUpdateAt = now;
    backendKnown = true;
    backendAvailable = true;
    backendSupported = true;
    backendDetail = "";
   } else if (r != null && r.authoritative && !r.paused) {
    pausedActive = false;
    fault = Fault.STATE_MISMATCH;
    errorDetail = "暂停租约状态不一致，已恢复原厂管理";
    backendKnown = false;
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   } else {
    fault = Fault.RELEASE;
    errorDetail = "暂停续约失败，正在恢复原厂管理";
    backendKnown = false;
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
  }

  // 后端状态查询（控制开始、强制核对、或低频周期核对）
  boolean queryNeeded = !backendKnown || (!pausedActive && (forceQuery || now - lastQueryAt >= VERIFY_INTERVAL_MS));
  if (queryNeeded) {
   ChargeBackend.Status q = safeQuery();
   lastQueryAt = now;
   lastLeaseUpdateAt = now;
   backendKnown = true;
   backendSupported = q.supported;
   backendAvailable = q.supported && q.available;
   backendDetail = q.detail;
   leaseRemainingMs = q.leaseRemainingMs;
   if (!backendAvailable) {
    if (pausedActive) {
     fault = Fault.RELEASE;
     errorDetail = "特权服务不可用，暂停状态未确认，正在恢复原厂管理";
     setState(State.ERROR_RECOVERING, errorDetail, now);
     return;
    }
    fault = Fault.NONE;
    errorDetail = "";
    setState(State.NOT_AUTHORIZED, q.supported
     ? "未检测到特权充电服务，当前仅使用原厂充电管理"
     : "设备不兼容，已禁止底层充电控制", now);
    return;
   }
   if (q.foreign) {
    // current_cmd 处于暂停但不属于本应用：绝不调用 revoke 覆盖其他来源的控制状态
    pausedActive = false;
    clearFault();
    backendDetail = "FOREIGN_PAUSE";
    setState(State.NOT_AUTHORIZED, "检测到其他来源已暂停充电，保持现状，不覆盖", now);
    return;
   }
   if (q.paused && !pausedActive) {
    // 残留暂停（可能来自上次进程/租约尚未过期）：先恢复原厂，再按当前策略重新评估
    pausedActive = true;
    if (!releaseBackend(now)) {
     fault = Fault.RELEASE;
     errorDetail = "检测到残留暂停，恢复原厂充电失败";
     setState(State.ERROR_RECOVERING, errorDetail, now);
     return;
    }
   } else if (!q.paused && pausedActive) {
    pausedActive = false;
    fault = Fault.STATE_MISMATCH;
    errorDetail = "检测到充电控制状态不一致，已恢复原厂管理";
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
  }

  // 外电不在线：不保持暂停请求，等待重新插入后按上一次有效决策重新评估
  if (!battery.externalPower) {
   if (pausedActive && !releaseBackend(now)) {
    fault = Fault.RELEASE;
    errorDetail = "外部供电中断，撤销暂停失败，正在重试";
    setState(State.ERROR_RECOVERING, errorDetail, now);
    return;
   }
   setState(State.WAITING_POWER, "等待外部供电", now);
   return;
  }

  // 正常控制：确保有决策
  if (decision == null) {
   ChargePolicy.Evaluation ev = ChargePolicy.evaluate(null, battery.level);
   if (ev.valid && ev.decision != null) {
    decision = ev.decision;
    store.saveDecision(decision);
   }
  }

  boolean wantPause = decision == ChargePolicy.Decision.PAUSE;
  if (wantPause) {
   if (pausedActive) {
    setState(State.PAUSED, "已暂停充电", now);
    return;
   }
   ChargeBackend.Result r = safePause(LEASE_TTL_MS);
   lastQueryAt = now;
   if (r != null && r.ok && r.paused) {
    pausedActive = true;
    lastRenewAt = now;
    leaseRemainingMs = LEASE_TTL_MS;
    lastLeaseUpdateAt = now;
    backendKnown = true;
    backendAvailable = true;
    backendSupported = true;
    backendDetail = "";
    setState(State.PAUSED, "已暂停充电", now);
    return;
   }
   // 暂停失败：尝试恢复原厂（即使失败也保持错误状态并低频重试）
   boolean mayPaused = r != null && r.authoritative && r.paused;
   pausedActive = mayPaused;
   boolean released = releaseBackend(now);
   if (!released && pausedActive) {
    fault = Fault.RELEASE;
    errorDetail = "暂停充电失败且撤销结果未确认，正在恢复原厂管理";
   } else {
    pausedActive = false;
    fault = Fault.CONTROL;
    errorDetail = "暂停充电失败，已恢复原厂管理，正在重试";
   }
   setState(State.ERROR_RECOVERING, errorDetail, now);
   return;
  }

  // 决策为 ALLOW：释放任何本应用暂停请求
  if (pausedActive && !releaseBackend(now)) {
   fault = Fault.RELEASE;
   errorDetail = "撤销暂停失败，正在恢复原厂管理";
   setState(State.ERROR_RECOVERING, errorDetail, now);
   return;
  }
  setState(State.NORMAL_CHARGING, "正常充电", now);
 }

 // ---------- 后端操作封装 ----------

 private boolean releaseBackend(long now) {
  boolean prior = pausedActive;
  ChargeBackend.Result r = null;
  try {
   r = backend.revoke();
  } catch (Throwable ignored) {}
  lastQueryAt = now;
  lastLeaseUpdateAt = now;
  if (r != null && r.ok && !r.paused) {
   pausedActive = false;
   leaseRemainingMs = 0L;
   backendKnown = true;
   backendAvailable = true;
   backendSupported = true;
   backendDetail = "";
   return true;
  }
  if (r != null && r.authoritative && "FOREIGN_STATE".equals(r.detail)) {
   // 当前暂停属于其他来源；helper 拒绝写入，本应用视为已不再持有暂停理由
   pausedActive = false;
   leaseRemainingMs = 0L;
   backendKnown = true;
   backendAvailable = true;
   backendSupported = true;
   backendDetail = "FOREIGN_PAUSE";
   return true;
  }
  pausedActive = prior || (r != null && r.authoritative && r.paused);
  backendKnown = false;
  backendAvailable = r != null && r.ok;
  leaseRemainingMs = 0L;
  backendDetail = r == null ? "REVOKE_ERROR" : r.detail;
  return false;
 }

 private ChargeBackend.Status safeQuery() {
  try {
   ChargeBackend.Status s = backend.query();
   if (s != null) return s;
  } catch (Throwable ignored) {}
  return new ChargeBackend.Status(false, false, false, 0L, "QUERY_ERROR");
 }

 private ChargeBackend.Result safePause(long ttlMs) {
  try {
   return backend.pause(ttlMs);
  } catch (Throwable ignored) {
   return null;
  }
 }

 private ChargeBackend.Result safeRenew(long ttlMs) {
  try {
   return backend.renew(ttlMs);
  } catch (Throwable ignored) {
   return null;
  }
 }

 private void clearFault() {
  fault = Fault.NONE;
  errorDetail = "";
 }

 private void setState(State next, String nextDetail, long now) {
  if (next == null) next = State.FACTORY;
  String d = nextDetail == null ? "" : nextDetail;
  if (state != next || !detail.equals(d)) {
   state = next;
   detail = d;
   lastChangeAt = now;
  }
 }
}
