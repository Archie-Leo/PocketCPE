package io.github.archieleo.pocketcpe;

/** P7.2/P8.3.1 智能充电策略与安全故障锁存状态机纯逻辑测试（离线，不写任何设备节点）。 */
public class ChargeControlTest {
 static int pass = 0, fail = 0;

 static void check(String name, boolean cond) {
  if (cond) {
   pass++;
   System.out.println("PASS " + name);
  } else {
   fail++;
   System.out.println("FAIL " + name);
  }
 }

 static final class MemStore implements ChargeController.Store {
  boolean enabled;
  ChargePolicy.Decision decision;
  boolean locked;
  ChargeController.Fault lockedFault = ChargeController.Fault.NONE;
  String lockedReason = "";
  boolean releasePending;

  public boolean chargeEnabled() { return enabled; }
  public void setChargeEnabled(boolean v) { enabled = v; }
  public ChargePolicy.Decision loadDecision() { return decision; }
  public void saveDecision(ChargePolicy.Decision d) { decision = d; }
  public boolean safetyLocked() { return locked; }
  public void setSafetyLocked(boolean v) { locked = v; }
  public ChargeController.Fault lockedFault() { return lockedFault; }
  public void setLockedFault(ChargeController.Fault f) { lockedFault = f == null ? ChargeController.Fault.NONE : f; }
  public String lockedReason() { return lockedReason; }
  public void setLockedReason(String r) { lockedReason = r == null ? "" : r; }
  public boolean lockedReleasePending() { return releasePending; }
  public void setLockedReleasePending(boolean p) { releasePending = p; }
 }

 static ChargeController.Battery bat(int level, boolean plug) {
  return new ChargeController.Battery(level, 31.0f, plug);
 }

 static ChargeController.Battery batTemp(int level, boolean plug, float temp) {
  return new ChargeController.Battery(level, temp, plug);
 }

 static final class Rig {
  long now = 1_000_000L;
  MemStore store = new MemStore();
  MockChargeBackend backend = new MockChargeBackend();
  ChargeController ctl;

  Rig(boolean storeEnabled) {
   store.enabled = storeEnabled;
   backend.setNow(now);
   ctl = new ChargeController(backend, store);
  }

  void advance(long ms) {
   now += ms;
   backend.setNow(now);
  }

  void battery(int level, boolean plug) {
   ctl.onBattery(bat(level, plug), now);
  }

  void startActive(int level) {
   ctl.setCpeActive(true, now);
   ctl.setServiceAlive(true, now);
   battery(level, true);
  }

  void tick() {
   backend.setNow(now);
   ctl.tick(now);
  }
 }

 static void policyTests() {
  ChargePolicy.Evaluation e;
  e = ChargePolicy.evaluate(null, 55);
  check("policy initial 55 ALLOW", e.valid && e.changed && e.decision == ChargePolicy.Decision.ALLOW && e.reason == ChargePolicy.Reason.INITIAL_ALLOW);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.ALLOW, 60);
  check("policy 55->60 hold ALLOW", e.decision == ChargePolicy.Decision.ALLOW && !e.changed && e.reason == ChargePolicy.Reason.HOLD_ALLOW);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.ALLOW, 75);
  check("policy 60->75 hold ALLOW", e.decision == ChargePolicy.Decision.ALLOW && !e.changed);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.ALLOW, 80);
  check("policy 75->80 PAUSE", e.decision == ChargePolicy.Decision.PAUSE && e.changed && e.reason == ChargePolicy.Reason.REACHED_PAUSE);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.PAUSE, 79);
  check("policy 80->79 hold PAUSE", e.decision == ChargePolicy.Decision.PAUSE && !e.changed);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.PAUSE, 75);
  check("policy 79->75 hold PAUSE", e.decision == ChargePolicy.Decision.PAUSE && !e.changed);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.PAUSE, 61);
  check("policy 75->61 hold PAUSE", e.decision == ChargePolicy.Decision.PAUSE && !e.changed && e.reason == ChargePolicy.Reason.HOLD_PAUSE);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.PAUSE, 60);
  check("policy 61->60 ALLOW", e.decision == ChargePolicy.Decision.ALLOW && e.changed && e.reason == ChargePolicy.Reason.DROPPED_TO_RESUME);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.ALLOW, 55);
  check("policy 60->55 hold ALLOW", e.decision == ChargePolicy.Decision.ALLOW && !e.changed);
  e = ChargePolicy.evaluate(null, 90);
  check("policy initial 90 PAUSE", e.valid && e.changed && e.decision == ChargePolicy.Decision.PAUSE && e.reason == ChargePolicy.Reason.INITIAL_PAUSE);
  e = ChargePolicy.evaluate(null, 100);
  check("policy initial 100 PAUSE", e.decision == ChargePolicy.Decision.PAUSE && e.changed);
  e = ChargePolicy.evaluate(null, 80);
  check("policy initial 80 PAUSE", e.decision == ChargePolicy.Decision.PAUSE && e.changed);
  e = ChargePolicy.evaluate(null, 79);
  check("policy initial 79 ALLOW", e.decision == ChargePolicy.Decision.ALLOW && e.changed);
  e = ChargePolicy.evaluate(null, 60);
  check("policy initial 60 ALLOW", e.decision == ChargePolicy.Decision.ALLOW);
  e = ChargePolicy.evaluate(null, 75);
  check("policy initial 75 ALLOW", e.decision == ChargePolicy.Decision.ALLOW);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.PAUSE, -1);
  check("policy invalid -1 rejected", !e.valid && e.decision == ChargePolicy.Decision.PAUSE && !e.changed);
  e = ChargePolicy.evaluate(ChargePolicy.Decision.ALLOW, 101);
  check("policy invalid 101 rejected", !e.valid && e.decision == ChargePolicy.Decision.ALLOW && !e.changed);
 }

 static void normalAndCpeTests() {
  Rig r = new Rig(false);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(85, true);
  check("normal mode factory state", r.ctl.state() == ChargeController.State.FACTORY);
  check("normal mode never touches backend", r.backend.queryCalls == 0 && r.backend.controlWrites() == 0);
  check("normal mode no policy decision", r.ctl.decision() == null);
  check("normal mode not safety locked", !r.ctl.safetyLocked());

  Rig rNoCpe = new Rig(false);
  rNoCpe.battery(85, true);
  rNoCpe.ctl.setEnabled(true, rNoCpe.now);
  check("enabled without CPE -> NOT_CPE", rNoCpe.ctl.state() == ChargeController.State.NOT_CPE && rNoCpe.ctl.enabled());
  check("enabled without CPE stores initial PAUSE at 85 but no write",
   rNoCpe.store.decision == ChargePolicy.Decision.PAUSE && rNoCpe.backend.controlWrites() == 0 && rNoCpe.backend.pauseCalls == 0);
  rNoCpe.ctl.setEnabled(false, rNoCpe.now);
  check("disable clears decision and no lock", rNoCpe.store.decision == null && rNoCpe.ctl.decision() == null && !rNoCpe.ctl.safetyLocked());

  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.battery(75, true);
  r2.ctl.setCpeActive(true, r2.now);
  check("CPE active before service alive -> no backend writes, not locked",
   r2.ctl.state() == ChargeController.State.ERROR_RECOVERING && r2.backend.controlWrites() == 0 && !r2.ctl.safetyLocked());
  r2.ctl.setServiceAlive(true, r2.now);
  check("CPE + service alive at 75 -> NORMAL_CHARGING", r2.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r2.backend.paused);

  r2.advance(5000);
  r2.battery(80, true);
  check("80% -> PAUSED and pause write", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused && r2.backend.pauseWrites == 1);

  int pw = r2.backend.pauseWrites, rw = r2.backend.revokeWrites, pc = r2.backend.pauseCalls, rc = r2.backend.revokeCalls, qc = r2.backend.queryCalls;
  r2.advance(1000);
  r2.battery(80, true);
  r2.advance(1000);
  r2.battery(79, true);
  r2.advance(1000);
  r2.battery(80, true);
  check("duplicate/threshold jitter no extra backend writes",
   r2.backend.pauseWrites == pw && r2.backend.revokeWrites == rw && r2.backend.pauseCalls == pc && r2.backend.revokeCalls == rc && r2.backend.queryCalls == qc);

  r2.advance(1000);
  r2.battery(61, true);
  check("61% keeps paused", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  r2.advance(1000);
  r2.battery(60, true);
  check("60% -> NORMAL_CHARGING and revoke", r2.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r2.backend.paused && r2.backend.revokeWrites == 1);

  r2.advance(1000);
  r2.battery(80, true);
  int beforeRevoke = r2.backend.revokeWrites;
  r2.ctl.setCpeActive(false, r2.now);
  check("CPE exit revokes without safety lock", r2.ctl.state() == ChargeController.State.NOT_CPE && !r2.backend.paused && !r2.ctl.safetyLocked() && r2.backend.revokeWrites == beforeRevoke + 1);
  r2.ctl.setCpeActive(true, r2.now);
  check("re-enter CPE re-pauses (normal exit did not lock)", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  r2.ctl.setEnabled(false, r2.now);
  check("disable while paused revokes -> FACTORY (no lock)", r2.ctl.state() == ChargeController.State.FACTORY && !r2.backend.paused && !r2.ctl.safetyLocked());
 }

 static void plugAndPermissionTests() {
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  r.advance(2000);
  r.battery(85, false);
  check("unplug revokes -> WAITING_POWER (no lock)", r.ctl.state() == ChargeController.State.WAITING_POWER && !r.backend.paused && !r.ctl.safetyLocked());
  r.advance(3000);
  r.battery(85, true);
  check("replug at 85 keeps PAUSE", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);

  // No root / helper unavailable when NOT paused -> safe degradation, NOT safety locked
  Rig rNoRoot = new Rig(false);
  rNoRoot.backend.available = false;
  rNoRoot.ctl.setEnabled(true, rNoRoot.now);
  rNoRoot.ctl.setCpeActive(true, rNoRoot.now);
  rNoRoot.ctl.setServiceAlive(true, rNoRoot.now);
  rNoRoot.battery(85, true);
  check("no permission -> NOT_AUTHORIZED (no lock)", rNoRoot.ctl.state() == ChargeController.State.NOT_AUTHORIZED && !rNoRoot.ctl.safetyLocked() && rNoRoot.backend.controlWrites() == 0);

  // Foreign pause -> preserved, NOT overwritten, NOT locked
  Rig rForeign = new Rig(false);
  rForeign.backend.foreignPaused = true;
  rForeign.ctl.setEnabled(true, rForeign.now);
  rForeign.startActive(85);
  check("foreign pause -> NOT_AUTHORIZED, preserved, no lock", rForeign.ctl.state() == ChargeController.State.NOT_AUTHORIZED && rForeign.backend.foreignPaused && !rForeign.ctl.safetyLocked() && rForeign.backend.controlWrites() == 0);
 }

 static void safetyLockoutTests() {
  // 1) Over-temp (50°C) triggers FAULT_LOCKED and does NOT auto-reclaim when temp cools down
  Rig rTemp = new Rig(false);
  rTemp.ctl.setEnabled(true, rTemp.now);
  rTemp.startActive(85);
  check("precondition over-temp paused", rTemp.ctl.state() == ChargeController.State.PAUSED && rTemp.backend.paused);
  rTemp.advance(1000);
  rTemp.ctl.onBattery(batTemp(85, true, 50.0f), rTemp.now);
  check("50C releases pause and enters FAULT_LOCKED",
   rTemp.ctl.state() == ChargeController.State.FAULT_LOCKED && !rTemp.backend.paused && rTemp.ctl.safetyLocked() && rTemp.store.locked && rTemp.ctl.lockedFault() == ChargeController.Fault.SENSOR && !rTemp.ctl.lockedReleasePending());

  // Manual reset refused while temp still 50°C
  ChargeController.ResetResult badReset = rTemp.ctl.resetSafetyLock(rTemp.now);
  check("reset refused while temp unsafe", !badReset.ok && "SENSOR_UNSAFE".equals(badReset.error) && rTemp.ctl.safetyLocked());

  // Temp drops back to 30°C + multiple ticks: MUST stay FAULT_LOCKED and NOT pause
  int pwBefore = rTemp.backend.pauseWrites;
  rTemp.advance(60000);
  rTemp.ctl.onBattery(batTemp(85, true, 30.0f), rTemp.now);
  rTemp.tick();
  rTemp.ctl.setEnabled(false, rTemp.now);
  rTemp.ctl.setEnabled(true, rTemp.now);
  check("temp cool down + tick + toggle off/on stays FAULT_LOCKED without re-pausing",
   rTemp.ctl.state() == ChargeController.State.FAULT_LOCKED && rTemp.ctl.safetyLocked() && !rTemp.backend.paused && rTemp.backend.pauseWrites == pwBefore);

  // Simulated APP / :core / reboot restart: new controller loads persisted lock from MemStore
  ChargeController restarted = new ChargeController(rTemp.backend, rTemp.store);
  restarted.setCpeActive(true, rTemp.now + 1000);
  restarted.setServiceAlive(true, rTemp.now + 1000);
  restarted.onBattery(batTemp(85, true, 30.0f), rTemp.now + 1000);
  check("restart preserves FAULT_LOCKED and never re-pauses",
   restarted.state() == ChargeController.State.FAULT_LOCKED && restarted.safetyLocked() && !rTemp.backend.paused && rTemp.backend.pauseWrites == pwBefore);

  // Manual reset succeeds after temp safe & factory confirmed
  ChargeController.ResetResult goodReset = restarted.resetSafetyLock(rTemp.now + 2000);
  check("manual reset unlocks when safe and confirmed",
   goodReset.ok && !restarted.safetyLocked() && !rTemp.store.locked && restarted.state() == ChargeController.State.PAUSED && rTemp.backend.paused);

  // 2) Invalid battery level triggers FAULT_LOCKED
  Rig rInv = new Rig(false);
  rInv.ctl.setEnabled(true, rInv.now);
  rInv.startActive(85);
  rInv.advance(1000);
  rInv.ctl.onBattery(bat(-1, true), rInv.now);
  check("invalid level releases pause and locks",
   rInv.ctl.state() == ChargeController.State.FAULT_LOCKED && !rInv.backend.paused && rInv.ctl.lockedFault() == ChargeController.Fault.SENSOR);
  rInv.advance(15000);
  rInv.battery(85, true);
  check("valid level after invalid stays locked", rInv.ctl.state() == ChargeController.State.FAULT_LOCKED && !rInv.backend.paused);

  // 3) Revoke failure triggers FAULT_LOCKED with releasePending=true, refuses reset until confirmed
  Rig rRev = new Rig(false);
  rRev.ctl.setEnabled(true, rRev.now);
  rRev.startActive(85);
  rRev.backend.failRevoke = true;
  rRev.ctl.setCpeActive(false, rRev.now);
  check("revoke failure enters FAULT_LOCKED with releasePending",
   rRev.ctl.state() == ChargeController.State.FAULT_LOCKED && rRev.ctl.lockedReleasePending() && rRev.store.releasePending && rRev.ctl.pausedActive());
  ChargeController.ResetResult blockedReset = rRev.ctl.resetSafetyLock(rRev.now);
  check("reset refused while releasePending unconfirmed", !blockedReset.ok && "RELEASE_NOT_CONFIRMED".equals(blockedReset.error) && rRev.ctl.safetyLocked());

  // Backend recovers revoke: tick confirms 0 0, clears releasePending, MUST remain FAULT_LOCKED
  rRev.backend.failRevoke = false;
  rRev.advance(15000);
  rRev.tick();
  check("after revoke confirmed, releasePending cleared but stays FAULT_LOCKED",
   !rRev.ctl.lockedReleasePending() && !rRev.store.releasePending && !rRev.backend.paused && rRev.ctl.state() == ChargeController.State.FAULT_LOCKED);
  check("nextWake stops polling once locked and release confirmed", rRev.ctl.nextWakeMs(rRev.now) < 0);

  // 4) Pause failure triggers FAULT_LOCKED (does NOT auto-retry PAUSE)
  Rig rPf = new Rig(false);
  rPf.ctl.setEnabled(true, rPf.now);
  rPf.backend.failPause = true;
  rPf.startActive(85);
  int pauseAttempts = rPf.backend.pauseCalls;
  check("pause failure enters FAULT_LOCKED", rPf.ctl.state() == ChargeController.State.FAULT_LOCKED && rPf.ctl.lockedFault() == ChargeController.Fault.CONTROL && !rPf.backend.paused);
  rPf.advance(60000);
  rPf.tick();
  check("pause failure does not auto-retry PAUSE", rPf.backend.pauseCalls == pauseAttempts && rPf.ctl.state() == ChargeController.State.FAULT_LOCKED);

  // 5) Helper crash/restart or external guard restore while paused -> STATE_MISMATCH / RELEASE lock
  Rig rCrash = new Rig(false);
  rCrash.ctl.setEnabled(true, rCrash.now);
  rCrash.startActive(85);
  rCrash.backend.helperCrash();
  rCrash.advance(20000);
  rCrash.tick();
  check("helper crash while paused enters FAULT_LOCKED releasePending",
   rCrash.ctl.state() == ChargeController.State.FAULT_LOCKED && rCrash.ctl.lockedReleasePending());
  rCrash.backend.helperRestart();
  rCrash.advance(15000);
  rCrash.tick();
  check("helper restart clears 0 0, controller stays FAULT_LOCKED and does NOT auto-re-pause",
   rCrash.backend.startupWrites == 1 && !rCrash.backend.paused && rCrash.ctl.state() == ChargeController.State.FAULT_LOCKED && !rCrash.ctl.lockedReleasePending());

  // 6) Renew sees external restore (0 0) -> STATE_MISMATCH locks and does NOT auto-reclaim
  Rig rExt = new Rig(false);
  rExt.ctl.setEnabled(true, rExt.now);
  rExt.startActive(85);
  rExt.backend.paused = false;
  rExt.backend.leaseDeadline = 0L;
  rExt.advance(20000);
  rExt.tick();
  check("external safety restore during renew -> STATE_MISMATCH FAULT_LOCKED",
   rExt.ctl.state() == ChargeController.State.FAULT_LOCKED && rExt.ctl.lockedFault() == ChargeController.Fault.STATE_MISMATCH && !rExt.backend.paused);
 }

 static void leaseTests() {
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  long rem0 = r.ctl.leaseRemainingMs(r.now);
  check("lease starts at 60s", rem0 == ChargeController.LEASE_TTL_MS);
  r.advance(20000);
  r.tick();
  check("20s tick renews lease, still paused", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused && r.ctl.leaseRemainingMs(r.now) == ChargeController.LEASE_TTL_MS);
  check("nextWake paused is low-frequency", r.ctl.nextWakeMs(r.now) == ChargeController.RENEW_INTERVAL_MS);
 }

 public static void main(String[] args) {
  policyTests();
  normalAndCpeTests();
  plugAndPermissionTests();
  safetyLockoutTests();
  leaseTests();
  System.out.println("ChargeControlTest pass=" + pass + " fail=" + fail);
  if (fail > 0) System.exit(1);
 }
}
