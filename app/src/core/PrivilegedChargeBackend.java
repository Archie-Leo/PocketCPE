package io.github.archieleo.pocketcpe;

import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * P7.2 特权充电服务客户端：仅通过本机回环 TCP 端口与独立 root 特权服务通信。
 * 只发送固定操作 QUERY/PAUSE/RENEW/RESUME 与预共享令牌；不传递任意路径或 Shell 命令。
 */
final class PrivilegedChargeBackend implements ChargeBackend {
 static final int PORT = 18765;
 static final String HOST = "127.0.0.1";
 static final String PREFS = "p7_charge";
 static final String KEY_TOKEN = "token";
 static final String KEY_ENABLED = "enabled";
 static final String KEY_DECISION = "last_decision";

 private final SharedPreferences prefs;

 PrivilegedChargeBackend(SharedPreferences prefs) {
  this.prefs = prefs;
 }

 private String token() {
  try {
   String t = prefs.getString(KEY_TOKEN, "");
   if (t == null) return null;
   t = t.trim();
   return t.length() >= 16 ? t : null;
  } catch (Throwable t) {
   return null;
  }
 }

 private static final class Reply {
  final boolean ok;
  final Map<String, String> fields;

  Reply(boolean ok, Map<String, String> fields) {
   this.ok = ok;
   this.fields = fields;
  }

  String get(String k, String def) {
   String v = fields.get(k);
   return v == null ? def : v;
  }

  boolean flag(String k) {
   return "1".equals(get(k, "0"));
  }

  long number(String k, long def) {
   try {
    return Long.parseLong(get(k, String.valueOf(def)));
   } catch (Throwable t) {
    return def;
   }
  }
 }

 private Reply exchange(String op, long ttlMs) {
  String token = token();
  String line;
  if (token == null) return null;
  Socket s = null;
  try {
   s = new Socket();
   s.connect(new InetSocketAddress(HOST, PORT), 300);
   s.setSoTimeout(900);
   OutputStream out = s.getOutputStream();
   String req = "P7C1 " + op + " " + token + " " + ttlMs + "\n";
   out.write(req.getBytes(StandardCharsets.US_ASCII));
   out.flush();
   BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
   line = in.readLine();
  } catch (Throwable t) {
   return null;
  } finally {
   if (s != null) {
    try { s.close(); } catch (Throwable ignored) {}
   }
  }
  if (line == null) return null;
  line = line.trim();
  if (line.length() == 0 || line.length() > 1024) return null;
  String[] parts = line.split(" ");
  boolean ok;
  if ("OK".equals(parts[0])) ok = true;
  else if ("ERR".equals(parts[0])) ok = false;
  else return null;
  Map<String, String> fields = new HashMap<>();
  for (int i = 1; i < parts.length; i++) {
   int eq = parts[i].indexOf('=');
   if (eq <= 0) continue;
   fields.put(parts[i].substring(0, eq), parts[i].substring(eq + 1));
  }
  return new Reply(ok, fields);
 }

 @Override public Status query() {
  Reply r = exchange("QUERY", 0L);
  if (r == null) return Status.unavailable(true, "HELPER_UNAVAILABLE");
  String err = r.get("error", "");
  if ("none".equals(err)) err = "";
  boolean supported = r.get("supported", "1").equals("1");
  boolean available = r.ok && r.get("available", r.ok ? "1" : "0").equals("1");
  boolean paused = r.flag("paused");
  boolean owned = r.flag("owned");
  boolean foreign = r.flag("foreign") || (paused && !owned);
  long lease = r.number("leaseRemainingMs", 0L);
  return new Status(supported, available, paused, lease, err, foreign);
 }

 @Override public Result pause(long ttlMs) {
  Reply r = exchange("PAUSE", ttlMs);
  if (r == null) return Result.transportError("HELPER_UNAVAILABLE");
  String err = r.get("error", "");
  if (r.ok) {
   boolean paused = r.flag("paused");
   if (paused) return new Result(true, true, true, "");
   return new Result(false, false, true, "PAUSE_NOT_CONFIRMED");
  }
  if ("PAUSE_FAILED".equals(err) || "FOREIGN_STATE".equals(err)) {
   return new Result(false, r.flag("paused"), true, err);
  }
  return Result.transportError(err.length() == 0 ? "PAUSE_ERROR" : err);
 }

 @Override public Result renew(long ttlMs) {
  Reply r = exchange("RENEW", ttlMs);
  if (r == null) return Result.transportError("HELPER_UNAVAILABLE");
  String err = r.get("error", "");
  if (r.ok) {
   boolean paused = r.flag("paused");
   if (paused) return new Result(true, true, true, "");
   return new Result(false, false, true, "STATE_MISMATCH");
  }
  if ("LEASE_EXPIRED".equals(err) || "NO_LEASE".equals(err) || "STATE_MISMATCH".equals(err)) {
   return new Result(false, false, true, err);
  }
  if ("FOREIGN_STATE".equals(err)) {
   return new Result(false, r.flag("paused"), true, err);
  }
  return Result.transportError(err.length() == 0 ? "RENEW_ERROR" : err);
 }

 @Override public Result revoke() {
  Reply r = exchange("RESUME", 0L);
  if (r == null) return Result.transportError("HELPER_UNAVAILABLE");
  String err = r.get("error", "");
  if (r.ok) {
   if (r.flag("paused")) return new Result(false, true, true, "RESUME_NOT_CONFIRMED");
   return new Result(true, false, true, "");
  }
  if ("REVOKE_FAILED".equals(err) || "FOREIGN_STATE".equals(err)) {
   return new Result(false, r.flag("paused"), true, err);
  }
  return Result.transportError(err.length() == 0 ? "REVOKE_ERROR" : err);
 }
}
