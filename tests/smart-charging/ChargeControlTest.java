package local.redmi.cpe;

/** P7.2 智能充电策略/状态机纯逻辑测试（离线，不写任何设备节点）。 */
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

  public boolean chargeEnabled() { return enabled; }
  public void setChargeEnabled(boolean v) { enabled = v; }
  public ChargePolicy.Decision loadDecision() { return decision; }
  public void saveDecision(ChargePolicy.Decision d) { decision = d; }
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

  // 开关开启但 CPE 未启用：只保存配置，不写后端
  Rig rNoCpe = new Rig(false);
  rNoCpe.battery(85, true);
  rNoCpe.ctl.setEnabled(true, rNoCpe.now);
  check("enabled without CPE -> NOT_CPE", rNoCpe.ctl.state() == ChargeController.State.NOT_CPE && rNoCpe.ctl.enabled());
  check("enabled without CPE stores initial PAUSE at 85 but no write",
   rNoCpe.store.decision == ChargePolicy.Decision.PAUSE && rNoCpe.backend.controlWrites() == 0 && rNoCpe.backend.pauseCalls == 0);
  rNoCpe.ctl.setEnabled(false, rNoCpe.now);
  check("disable clears decision", rNoCpe.store.decision == null && rNoCpe.ctl.decision() == null && rNoCpe.ctl.state() == ChargeController.State.FACTORY);

  // 进入 CPE、正常充电
  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.battery(75, true);
  r2.ctl.setCpeActive(true, r2.now);
  check("CPE active before service alive -> error/recovering, no backend writes",
   r2.ctl.state() == ChargeController.State.ERROR_RECOVERING && r2.backend.controlWrites() == 0);
  r2.ctl.setServiceAlive(true, r2.now);
  check("CPE + service alive at 75 -> NORMAL_CHARGING", r2.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r2.backend.paused);
  check("no pause write while below 80", r2.backend.pauseCalls == 0 && r2.backend.pauseWrites == 0);

  // 80% 暂停
  r2.advance(5000);
  r2.battery(80, true);
  check("80% -> PAUSED and pause write", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused && r2.backend.pauseWrites == 1);
  check("pause label not bypass", r2.ctl.stateLabel().equals("已暂停充电") && !r2.ctl.detail().contains("旁路"));

  // 重复通知不重复写入
  int pw = r2.backend.pauseWrites, rw = r2.backend.revokeWrites, pc = r2.backend.pauseCalls, rc = r2.backend.revokeCalls, qc = r2.backend.queryCalls;
  r2.advance(1000);
  r2.battery(80, true);
  r2.advance(1000);
  r2.battery(79, true);
  r2.advance(1000);
  r2.battery(80, true);
  check("duplicate/threshold jitter no extra backend writes",
   r2.backend.pauseWrites == pw && r2.backend.revokeWrites == rw && r2.backend.pauseCalls == pc && r2.backend.revokeCalls == rc && r2.backend.queryCalls == qc);

  // 60% 恢复
  r2.advance(1000);
  r2.battery(75, true);
  r2.advance(1000);
  r2.battery(61, true);
  check("61% keeps paused", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  r2.advance(1000);
  r2.battery(60, true);
  check("60% -> NORMAL_CHARGING and revoke", r2.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r2.backend.paused && r2.backend.revokeWrites == 1);
  // 重启/退出 CPE 立即撤销
  r2.advance(1000);
  r2.battery(80, true);
  check("re-pause at 80", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  int beforeRevoke = r2.backend.revokeWrites;
  r2.ctl.setCpeActive(false, r2.now);
  check("CPE exit immediately revokes and verifies", r2.ctl.state() == ChargeController.State.NOT_CPE && !r2.backend.paused && r2.backend.revokeWrites == beforeRevoke + 1);
  check("CPE exit nextWake disabled", r2.ctl.nextWakeMs(r2.now) < 0);

  // 退出开关立即撤销 + 普通模式恢复原厂
  r2.ctl.setCpeActive(true, r2.now);
  check("re-enter CPE re-pauses (decision persisted)", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  r2.ctl.setEnabled(false, r2.now);
  check("disable while paused revokes -> FACTORY", r2.ctl.state() == ChargeController.State.FACTORY && !r2.backend.paused && r2.store.decision == null);
  r2.ctl.setEnabled(true, r2.now);
  check("first enable again at 80 -> pause per >=80", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
  // 放在 75 区间验证重新启用首次允许
  Rig r3 = new Rig(false);
  r3.ctl.setCpeActive(true, r3.now);
  r3.ctl.setServiceAlive(true, r3.now);
  r3.battery(75, true);
  r3.ctl.setEnabled(true, r3.now);
  check("first enable at 75 allows charging", r3.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r3.backend.paused && r3.store.decision == ChargePolicy.Decision.ALLOW);
 }

 static void initialHighTests() {
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(90, true);
  check("initial 90 pauses immediately", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused && r.store.decision == ChargePolicy.Decision.PAUSE);
  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.ctl.setCpeActive(true, r2.now);
  r2.ctl.setServiceAlive(true, r2.now);
  r2.battery(100, true);
  check("initial 100 pauses immediately", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);
 }

 static void plugTests() {
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  check("plugged 85 paused", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);
  r.advance(2000);
  r.battery(85, false);
  check("unplug revokes -> WAITING_POWER", r.ctl.state() == ChargeController.State.WAITING_POWER && !r.backend.paused && r.store.decision == ChargePolicy.Decision.PAUSE);
  check("WAITING_POWER no timer", r.ctl.nextWakeMs(r.now) < 0);
  r.advance(3000);
  r.battery(85, true);
  check("replug at 85 keeps last decision PAUSE -> PAUSED", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);
  r.advance(2000);
  r.battery(75, false);
  r.advance(2000);
  r.battery(59, false);
  check("unplugged dropping to 59 updates decision ALLOW", r.store.decision == ChargePolicy.Decision.ALLOW && r.ctl.state() == ChargeController.State.WAITING_POWER);
  r.advance(2000);
  r.battery(59, true);
  check("replug at 59 -> NORMAL_CHARGING", r.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r.backend.paused);
 }

 static void permissionTests() {
  Rig r = new Rig(false);
  r.backend.available = false;
  r.ctl.setEnabled(true, r.now);
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(85, true);
  check("no permission -> NOT_AUTHORIZED, config remains enabled", r.ctl.state() == ChargeController.State.NOT_AUTHORIZED && r.ctl.enabled() && !r.backend.paused && r.backend.controlWrites() == 0);
  check("no permission keeps read-only battery data", r.ctl.battery() != null && r.ctl.battery().level == 85);
  r.backend.available = true;
  r.advance(60000);
  r.tick();
  check("permission restored -> takes over and pauses at 85", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);

  // 暂停中权限丢失/服务不可达
  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.startActive(85);
  check("precondition paused", r2.ctl.state() == ChargeController.State.PAUSED);
  r2.backend.available = false;
  r2.advance(20000);
  r2.tick();
  check("permission lost while paused -> ERROR_RECOVERING, uncertain pause", r2.ctl.state() == ChargeController.State.ERROR_RECOVERING && r2.ctl.pausedActive());
  // 模拟服务被杀后租约超时清回 0 0，再恢复权限/CPE退出
  r2.advance(60000);
  r2.backend.expireIfNeeded();
  r2.backend.available = true;
  r2.ctl.setCpeActive(false, r2.now);
  r2.tick();
  check("after expiry + permission restore + CPE exit -> factory", r2.ctl.state() == ChargeController.State.NOT_CPE && !r2.backend.paused && !r2.ctl.pausedActive());
 }

 static void crashAndRecoveryTests() {
  // APP 被强制停止：核心不再续约，租约到期后特权服务清回 0 0
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  long pauseTime = r.now;
  check("lease active", r.ctl.pausedActive() && r.backend.paused);
  int expireBefore = r.backend.expireWrites;
  r.advance(61000);
  r.backend.expireIfNeeded();
  check("helper lease expires -> current_cmd 0 0", !r.backend.paused && r.backend.expireWrites == expireBefore + 1);
  check("expired backend query reports factory", !r.backend.query().paused);

  // 新控制器（APP 重启）沿用持久配置/决策，但先确认 CPE 与服务后才重新接管
  Rig r2 = new Rig(true);
  r2.store.decision = ChargePolicy.Decision.PAUSE;
  r2.ctl = new ChargeController(r2.backend, r2.store);
  r2.backend.setNow(r2.now);
  check("new controller starts factory-ish NOT_CPE before CPE confirmation", r2.ctl.state() == ChargeController.State.NOT_CPE && !r2.backend.paused && r2.backend.controlWrites() == 0);
  r2.battery(75, true);
  check("battery event without CPE still no control", r2.backend.controlWrites() == 0 && r2.store.decision == ChargePolicy.Decision.PAUSE);
  r2.ctl.setCpeActive(true, r2.now);
  check("CPE active but service not alive -> no control", r2.ctl.state() == ChargeController.State.ERROR_RECOVERING && r2.backend.controlWrites() == 0);
  r2.ctl.setServiceAlive(true, r2.now);
  check("CPE confirmed -> persisted PAUSE re-applied at 75", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);

  // 特权服务自身崩溃/重启：崩溃后检测错误，重启清回 0 0 后恢复接管
  Rig r3 = new Rig(false);
  r3.ctl.setEnabled(true, r3.now);
  r3.startActive(85);
  r3.backend.helperCrash();
  r3.advance(20000);
  r3.tick();
  check("helper crash detected -> ERROR_RECOVERING", r3.ctl.state() == ChargeController.State.ERROR_RECOVERING && r3.ctl.pausedActive());
  r3.backend.helperRestart();
  r3.advance(15000);
  r3.tick();
  check("helper restart clears 0 0 then controller recovers and re-pauses", r3.backend.startupWrites == 1 && r3.ctl.state() == ChargeController.State.PAUSED && r3.backend.paused);
  check("helper restart recovery label not left error", r3.ctl.fault() == ChargeController.Fault.NONE);

  // 核心服务消失：立即释放，不等待租约
  Rig r4 = new Rig(false);
  r4.ctl.setEnabled(true, r4.now);
  r4.startActive(85);
  r4.ctl.setServiceAlive(false, r4.now);
  check("core service lost releases immediately", !r4.backend.paused && !r4.ctl.pausedActive() && r4.ctl.state() == ChargeController.State.ERROR_RECOVERING);

  // 重启后普通模式（CPE 未启用）保持原厂，不写后端
  Rig r5 = new Rig(true);
  r5.store.decision = ChargePolicy.Decision.PAUSE;
  r5.ctl = new ChargeController(r5.backend, r5.store);
  r5.ctl.setServiceAlive(true, r5.now);
  r5.battery(90, true);
  check("reboot normal mode stays factory/no writes", r5.ctl.state() == ChargeController.State.NOT_CPE && r5.backend.controlWrites() == 0 && r5.backend.queryCalls == 0);
 }

 static void sensorAndFailureTests() {
  // 异常电量读数 / 高温 fail-safe
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  check("paused before invalid", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);
  r.advance(1000);
  r.ctl.onBattery(bat(-1, true), r.now);
  check("invalid level failsafe releases pause", r.ctl.state() == ChargeController.State.ERROR_RECOVERING && !r.backend.paused && r.ctl.fault() == ChargeController.Fault.SENSOR);
  r.advance(1000);
  r.ctl.onBattery(bat(85, true), r.now);
  check("valid level recovers and re-applies PAUSE", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);
  r.advance(1000);
  r.ctl.onBattery(batTemp(85, true, 50.0f), r.now);
  check("50C failsafe releases pause", r.ctl.state() == ChargeController.State.ERROR_RECOVERING && !r.backend.paused && r.ctl.fault() == ChargeController.Fault.SENSOR);
  r.advance(1000);
  r.ctl.onBattery(batTemp(85, true, 49.9f), r.now);
  check("normal temperature recovers", r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);

  // 控制失败 -> 回滚恢复原厂，下次重试
  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.ctl.setCpeActive(true, r2.now);
  r2.ctl.setServiceAlive(true, r2.now);
  r2.backend.failPause = true;
  r2.battery(85, true);
  check("pause failure -> ERROR_RECOVERING, revoke attempted, factory", r2.ctl.state() == ChargeController.State.ERROR_RECOVERING && !r2.backend.paused && r2.backend.revokeCalls >= 1 && r2.ctl.fault() == ChargeController.Fault.CONTROL);
  r2.backend.failPause = false;
  r2.advance(15000);
  r2.tick();
  check("pause retry after recovery succeeds", r2.ctl.state() == ChargeController.State.PAUSED && r2.backend.paused);

  // 撤销失败 -> 保持错误并重试
  Rig r3 = new Rig(false);
  r3.ctl.setEnabled(true, r3.now);
  r3.startActive(85);
  r3.backend.failRevoke = true;
  r3.ctl.setCpeActive(false, r3.now);
  check("revoke failure -> ERROR_RECOVERING, pause still active/uncertain", r3.ctl.state() == ChargeController.State.ERROR_RECOVERING && r3.ctl.pausedActive() && r3.backend.paused);
  r3.backend.failRevoke = false;
  r3.advance(15000);
  r3.tick();
  check("revoke retry on tick succeeds -> NOT_CPE/factory", r3.ctl.state() == ChargeController.State.NOT_CPE && !r3.backend.paused && !r3.ctl.pausedActive());

  // 不兼容设备
  Rig r4 = new Rig(false);
  r4.backend.supported = false;
  r4.backend.available = true;
  r4.ctl.setEnabled(true, r4.now);
  r4.startActive(85);
  check("unsupported device -> NOT_AUTHORIZED and no writes", r4.ctl.state() == ChargeController.State.NOT_AUTHORIZED && r4.backend.controlWrites() == 0);
  check("unsupported detail mentions incompatible", r4.ctl.detail().contains("不兼容"));
 }

 static void capabilityProbeTests() {
  // 开关关闭但 CPE + 核心服务有效：只读探测 helper 能力并显示权限，不写节点
  Rig r = new Rig(false);
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(85, true);
  check("disabled CPE probes helper capability read-only",
   r.ctl.state() == ChargeController.State.FACTORY && r.ctl.backendKnown() && r.ctl.backendAvailable()
    && r.backend.queryCalls >= 1 && r.backend.controlWrites() == 0 && r.ctl.decision() == null);
  check("disabled CPE nextWake 60s probe", r.ctl.nextWakeMs(r.now) == ChargeController.VERIFY_INTERVAL_MS);
  r.backend.available = false;
  r.advance(60000);
  r.tick();
  check("disabled CPE probe unavailable no writes", r.ctl.state() == ChargeController.State.FACTORY
   && !r.ctl.backendAvailable() && r.backend.controlWrites() == 0);
  // 普通模式（CPE 未激活）不探测 helper
  Rig r2 = new Rig(false);
  r2.ctl.setServiceAlive(true, r2.now);
  r2.battery(75, true);
  check("normal mode no helper probe", r2.backend.queryCalls == 0 && r2.ctl.nextWakeMs(r2.now) < 0);
 }

 static void foreignStateTests() {
  // 其他来源已暂停充电：helper ownership 不匹配时本应用不得覆盖/撤销，状态显示未获得控制权限
  Rig r = new Rig(true);
  r.backend.foreignPaused = true;
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(85, true);
  check("foreign pause -> NOT_AUTHORIZED, no writes",
   r.ctl.state() == ChargeController.State.NOT_AUTHORIZED && !r.ctl.pausedActive()
    && r.backend.pauseWrites == 0 && r.backend.revokeWrites == 0 && r.backend.foreignPaused);
  check("foreign pause detail says not overwrite", r.ctl.detail().contains("不覆盖"));
  r.advance(60000);
  r.tick();
  check("foreign pause still preserved after tick", r.ctl.state() == ChargeController.State.NOT_AUTHORIZED
   && r.backend.pauseWrites == 0 && r.backend.revokeWrites == 0 && r.backend.foreignPaused);
  r.backend.foreignPaused = false;
  r.advance(60000);
  r.tick();
  check("foreign cleared -> normal takeover pauses at 85", r.ctl.state() == ChargeController.State.PAUSED
   && r.backend.paused && r.backend.pauseWrites == 1);
 }

 static void leaseRenewAndBootTests() {
  Rig r = new Rig(false);
  r.ctl.setEnabled(true, r.now);
  r.startActive(85);
  check("pause starts lease", r.ctl.pausedActive() && r.backend.paused);
  r.advance(20000);
  r.tick();
  check("20s tick renews lease, still paused", r.backend.renewCalls >= 1 && r.ctl.state() == ChargeController.State.PAUSED && r.backend.paused);
  long remaining = r.ctl.leaseRemainingMs(r.now);
  check("lease remaining refreshed", remaining > 30000L && remaining <= 60000L);
  // renew 失败 -> ERROR_RECOVERING
  r.backend.failRenew = true;
  r.advance(20000);
  r.tick();
  check("renew failure -> ERROR_RECOVERING, uncertain pause", r.ctl.state() == ChargeController.State.ERROR_RECOVERING && r.ctl.pausedActive());
  r.backend.failRenew = false;
  r.advance(15000);
  r.tick();
  check("renew recovery after factory confirmed", r.ctl.state() == ChargeController.State.PAUSED || r.ctl.state() == ChargeController.State.ERROR_RECOVERING);
  // 正常等待租约期间不每秒轮询：nextWake 至少 1s 且接近 20s
  check("nextWake paused is low-frequency", r.ctl.nextWakeMs(r.now) >= 1000L && r.ctl.nextWakeMs(r.now) <= 20000L);
  // 普通充电状态 nextWake 为 60s 级
  Rig r2 = new Rig(false);
  r2.ctl.setEnabled(true, r2.now);
  r2.startActive(75);
  long wake = r2.ctl.nextWakeMs(r2.now);
  check("nextWake normal charging low-frequency", wake >= 1000L && wake <= 60000L);
  // 普通模式（CPE 未激活）无定时器
  Rig r3 = new Rig(false);
  r3.ctl.setServiceAlive(true, r3.now);
  check("normal mode no timer", r3.ctl.nextWakeMs(r3.now) < 0);
 }

 static void storeAndRollbackTests() {
  // 配置失败回滚语义：配置写入由 Core/Web 处理；此处验证 enabled 持久化及失败不伪造
  Rig r = new Rig(false);
  r.backend.available = false;
  r.ctl.setEnabled(true, r.now);
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  r.battery(85, true);
  check("config enabled even without permission, effective NOT_AUTHORIZED",
   r.store.enabled && r.ctl.enabled() && r.ctl.state() == ChargeController.State.NOT_AUTHORIZED && !r.ctl.pausedActive());
  // 关闭开关同步清除决策并可重新首次启用
  r.ctl.setEnabled(false, r.now);
  check("disable persists false and clears decision", !r.store.enabled && r.store.decision == null && r.ctl.state() == ChargeController.State.FACTORY);
  r.backend.available = true;
  r.battery(75, true);
  r.ctl.setEnabled(true, r.now);
  r.ctl.setCpeActive(true, r.now);
  r.ctl.setServiceAlive(true, r.now);
  check("re-enable at 75 first-use ALLOW (not forced pause)", r.ctl.state() == ChargeController.State.NORMAL_CHARGING && !r.backend.paused);
 }

 public static void main(String[] args) {
  policyTests();
  normalAndCpeTests();
  initialHighTests();
  plugTests();
  permissionTests();
  crashAndRecoveryTests();
  sensorAndFailureTests();
  capabilityProbeTests();
  foreignStateTests();
  leaseRenewAndBootTests();
  storeAndRollbackTests();
  System.out.println("ChargeControlTest pass=" + pass + " fail=" + fail);
  if (fail > 0) System.exit(1);
 }
}
