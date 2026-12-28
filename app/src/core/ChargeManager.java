package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * P7.2 Android 侧充电管理胶水层：
 * - 拥有 ChargeController 与 PrivilegedChargeBackend；
 * - 所有后端 IO/状态机更新只在独立 HandlerThread 串行执行，不阻塞 UI/Binder 线程；
 * - 通过系统 ACTION_BATTERY_CHANGED 广播驱动策略评估，仅在暂停租约/低频核对/异常恢复时安排定时器，不做每秒轮询；
 * - 只读电池信息来自系统 BatteryManager/电池广播，未获得 root/特权服务时仍可完整展示只读状态。
 */
final class ChargeManager {
 interface Listener {
  void onLog(String msg);
 }

 private static final String PREFS = PrivilegedChargeBackend.PREFS;
 private static final String KEY_TOKEN = PrivilegedChargeBackend.KEY_TOKEN;
 private static final String KEY_ENABLED = PrivilegedChargeBackend.KEY_ENABLED;
 private static final String KEY_DECISION = PrivilegedChargeBackend.KEY_DECISION;
 private static final String KEY_SAFETY_LOCKED = "safety_locked";
 private static final String KEY_LOCKED_FAULT = "locked_fault";
 private static final String KEY_LOCKED_REASON = "locked_reason";
 private static final String KEY_LOCKED_RELEASE_PENDING = "locked_release_pending";

 private final Context app;
 private final SharedPreferences prefs;
 private final Listener listener;
 private final PrivilegedChargeBackend backend;
 private final ChargeController controller;
 private final HandlerThread thread;
 private final Handler h;
 private volatile String snapshot = "{}";
 private String lastLogKey = "";

 private static final class BatteryData {
  int level = -1;
  float tempC = Float.NaN;
  boolean plugged = false;
  int status = -1;
  double currentMA = Double.NaN;
  double voltageV = Double.NaN;

  ChargeController.Battery toControllerBattery() {
   return new ChargeController.Battery(level, tempC, plugged);
  }
 }

 private static final class PrefsStore implements ChargeController.Store {
  private final SharedPreferences prefs;

  PrefsStore(SharedPreferences prefs) {
   this.prefs = prefs;
  }

  @Override public boolean chargeEnabled() {
   try {
    return prefs.getBoolean(KEY_ENABLED, false);
   } catch (Throwable t) {
    return false;
   }
  }

  @Override public void setChargeEnabled(boolean enabled) {
   prefs.edit().putBoolean(KEY_ENABLED, enabled).commit();
  }

  @Override public ChargePolicy.Decision loadDecision() {
   try {
    String s = prefs.getString(KEY_DECISION, "");
    if ("PAUSE".equals(s)) return ChargePolicy.Decision.PAUSE;
    if ("ALLOW".equals(s)) return ChargePolicy.Decision.ALLOW;
   } catch (Throwable ignored) {}
   return null;
  }

  @Override public void saveDecision(ChargePolicy.Decision decision) {
   SharedPreferences.Editor e = prefs.edit();
   if (decision == null) e.remove(KEY_DECISION);
   else e.putString(KEY_DECISION, decision.name());
   e.commit();
  }

  @Override public boolean safetyLocked() {
   try { return prefs.getBoolean(KEY_SAFETY_LOCKED, false); } catch (Throwable t) { return false; }
  }

  @Override public void setSafetyLocked(boolean locked) {
   prefs.edit().putBoolean(KEY_SAFETY_LOCKED, locked).commit();
  }

  @Override public ChargeController.Fault lockedFault() {
   try {
    String s = prefs.getString(KEY_LOCKED_FAULT, "");
    if (s != null && !s.isEmpty()) return ChargeController.Fault.valueOf(s);
   } catch (Throwable ignored) {}
   return ChargeController.Fault.NONE;
  }

  @Override public void setLockedFault(ChargeController.Fault fault) {
   prefs.edit().putString(KEY_LOCKED_FAULT, fault == null ? ChargeController.Fault.NONE.name() : fault.name()).commit();
  }

  @Override public String lockedReason() {
   try { return prefs.getString(KEY_LOCKED_REASON, ""); } catch (Throwable t) { return ""; }
  }

  @Override public void setLockedReason(String reason) {
   prefs.edit().putString(KEY_LOCKED_REASON, reason == null ? "" : reason).commit();
  }

  @Override public boolean lockedReleasePending() {
   try { return prefs.getBoolean(KEY_LOCKED_RELEASE_PENDING, false); } catch (Throwable t) { return false; }
  }

  @Override public void setLockedReleasePending(boolean pending) {
   prefs.edit().putBoolean(KEY_LOCKED_RELEASE_PENDING, pending).commit();
  }
 }

 private final Runnable tickR = new Runnable() {
  @Override public void run() {
   try {
    controller.tick(SystemClock.elapsedRealtime());
    publish();
    schedule();
   } catch (Throwable t) {
    log("tick error " + t.getClass().getSimpleName());
   }
  }
 };

 ChargeManager(Context context, boolean initialCpeActive, Listener listener) {
  this.app = context.getApplicationContext();
  this.listener = listener;
  Context de = this.app.createDeviceProtectedStorageContext();
  this.prefs = de.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  ensureToken();
  this.backend = new PrivilegedChargeBackend(prefs);
  this.thread = new HandlerThread("p7-charge", android.os.Process.THREAD_PRIORITY_BACKGROUND);
  this.thread.start();
  this.h = new Handler(thread.getLooper());
  this.controller = new ChargeController(backend, new PrefsStore(prefs));
  long now = SystemClock.elapsedRealtime();
  try {
   this.controller.setCpeActive(initialCpeActive, now);
   BatteryData b = readBattery();
   this.controller.onBattery(b.toControllerBattery(), now);
  } catch (Throwable t) {
   log("init error " + t.getClass().getSimpleName());
  }
  publish();
  schedule();
 }

 private void ensureToken() {
  try {
   String t = prefs.getString(KEY_TOKEN, "");
   if (t != null && t.length() >= 16 && t.matches("[0-9a-fA-F]{16,64}")) return;
   byte[] rnd = new byte[16];
   new SecureRandom().nextBytes(rnd);
   StringBuilder sb = new StringBuilder(32);
   for (byte b : rnd) sb.append(String.format("%02x", b & 0xff));
   prefs.edit().putString(KEY_TOKEN, sb.toString()).commit();
  } catch (Throwable t) {
   log("token unavailable " + t.getClass().getSimpleName());
  }
 }

 private void log(String msg) {
  if (listener != null) {
   try { listener.onLog(msg); } catch (Throwable ignored) {}
  }
 }

 // ---------- 对外调度（可在任意线程调用） ----------

 void refreshBattery() {
  post(new Runnable() {
   @Override public void run() {
    try {
     BatteryData b = readBattery();
     controller.onBattery(b.toControllerBattery(), SystemClock.elapsedRealtime());
     publish();
     schedule();
    } catch (Throwable t) {
     log("battery error " + t.getClass().getSimpleName());
    }
   }
  });
 }

 void setServiceAlive(final boolean alive) {
  post(new Runnable() {
   @Override public void run() {
    try {
     controller.setServiceAlive(alive, SystemClock.elapsedRealtime());
     publish();
     schedule();
    } catch (Throwable t) {
     log("service error " + t.getClass().getSimpleName());
    }
   }
  });
 }

 boolean setCpeActiveAndWait(final boolean active, long timeoutMs) {
  return postAndWait(new Runnable() {
   @Override public void run() {
    try {
     controller.setCpeActive(active, SystemClock.elapsedRealtime());
     publish();
     schedule();
    } catch (Throwable t) {
     log("cpe error " + t.getClass().getSimpleName());
    }
   }
  }, timeoutMs);
 }

 boolean setEnabledAndWait(final boolean enabled, long timeoutMs) {
  return postAndWait(new Runnable() {
   @Override public void run() {
    try {
     controller.setEnabled(enabled, SystemClock.elapsedRealtime());
     publish();
     schedule();
    } catch (Throwable t) {
     log("enabled error " + t.getClass().getSimpleName());
    }
   }
  }, timeoutMs);
 }

 ChargeController.ResetResult resetSafetyLockAndWait(long timeoutMs) {
  final ChargeController.ResetResult[] box = new ChargeController.ResetResult[]{
   new ChargeController.ResetResult(false, "TIMEOUT", "复位操作超时，请稍后重试")
  };
  postAndWait(new Runnable() {
   @Override public void run() {
    try {
     BatteryData b = readBattery();
     controller.onBattery(b.toControllerBattery(), SystemClock.elapsedRealtime());
     box[0] = controller.resetSafetyLock(SystemClock.elapsedRealtime());
     publish();
     schedule();
    } catch (Throwable t) {
     log("reset lock error " + t.getClass().getSimpleName());
     box[0] = new ChargeController.ResetResult(false, "RESET_ERROR", "复位失败：" + t.getClass().getSimpleName());
    }
   }
  }, timeoutMs);
  return box[0];
 }

 private boolean postAndWait(Runnable r, long timeoutMs) {
  try {
   if (Looper.myLooper() == thread.getLooper()) {
    r.run();
    return true;
   }
   CountDownLatch latch = new CountDownLatch(1);
   final Runnable wrapped = r;
   final CountDownLatch l = latch;
   h.post(new Runnable() {
    @Override public void run() {
     try { wrapped.run(); } finally { l.countDown(); }
    }
   });
   return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
  } catch (Throwable t) {
   log("wait error " + t.getClass().getSimpleName());
   return false;
  }
 }

 JSONObject snapshotJson() {
  try {
   return new JSONObject(snapshot);
  } catch (Throwable t) {
   JSONObject o = new JSONObject();
   try {
    o.put("config", new JSONObject().put("enabled", false).put("pauseCapacity", ChargePolicy.PAUSE_CAPACITY).put("resumeCapacity", ChargePolicy.RESUME_CAPACITY));
    o.put("effective", new JSONObject().put("state", "FACTORY").put("label", ChargeController.label(ChargeController.State.FACTORY)).put("active", false));
   } catch (Throwable ignored) {}
   return o;
  }
 }

 private void post(Runnable r) {
  try {
   if (Looper.myLooper() == thread.getLooper()) r.run();
   else h.post(r);
  } catch (Throwable t) {
   log("post error " + t.getClass().getSimpleName());
  }
 }

 private void schedule() {
  try {
   h.removeCallbacks(tickR);
   long now = SystemClock.elapsedRealtime();
   long delay = controller.nextWakeMs(now);
   if (delay > 0L) h.postDelayed(tickR, delay);
  } catch (Throwable t) {
   log("schedule error " + t.getClass().getSimpleName());
  }
 }

 private BatteryData readBattery() {
  BatteryData d = new BatteryData();
  try {
   Intent b = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
   if (b != null) {
    d.level = b.getIntExtra("level", -1);
    int t = b.getIntExtra("temperature", Integer.MIN_VALUE);
    d.tempC = t == Integer.MIN_VALUE ? Float.NaN : t / 10.0f;
    d.plugged = b.getIntExtra("plugged", 0) != 0;
    d.status = b.getIntExtra("status", -1);
    int mv = b.getIntExtra("voltage", -1);
    if (mv > 0) d.voltageV = mv / 1000.0;
   }
  } catch (Throwable ignored) {}
  try {
   // 优先读取已验证的电池 sysfs（只读）；普通应用无权限时回退系统 BatteryManager/广播
   Double sysfsCurrent = readSysfsNumber("/sys/class/power_supply/battery/current_now");
   if (sysfsCurrent != null) d.currentMA = sysfsCurrent / 1000.0;
   Double sysfsVoltage = readSysfsNumber("/sys/class/power_supply/battery/voltage_now");
   if (sysfsVoltage != null) d.voltageV = sysfsVoltage / 1000000.0;
  } catch (Throwable ignored) {}
  try {
   BatteryManager bm = (BatteryManager) app.getSystemService(Context.BATTERY_SERVICE);
   if (bm != null) {
    // android.os.BatteryManager.BATTERY_PROP_CURRENT_NOW = 2（µA；部分 SDK stub 未导出常量，使用固定值）
    if (Double.isNaN(d.currentMA)) {
     int ua = bm.getIntProperty(2);
     if (ua != Integer.MIN_VALUE) d.currentMA = ua / 1000.0;
    }
   }
  } catch (Throwable ignored) {}
  return d;
}

private static Double readSysfsNumber(String path) {
 try {
  java.io.FileInputStream in = new java.io.FileInputStream(path);
  try {
   byte[] buf = new byte[64];
   int n = in.read(buf);
   if (n <= 0) return null;
   String s = new String(buf, 0, n, java.nio.charset.StandardCharsets.US_ASCII).trim();
   return Double.valueOf(s);
  } finally {
   try { in.close(); } catch (Throwable ignored) {}
  }
 } catch (Throwable t) {
  return null;
 }
 }

 private static String chargingStatusLabel(int status) {
  switch (status) {
   case 2: return "充电中";
   case 3: return "放电中";
   case 4: return "未充电";
   case 5: return "已充满";
   default: return "未知";
  }
 }

 private void publish() {
  try {
   BatteryData b = readBattery();
   JSONObject root = new JSONObject();

   JSONObject cfg = new JSONObject();
   cfg.put("enabled", controller.enabled());
   cfg.put("pauseCapacity", ChargePolicy.PAUSE_CAPACITY);
   cfg.put("resumeCapacity", ChargePolicy.RESUME_CAPACITY);
   cfg.put("thresholdsFixed", true);
   root.put("config", cfg);

   JSONObject bat = new JSONObject();
   bat.put("level", b.level);
   bat.put("tempC", Double.isNaN(b.tempC) ? JSONObject.NULL : round(b.tempC, 1));
   bat.put("currentMA", Double.isNaN(b.currentMA) ? JSONObject.NULL : round(b.currentMA, 1));
   bat.put("voltageV", Double.isNaN(b.voltageV) ? JSONObject.NULL : round(b.voltageV, 3));
   bat.put("externalPower", b.plugged);
   bat.put("chargingStatus", b.status);
   bat.put("chargingStatusLabel", chargingStatusLabel(b.status));
   bat.put("source", "android");
   root.put("battery", bat);

   JSONObject eff = new JSONObject();
   ChargeController.State state = controller.state();
   eff.put("state", state == null ? "FACTORY" : state.name());
   eff.put("label", controller.stateLabel());
   eff.put("detail", controller.detail());
   eff.put("active", controller.pausedActive());
   eff.put("paused", controller.pausedActive());
   ChargePolicy.Decision dec = controller.decision();
   eff.put("decision", dec == null ? JSONObject.NULL : dec.name());
   eff.put("fault", controller.fault().name());
   eff.put("faultLabel", ChargeController.faultLabel(controller.fault()));
   eff.put("error", controller.errorDetail());
   eff.put("locked", controller.safetyLocked());
   eff.put("lockedFault", controller.lockedFault().name());
   eff.put("lockedFaultLabel", ChargeController.faultLabel(controller.lockedFault()));
   eff.put("lockedReason", controller.lockedReason());
   eff.put("releasePending", controller.lockedReleasePending());
   eff.put("canReset", controller.canResetSafetyLock());
   eff.put("cpeActive", controller.cpeActive());
   eff.put("serviceAlive", controller.serviceAlive());
   eff.put("backendKnown", controller.backendKnown());
   eff.put("backendSupported", controller.backendSupported());
   eff.put("backendAvailable", controller.backendAvailable());
   eff.put("backendDetail", controller.backendDetail());
   eff.put("leaseRemainingMs", controller.leaseRemainingMs(SystemClock.elapsedRealtime()));
   eff.put("lastChangeAt", controller.lastChangeAt());
   eff.put("enabled", controller.enabled());
   root.put("effective", eff);

   JSONObject perm = new JSONObject();
   String pState;
   String pLabel;
   if (!controller.backendKnown()) {
    pState = "unknown";
    pLabel = "尚未检查（仅在 CPE 模式按需连接特权服务）";
   } else if (controller.backendSupported() && controller.backendAvailable()) {
    pState = "available";
    pLabel = "已连接特权充电服务";
   } else if (!controller.backendSupported()) {
    pState = "unsupported";
    pLabel = "设备不兼容，已禁止底层充电控制";
   } else {
    pState = "unavailable";
    pLabel = "未获得控制权限（原厂充电管理）";
   }
   perm.put("status", pState);
   perm.put("label", pLabel);
   perm.put("detail", controller.backendDetail());
   root.put("permission", perm);

   snapshot = root.toString();
   String key = String.valueOf(state) + "|" + controller.detail() + "|" + controller.enabled() + "|"
    + (dec == null ? "-" : dec.name()) + "|" + controller.pausedActive() + "|" + controller.fault().name();
   if (!key.equals(lastLogKey)) {
    lastLogKey = key;
    log("charge state=" + (state == null ? "FACTORY" : state.name()) + " label=" + controller.stateLabel()
     + " enabled=" + controller.enabled() + " decision=" + (dec == null ? "-" : dec.name())
     + " paused=" + controller.pausedActive() + " detail=" + controller.detail());
   }
  } catch (Throwable t) {
   log("publish error " + t.getClass().getSimpleName());
  }
 }

 private static double round(double v, int digits) {
  double m = Math.pow(10, digits);
  return Math.round(v * m) / m;
 }
}
