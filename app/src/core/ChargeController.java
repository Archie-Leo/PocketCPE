package io.github.archieleo.pocketcpe;

/**
 * P7.2/P7.3/P8.3.1 智能充电状态机（纯 Java，无 Android/IO 依赖，可注入时钟与 MockChargeBackend 测试）。
 * 所有 now 参数必须是包含深度休眠的单调时钟（Android 使用 SystemClock.elapsedRealtime）。
 *
 * 安全原则：
 * - 只有 enabled && cpeActive && serviceAlive 同时成立时才可能请求暂停充电；
 * - 普通模式、未启用CPE、退出CPE、关闭开关、拔掉外电等正常事件会撤销本应用暂停请求，不触发严重故障锁定；
 * - 严重温度异常、传感器异常、控制异常、恢复失败、状态不一致（含外部安全恢复）触发时：
 *   1) 立即尝试撤销本服务持有的暂停并回读确认；
 *   2) 进入持久化故障锁定（FAULT_LOCKED），禁止后续刷新/重启/恢复自动解除并重新暂停充电；
 *   3) 必须由用户主动调用 resetSafetyLock 并确认异常已消除且已回到原厂管理后，才允许解除锁定。
 */
public final class ChargeController {
 public static final long LEASE_TTL_MS = 60_000L;
 public static final long RENEW_INTERVAL_MS = 20_000L;
 public static final long VERIFY_INTERVAL_MS = 60_000L;
 public static final long ERROR_RETRY_MS = 15_000L;
 /** 控制期间允许的温度上限；达到或超过该温度时撤销本应用暂停请求并锁定。 */
 public static final float MAX_CONTROL_TEMP_C = 50.0f;

 public enum State {
  FACTORY, NORMAL_CHARGING, PAUSED, WAITING_POWER, NOT_AUTHORIZED, NOT_CPE, ERROR_RECOVERING, FAULT_LOCKED
 }

 public enum Fault { NONE, SENSOR, CONTROL, RELEASE, STATE_MISMATCH }

 public static final class ResetResult {
  public final boolean ok;
  public final String error;
  public final String message;

  public ResetResult(boolean ok, String error, String message) {
   this.ok = ok;
   this.error = error == null ? "" : error;
   this.message = message == null ? "" : message;
  }
 }

 public static String label(State state) {
  if (state == null) return "原厂充电管理";
  switch (state) {
   case NORMAL_CHARGING: return "正常充电";
   case PAUSED: return "已暂停充电";
   case WAITING_POWER: return "等待外部供电";
   case NOT_AUTHORIZED: return "未获得控制权限";
   case NOT_CPE: return "未启用CPE模式";
   case ERROR_RECOVERING: return "控制异常，正在恢复";
   case FAULT_LOCKED: return "安全故障已锁定";
   case FACTORY:
   default: return "原厂充电管理";
  }
 }

 public static String faultLabel(Fault f) {
  if (f == null || f == Fault.NONE) return "无";
  switch (f) {
   case SENSOR: return "电池读数/温度异常";
   case CONTROL: return "暂停控制失败";
   case RELEASE: return "恢复原厂充电失败";
   case STATE_MISMATCH: return "控制状态不一致";
   default: return f.name();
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

 /** 配置、上次有效决策与安全故障锁存状态的持久化抽象。 */
 public interface Store {
  boolean chargeEnabled();
  void setChargeEnabled(boolean enabled);
  ChargePolicy.Decision loadDecision();
  void saveDecision(ChargePolicy.Decision decision);

  default boolean safetyLocked() { return false; }
  default void setSafetyLocked(boolean locked) {}
  default Fault lockedFault() { return Fault.NONE; }
  default void setLockedFault(Fault fault) {}
  default String lockedReason() { return ""; }
  default void setLockedReason(String reason) {}
  default boolean lockedReleasePending() { return false; }
  default void setLockedReleasePending(boolean pending) {}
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

 // 持久化严重故障锁存状态
 private boolean safetyLocked;
 private Fault lockedFault = Fault.NONE;
 private String lockedReason = "";
 private boolean lockedReleasePending;

 public ChargeController(ChargeBackend backend, Store store) {
  this.backend = backend;
  this.store = store;
  this.enabled = store.chargeEnabled();
  this.decision = store.loadDecision();
  this.safetyLocked = store.safetyLocked();
  this.lockedFault = store.lockedFault() == null ? Fault.NONE : store.lockedFault();
  this.lockedReason = store.lockedReason() == null ? "" : store.lockedReason();
  this.lockedReleasePending = store.lockedReleasePending();
  if (this.safetyLocked) {
   this.fault = this.lockedFault == Fault.NONE ? Fault.CONTROL : this.lockedFault;
   this.errorDetail = this.lockedReason.isEmpty() ? "安全故障已锁定，已暂停智能充电控制" : this.lockedReason;
   this.pausedActive = this.lockedReleasePending;
   this.state = State.FAULT_LOCKED;
   this.detail = this.lockedReleasePending
    ? this.errorDetail + "（恢复原厂充电尚未确认，正在重试）"
    : this.errorDetail;
  } else if (!enabled) {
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
  } else if (!safetyLocked && decision == null && battery != null && battery.levelValid()) {
   ChargePolicy.Evaluation ev = ChargePolicy.evaluate(null, battery.level);
   if (ev.valid) {
    decision = ev.decision;
    store.saveDecision(decision);
   }
  }
  if (on && !safetyLocked) backendKnown = false;
  reconcile(now, true);
 }

 public synchronized void setCpeActive(boolean active, long now) {
  if (cpeActive == active) return;
  cpeActive = active;
  if (active && !safetyLocked) backendKnown = false;
  reconcile(now, active);
 }

 public synchronized void setServiceAlive(boolean alive, long now) {
  if (serviceAlive == alive) return;
  serviceAlive = alive;
  if (alive && !safetyLocked) backendKnown = false;
  reconcile(now, alive);
 }

 public synchronized void onBattery(Battery b, long now) {
  battery = b;
  if (!safetyLocked && enabled && b != null && b.levelValid()) {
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

 /**
  * 用户主动复位安全故障锁存。
  * 仅在电池传感器读数合法、温度正常，且已回读确认原厂充电管理后才会解除锁定。
  */
 public synchronized ResetResult resetSafetyLock(long now) {
  if (!safetyLocked) {
   return new ResetResult(true, "", "当前未处于安全故障锁定状态");
  }
  if (battery == null || !battery.levelValid() || !battery.tempValid()) {
   String msg = battery == null ? "等待电池读数正常后再复位"
    : (!battery.levelValid() ? "电量读数仍异常（" + battery.level + "%），无法复位"
    : "电池温度仍异常（" + String.format(java.util.Locale.US, "%.1f", battery.tempC) + "°C），无法复位");
   return new ResetResult(false, "SENSOR_UNSAFE", msg);
  }
  // 复位前必须确认本服务未持有暂停控制（或已成功恢复原厂管理）
  if (lockedReleasePending || pausedActive) {
   if (!releaseBackend(now)) {
    setLockedReleasePending(true);
    updateLockedDetail(now);
    return new ResetResult(false, "RELEASE_NOT_CONFIRMED", "尚未确认恢复原厂充电管理，无法复位");
   }
   setLockedReleasePending(false);
  } else if (cpeActive && serviceAlive) {
   ChargeBackend.Status q = safeQuery();
   lastQueryAt = now;
   lastLeaseUpdateAt = now;
   backendKnown = true;
   backendSupported = q.supported;
   backendAvailable = q.supported && q.available;
   backendDetail = q.detail;
   leaseRemainingMs = q.leaseRemainingMs;
   if (q.available && !q.foreign && q.paused) {
    pausedActive = true;
    if (!releaseBackend(now)) {
     setLockedReleasePending(true);
     updateLockedDetail(now);
     return new ResetResult(false, "RELEASE_NOT_CONFIRMED", "检测到残留暂停且恢复失败，无法复位");
    }
   }
  }
  // 确认安全后清除锁存，并重置旧决策以便按当前电量重新评估
  safetyLocked = false;
  lockedFault = Fault.NONE;
  lockedReason = "";
  lockedReleasePending = false;
  store.setSafetyLocked(false);
  store.setLockedFault(Fault.NONE);
  store.setLockedReason("");
  store.setLockedReleasePending(false);
  clearFault();
  decision = null;
  store.saveDecision(null);
  backendKnown = false;
  reconcile(now, true);
  return new ResetResult(true, "", "已解除安全故障锁定");
 }

 // ---------- 状态查询 ----------

 public synchronized State state() { return state; }
 public synchronized String stateLabel() { return label(state); }
 public synchronized String detail() { return detail; }
 public synchronized Fault fault() { return fault; }
 public synchronized String errorDetail() { return errorDetail; }
 public synchronized boolean safetyLocked() { return safetyLocked; }
 public synchronized Fault lockedFault() { return lockedFault; }
 public synchronized String lockedReason() { return lockedReason; }
 public synchronized boolean lockedReleasePending() { return lockedReleasePending; }
 public synchronized boolean canResetSafetyLock() {
  if (!safetyLocked) return false;
  return battery != null && battery.levelValid() && battery.tempValid();
 }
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
  if (safetyLocked) {
   return lockedReleasePending ? ERROR_RETRY_MS : -1L;
  }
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
  // 故障锁存期间严禁自动解除或发起任何 PAUSE；若恢复尚未确认则仅重试释放/回读
  if (safetyLocked) {
   if (lockedReleasePending || pausedActive) {
    if (releaseBackend(now)) {
     setLockedReleasePending(false);
    } else {
     setLockedReleasePending(true);
    }
   }
   updateLockedDetail(now);
   return;
  }

  boolean wantControl = enabled && cpeActive && serviceAlive;

  if (!wantControl) {
   if (pausedActive && !releaseBackend(now)) {
    lockSafety(Fault.RELEASE, "恢复原厂充电失败，已锁定智能控制", true, now);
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
    // enabled && cpeActive && !serviceAlive：核心服务停止但未持有暂停时，不触发严重故障锁定
    clearFault();
    setState(State.ERROR_RECOVERING, "CPE核心服务未运行，已恢复原厂管理", now);
   }
   return;
  }

  // 严重温度/传感器异常：立即撤销暂停并持久化锁定（温度回落也不会自动重新接管）
  if (battery == null || !battery.levelValid() || !battery.tempValid()) {
   String reason = battery == null ? "等待电池读数"
    : (!battery.levelValid() ? "电量读数异常（" + battery.level + "%），已锁定并恢复原厂管理"
    : "电池温度异常（" + String.format(java.util.Locale.US, "%.1f", battery.tempC) + "°C），已锁定并恢复原厂管理");
   if (battery == null && !pausedActive) {
    // 刚启动尚未收到任何广播，属于等待状态，不视为严重故障
    fault = Fault.NONE;
    errorDetail = "";
    setState(State.ERROR_RECOVERING, "等待电池读数", now);
    return;
   }
   boolean releasePending = false;
   if (pausedActive && !releaseBackend(now)) {
    releasePending = true;
   }
   lockSafety(Fault.SENSOR, reason, releasePending, now);
   return;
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
    backendKnown = false;
    lockSafety(Fault.STATE_MISMATCH, "暂停租约状态不一致（可能已被安全机制恢复），已锁定并交回原厂管理", false, now);
    return;
   } else {
    backendKnown = false;
    boolean releasePending = !releaseBackend(now);
    lockSafety(Fault.RELEASE, "暂停续约失败，已锁定并尝试恢复原厂管理", releasePending, now);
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
     lockSafety(Fault.RELEASE, "特权服务不可用，暂停状态未确认，已锁定并重试恢复原厂管理", true, now);
     return;
    }
    // 未持有暂停时的服务不可用属于正常无 Root/未启动降级，不触发严重故障锁定
    clearFault();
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
    // 残留暂停（可能来自上次进程/租约尚未过期）：先恢复原厂，再锁定或继续
    pausedActive = true;
    if (!releaseBackend(now)) {
     lockSafety(Fault.RELEASE, "检测到残留暂停，恢复原厂充电失败，已锁定", true, now);
     return;
    }
   } else if (!q.paused && pausedActive) {
    pausedActive = false;
    lockSafety(Fault.STATE_MISMATCH, "检测到充电控制状态不一致，已锁定并交回原厂管理", false, now);
    return;
   }
  }

  // 外电不在线：正常事件，撤销本应用暂停但不触发严重故障锁定
  if (!battery.externalPower) {
   if (pausedActive && !releaseBackend(now)) {
    lockSafety(Fault.RELEASE, "外部供电中断，撤销暂停失败，已锁定", true, now);
    return;
   }
   clearFault();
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
    clearFault();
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
    clearFault();
    setState(State.PAUSED, "已暂停充电", now);
    return;
   }
   // 暂停失败：立即尝试撤销并回读，进入故障锁定（禁止自动反复重试 PAUSE）
   boolean mayPaused = r != null && r.authoritative && r.paused;
   pausedActive = mayPaused;
   boolean released = releaseBackend(now);
   if (!released && pausedActive) {
    lockSafety(Fault.RELEASE, "暂停充电失败且撤销结果未确认，已锁定并重试恢复原厂管理", true, now);
   } else {
    pausedActive = false;
    lockSafety(Fault.CONTROL, "暂停充电失败，已恢复原厂管理并锁定", false, now);
   }
   return;
  }

  // 决策为 ALLOW：释放任何本应用暂停请求
  if (pausedActive && !releaseBackend(now)) {
   lockSafety(Fault.RELEASE, "撤销暂停失败，已锁定并重试恢复原厂管理", true, now);
   return;
  }
  clearFault();
  setState(State.NORMAL_CHARGING, "正常充电", now);
 }

 private void lockSafety(Fault f, String reason, boolean releasePending, long now) {
  safetyLocked = true;
  lockedFault = f == null ? Fault.CONTROL : f;
  lockedReason = reason == null ? "安全故障已锁定" : reason;
  lockedReleasePending = releasePending;
  fault = lockedFault;
  errorDetail = lockedReason;
  store.setSafetyLocked(true);
  store.setLockedFault(lockedFault);
  store.setLockedReason(lockedReason);
  store.setLockedReleasePending(lockedReleasePending);
  updateLockedDetail(now);
 }

 private void setLockedReleasePending(boolean pending) {
  if (lockedReleasePending == pending) return;
  lockedReleasePending = pending;
  store.setLockedReleasePending(pending);
 }

 private void updateLockedDetail(long now) {
  String msg = lockedReason.isEmpty() ? "安全故障已锁定，已暂停智能充电控制" : lockedReason;
  if (lockedReleasePending) {
   msg = msg + "（恢复原厂充电尚未确认，正在重试）";
  }
  setState(State.FAULT_LOCKED, msg, now);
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
