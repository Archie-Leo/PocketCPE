package io.github.archieleo.pocketcpe.charge;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PocketCPE P7.3 独立特权充电服务（以 root 运行，例如由临时 ADB root 或可选 Magisk 模块启动）。
 *
 * 安全边界：
 * - 只监听本机回环 127.0.0.1:18765，只接受固定操作 QUERY/PAUSE/RENEW/RESUME；
 * - 与 APP 私有 SharedPreferences 中的预共享令牌做常量时间匹配；令牌只用于内存校验/哈希，不写日志；
 * - 只操作 P7.1 已验证的 /proc/mtk_battery_cmd/current_cmd，写入值仅 "0 0" / "0 1" 并回读校验；
 * - 不执行 Shell、不接受客户端路径、不访问其他充电/温控/安全计时/电源路径节点；
 * - 兼容性检查：内核含 4.19.127、SGM41513、current_cmd 可读；不兼容则不写入；
 * - 所有权标记：暂停时在固定私有状态文件写入本 token 的 SHA-256 所有权标记；启动、租约到期、退出时
 *   只有确认该暂停属于本服务时才写回 "0 0"；其他来源写入的 current_cmd=0 1 会被保留而不覆盖；
 * - 租约截止时间使用包含休眠时间的单调启动时钟（Android elapsedRealtime / /proc/uptime），不使用墙钟；
 * - 后台等待连接每 1 秒只做自身租约检查；连接读取超时 900ms，请求处理后会再次检查租约，避免线程阻塞拖延恢复。
 */
public final class PrivilegedChargeHelper {
 static final int PORT = 18765;
 static final String HOST = "127.0.0.1";
 static final String TOKEN_FILE = "/data/user_de/0/io.github.archieleo.pocketcpe/shared_prefs/p7_charge.xml";
 static final String CURRENT_CMD = "/proc/mtk_battery_cmd/current_cmd";
 static final String OS_RELEASE = "/proc/sys/kernel/osrelease";
 static final String CHARGER_NAME = "/sys/class/switching_charger/primary_chg/name";
 static final String I2C_CHARGER_NAME = "/sys/bus/i2c/devices/5-001a/name";
 static final String PREFERRED_STATE_DIR = "/data/adb/pocketcpe-charge";
 static final String FALLBACK_STATE_DIR = "/data/local/tmp/pocketcpe-charge";
 static final String LOG_FALLBACK = "/data/local/tmp/pocketcpe-charge-helper.log";
 static final String OWNER_PREFIX = "v1 ";
 static final long MIN_TTL_MS = 5000L;
 static final long MAX_TTL_MS = 300000L;
 static final Pattern TOKEN_PATTERN = Pattern.compile("<string name=\"token\">([0-9a-fA-F]{16,64})</string>");
 static final String MSG_FOREIGN = "检测到其他来源已暂停充电，保持现状，不覆盖";

 private final Object opLock = new Object();
 private File stateDir;
 private File ownerFile;
 private File logFile;
 private volatile boolean supported = false;
 private boolean leaseActive = false;
 private long leaseDeadline = 0L;
 private String leaseHash = null;

 public static void main(String[] args) {
  final PrivilegedChargeHelper helper = new PrivilegedChargeHelper();
  helper.init();
  Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
   @Override public void run() {
    helper.shutdown();
   }
  }));
  helper.serve();
 }

 private void init() {
  File preferred = new File(PREFERRED_STATE_DIR);
  File dir = preferred.isDirectory() ? preferred : new File(FALLBACK_STATE_DIR);
  try {
   if (!dir.exists()) dir.mkdirs();
  } catch (Throwable ignored) {}
  if (dir.isDirectory() && dir.canWrite()) {
   stateDir = dir;
   ownerFile = new File(dir, "owner");
   logFile = new File(dir, "helper.log");
  } else {
   stateDir = null;
   ownerFile = null;
   logFile = new File(LOG_FALLBACK);
  }
  log("START version=p7.3 uid=" + readUid() + " stateDir=" + (stateDir == null ? "none" : stateDir.getAbsolutePath()));
  try {
   supported = checkSupported();
  } catch (Throwable t) {
   supported = false;
   log("CHECK_ERROR " + t.getClass().getSimpleName());
  }
  log("COMPAT supported=" + supported + " os=" + safeRead(OS_RELEASE) + " charger=" + safeRead(CHARGER_NAME));
  if (supported) {
   synchronized (opLock) {
    String cmd = readCmd();
    String tokenHash = tokenHashOf(readToken());
    if ("0 1".equals(cmd)) {
     if (tokenHash != null && ownerMatches(tokenHash)) {
      // 仅恢复本服务之前创建且所有权标记匹配的暂停；其他来源的暂停保持不动
      boolean ok = writeCmdInternal("0 0");
      clearOwner();
      log("STARTUP_RESTORED_OWN_PAUSE ok=" + ok + " readback=" + readCmd());
     } else {
      log("STARTUP_PRESERVE_OTHER_CONTROL cmd=0_1 no_write");
     }
    } else if ("0 0".equals(cmd)) {
     clearOwner(); // 清理可能残留的本服务所有权标记；不写 current_cmd
    } else {
     log("STARTUP_UNKNOWN_STATE cmd=" + encodeCmd(cmd) + " no_write");
    }
    leaseActive = false;
    leaseDeadline = 0L;
    leaseHash = null;
   }
  }
 }

 private String readUid() {
  try {
   String status = readSmall(new File("/proc/self/status"), 8192);
   if (status != null) {
    String[] lines = status.split("\n");
    for (String line : lines) {
     if (line.startsWith("Uid:")) return line.trim();
    }
   }
  } catch (Throwable ignored) {}
  return "unknown";
 }

 private boolean checkSupported() {
  String os = safeRead(OS_RELEASE);
  if (os == null || !os.contains("4.19.127")) return false;
  String charger = safeRead(CHARGER_NAME);
  if (charger == null || charger.trim().toLowerCase().indexOf("sgm41513") < 0) {
   String alt = safeRead(I2C_CHARGER_NAME);
   if (alt == null || alt.trim().toLowerCase().indexOf("sgm41513") < 0) return false;
  }
  String cmd = readCmd();
  return "0 0".equals(cmd) || "0 1".equals(cmd);
 }

 /** 包含深度休眠时间的单调时钟（毫秒）：优先 Android elapsedRealtime，回退 /proc/uptime，再回退 nanoTime。 */
 private static long bootNowMs() {
  try {
   Class<?> sc = Class.forName("android.os.SystemClock");
   Object v = sc.getMethod("elapsedRealtime").invoke(null);
   if (v instanceof Long) return ((Long) v).longValue();
  } catch (Throwable ignored) {}
  try {
   String s = readSmallStatic(new File("/proc/uptime"), 128);
   if (s != null) {
    String[] parts = s.trim().split("\\s+");
    if (parts.length > 0) {
     double sec = Double.parseDouble(parts[0]);
     if (sec >= 0) return (long) (sec * 1000.0);
    }
   }
  } catch (Throwable ignored) {}
  return System.nanoTime() / 1000000L;
 }

 private String safeRead(String path) {
  try {
   return readSmall(new File(path), 512);
  } catch (Throwable t) {
   return null;
  }
 }

 private static String readSmallStatic(File f, int max) {
  FileInputStream in = null;
  try {
   if (!f.exists() || !f.isFile()) return null;
   in = new FileInputStream(f);
   byte[] buf = new byte[max];
   int n = in.read(buf);
   if (n <= 0) return "";
   return new String(buf, 0, n, StandardCharsets.UTF_8);
  } catch (Throwable t) {
   return null;
  } finally {
   if (in != null) {
    try { in.close(); } catch (Throwable ignored) {}
   }
  }
 }

 private String readSmall(File f, int max) {
  return readSmallStatic(f, max);
 }

 private static String normalizeCmd(String raw) {
  if (raw == null) return null;
  String s = raw.trim();
  if (s.length() == 0) return null;
  String[] p = s.split("\\s+");
  if (p.length >= 2) return p[0] + " " + p[1];
  return s;
 }

 private String readCmd() {
  return normalizeCmd(safeRead(CURRENT_CMD));
 }

 /** 唯一允许的充电节点写入入口：只写 current_cmd，且值只能是 "0 0" 或 "0 1"，写后回读校验。 */
 private boolean writeCmdInternal(String value) {
  if (!"0 0".equals(value) && !"0 1".equals(value)) return false;
  FileOutputStream out = null;
  try {
   out = new FileOutputStream(CURRENT_CMD, false);
   out.write((value + "\n").getBytes(StandardCharsets.US_ASCII));
   out.flush();
  } catch (Throwable t) {
   log("WRITE_ERROR value=" + value + " " + t.getClass().getSimpleName());
   return false;
  } finally {
   if (out != null) {
    try { out.close(); } catch (Throwable ignored) {}
   }
  }
  return value.equals(readCmd());
 }

 private String readToken() {
  try {
   String xml = readSmall(new File(TOKEN_FILE), 65536);
   if (xml == null) return null;
   Matcher m = TOKEN_PATTERN.matcher(xml);
   if (m.find()) return m.group(1);
  } catch (Throwable ignored) {}
  return null;
 }

 private static boolean tokenEquals(String a, String b) {
  if (a == null || b == null || a.length() != b.length()) return false;
  int diff = 0;
  for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
  return diff == 0;
 }

 private static String tokenHashOf(String token) {
  if (token == null || token.length() == 0) return null;
  try {
   MessageDigest md = MessageDigest.getInstance("SHA-256");
   byte[] d = md.digest(token.getBytes(StandardCharsets.UTF_8));
   StringBuilder sb = new StringBuilder(d.length * 2);
   for (byte b : d) sb.append(String.format("%02x", b & 0xff));
   return sb.toString();
  } catch (Throwable t) {
   return null;
  }
 }

 private boolean ownerMatches(String tokenHash) {
  if (tokenHash == null || ownerFile == null) return false;
  String s = readSmall(ownerFile, 256);
  if (s == null) return false;
  return s.trim().equals(OWNER_PREFIX + tokenHash + " active");
 }

 private boolean writeOwner(String tokenHash) {
  if (tokenHash == null || ownerFile == null) return false;
  FileOutputStream out = null;
  try {
   String content = OWNER_PREFIX + tokenHash + " active\n";
   out = new FileOutputStream(ownerFile, false);
   out.write(content.getBytes(StandardCharsets.US_ASCII));
   out.flush();
  } catch (Throwable t) {
   log("OWNER_WRITE_ERROR " + t.getClass().getSimpleName());
   return false;
  } finally {
   if (out != null) {
    try { out.close(); } catch (Throwable ignored) {}
   }
  }
  try {
   ownerFile.setReadable(false, false);
   ownerFile.setReadable(true, true);
   ownerFile.setWritable(false, false);
   ownerFile.setWritable(true, true);
  } catch (Throwable ignored) {}
  return ownerMatches(tokenHash);
 }

 private void clearOwner() {
  if (ownerFile == null) return;
  try { ownerFile.delete(); } catch (Throwable ignored) {}
 }

 /** 租约检查：使用包含休眠时间的单调时钟；到期只恢复本服务拥有的暂停。 */
 private void expireIfNeeded() {
  synchronized (opLock) {
   if (!leaseActive) return;
   long now = bootNowMs();
   if (now < leaseDeadline) return;
   String hash = leaseHash;
   leaseActive = false;
   leaseDeadline = 0L;
   leaseHash = null;
   String cmd = readCmd();
   boolean owned = hash != null && ownerMatches(hash);
   if (owned && "0 1".equals(cmd)) {
    boolean ok = writeCmdInternal("0 0");
    clearOwner();
    log("LEASE_EXPIRED restored=" + ok + " readback=" + readCmd());
   } else {
    if (owned) clearOwner();
    log("LEASE_EXPIRED_NO_WRITE cmd=" + encodeCmd(cmd) + " owned=" + owned);
   }
  }
 }

 private void serve() {
  ServerSocket ss = null;
  try {
   ss = new ServerSocket();
   ss.setReuseAddress(true);
   ss.bind(new InetSocketAddress(InetAddress.getByName(HOST), PORT), 8);
   ss.setSoTimeout(1000);
   log("LISTEN " + HOST + ":" + PORT);
   while (true) {
    try {
     Socket s = ss.accept();
     try {
      s.setSoTimeout(900);
      handle(s);
     } catch (Throwable t) {
      log("REQ_ERROR " + t.getClass().getSimpleName());
     } finally {
      try { s.close(); } catch (Throwable ignored) {}
      expireIfNeeded();
     }
    } catch (SocketTimeoutException ste) {
     expireIfNeeded();
    } catch (Throwable t) {
     log("ACCEPT_ERROR " + t.getClass().getSimpleName());
     try { Thread.sleep(200L); } catch (InterruptedException ignored) {}
    }
   }
  } catch (Throwable t) {
   log("FATAL " + t.getClass().getSimpleName());
  } finally {
   if (ss != null) {
    try { ss.close(); } catch (Throwable ignored) {}
   }
  }
 }

 private void handle(Socket s) throws Exception {
  BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
  String line = in.readLine();
  if (line == null || line.length() == 0 || line.length() > 512) {
   respond(s, authErrorLine("BAD_REQUEST"));
   return;
  }
  String[] parts = line.trim().split("\\s+");
  if (parts.length != 4 || !"P7C1".equals(parts[0])) {
   respond(s, authErrorLine("BAD_REQUEST"));
   return;
  }
  String op = parts[1];
  String token = parts[2];
  long ttl = 0L;
  try { ttl = Long.parseLong(parts[3]); } catch (Throwable t) { ttl = -1L; }

  String expected = readToken();
  if (!tokenEquals(expected, token)) {
   log("AUTH_FAILED op=" + op);
   respond(s, authErrorLine("AUTH_FAILED"));
   return;
  }
  String tokenHash = tokenHashOf(token);
  expireIfNeeded();
  synchronized (opLock) {
   if ("QUERY".equals(op)) {
    String cmd = readCmd();
    if (cmd == null) {
     respond(s, errLine("IO_ERROR", supported, false, false, 0L, null));
     return;
    }
    boolean paused = "0 1".equals(cmd);
    boolean owned = paused && tokenHash != null && ownerMatches(tokenHash);
    long now = bootNowMs();
    long rem = (leaseActive && owned) ? Math.max(0L, leaseDeadline - now) : 0L;
    respond(s, okLine(supported, supported, paused, rem, cmd, owned));
    return;
   }

   if ("PAUSE".equals(op)) {
    if (!supported) {
     respond(s, errLine("UNSUPPORTED", false, false, false, 0L, readCmd()));
     return;
    }
    if (ttl < MIN_TTL_MS || ttl > MAX_TTL_MS) {
     respond(s, errLine("BAD_REQUEST", true, true, false, 0L, readCmd()));
     return;
    }
    String cmd = readCmd();
    if (cmd == null) {
     respond(s, errLine("IO_ERROR", true, true, false, 0L, null));
     return;
    }
    if ("0 1".equals(cmd)) {
     if (tokenHash != null && ownerMatches(tokenHash)) {
      // 已是本服务拥有的暂停：只续租，不重复写
      leaseActive = true;
      leaseDeadline = bootNowMs() + ttl;
      leaseHash = tokenHash;
      respond(s, okLine(true, true, true, ttl, cmd, true));
     } else {
      log("PAUSE_REFUSED_FOREIGN");
      respond(s, errLine("FOREIGN_STATE", true, true, true, 0L, cmd));
     }
     return;
    }
    if (!"0 0".equals(cmd)) {
     respond(s, errLine("STATE_UNKNOWN", true, true, false, 0L, cmd));
     return;
    }
    boolean ok = writeCmdInternal("0 1");
    String rb = readCmd();
    if (ok && "0 1".equals(rb) && writeOwner(tokenHash)) {
     leaseActive = true;
     leaseDeadline = bootNowMs() + ttl;
     leaseHash = tokenHash;
     log("PAUSE ok ttl=" + ttl);
     respond(s, okLine(true, true, true, ttl, rb, true));
    } else {
     // 本次暂停失败：只在回读仍为 0 1 时尝试恢复原厂
     boolean restored = "0 1".equals(rb) ? writeCmdInternal("0 0") : "0 0".equals(rb);
     clearOwner();
     leaseActive = false;
     leaseDeadline = 0L;
     leaseHash = null;
     String rb2 = readCmd();
     log("PAUSE_FAILED restore=" + restored + " readback=" + rb2);
     respond(s, errLine("PAUSE_FAILED", true, true, "0 1".equals(rb2), 0L, rb2));
    }
    return;
   }

   if ("RENEW".equals(op)) {
    if (!supported) {
     respond(s, errLine("UNSUPPORTED", false, false, false, 0L, readCmd()));
     return;
    }
    if (ttl < MIN_TTL_MS || ttl > MAX_TTL_MS) {
     respond(s, errLine("BAD_REQUEST", true, true, false, 0L, readCmd()));
     return;
    }
    String cmd = readCmd();
    boolean owned = "0 1".equals(cmd) && tokenHash != null && ownerMatches(tokenHash);
    if (!leaseActive) {
     respond(s, errLine("LEASE_EXPIRED", true, true, "0 1".equals(cmd), 0L, cmd));
     return;
    }
    if (!owned || !"0 1".equals(cmd)) {
     // 控制状态不再属于本服务：不写 current_cmd，清除本服务可能的残留标记并报错
     boolean ownMarker = tokenHash != null && ownerMatches(tokenHash);
     if (ownMarker) clearOwner();
     leaseActive = false;
     leaseDeadline = 0L;
     leaseHash = null;
     log("RENEW_STATE_MISMATCH cmd=" + encodeCmd(cmd) + " ownMarker=" + ownMarker + " no_write");
     respond(s, errLine("STATE_MISMATCH", true, true, "0 1".equals(cmd), 0L, cmd));
     return;
    }
    leaseDeadline = bootNowMs() + ttl;
    leaseHash = tokenHash;
    respond(s, okLine(true, true, true, ttl, cmd, true));
    return;
   }

   if ("RESUME".equals(op)) {
    if (!supported) {
     respond(s, errLine("UNSUPPORTED", false, false, false, 0L, readCmd()));
     return;
    }
    String cmd = readCmd();
    if (cmd == null) {
     respond(s, errLine("IO_ERROR", true, true, false, 0L, null));
     return;
    }
    if ("0 0".equals(cmd)) {
     boolean ownMarker = tokenHash != null && ownerMatches(tokenHash);
     if (ownMarker) clearOwner();
     leaseActive = false;
     leaseDeadline = 0L;
     leaseHash = null;
     respond(s, okLine(true, true, false, 0L, cmd, false));
     return;
    }
    if (!"0 1".equals(cmd)) {
     respond(s, errLine("STATE_UNKNOWN", true, true, false, 0L, cmd));
     return;
    }
    boolean owned = tokenHash != null && ownerMatches(tokenHash);
    if (!owned) {
     // 其他来源的暂停：绝不写 0 0
     leaseActive = false;
     leaseDeadline = 0L;
     leaseHash = null;
     log("RESUME_REFUSED_FOREIGN");
     respond(s, errLine("FOREIGN_STATE", true, true, true, 0L, cmd));
     return;
    }
    boolean ok = writeCmdInternal("0 0");
    String rb = readCmd();
    if (ok) clearOwner();
    leaseActive = false;
    leaseDeadline = 0L;
    leaseHash = null;
    if (ok && "0 0".equals(rb)) {
     log("RESUME ok");
     respond(s, okLine(true, true, false, 0L, rb, false));
    } else {
     log("RESUME_FAILED readback=" + rb);
     respond(s, errLine("REVOKE_FAILED", true, true, "0 1".equals(rb), 0L, rb));
    }
    return;
   }

   respond(s, errLine("BAD_REQUEST", supported, true, false, 0L, readCmd()));
  }
 }

 private String authErrorLine(String error) {
  return "ERR error=" + error + " supported=" + (supported ? 1 : 0)
   + " available=0 paused=0 owned=0 foreign=0 leaseRemainingMs=0 cmd=unknown";
 }

 private String errLine(String error, boolean supported, boolean available, boolean paused, long leaseMs, String cmd) {
  boolean p = paused;
  boolean owned = false;
  boolean foreign = p;
  return "ERR error=" + error + " supported=" + (supported ? 1 : 0)
   + " available=" + (available ? 1 : 0) + " paused=" + (p ? 1 : 0)
   + " owned=" + (owned ? 1 : 0) + " foreign=" + (foreign ? 1 : 0)
   + " leaseRemainingMs=" + Math.max(0L, leaseMs) + " cmd=" + encodeCmd(cmd);
 }

 private String okLine(boolean supported, boolean available, boolean paused, long leaseMs, String cmd, boolean owned) {
  boolean foreign = paused && !owned;
  return "OK error=none supported=" + (supported ? 1 : 0)
   + " available=" + (available ? 1 : 0) + " paused=" + (paused ? 1 : 0)
   + " owned=" + (owned ? 1 : 0) + " foreign=" + (foreign ? 1 : 0)
   + " leaseRemainingMs=" + Math.max(0L, leaseMs) + " cmd=" + encodeCmd(cmd);
 }

 private static String encodeCmd(String cmd) {
  if ("0 0".equals(cmd)) return "0_0";
  if ("0 1".equals(cmd)) return "0_1";
  return "unknown";
 }

 private void respond(Socket s, String line) {
  try {
   OutputStream out = s.getOutputStream();
   out.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
   out.flush();
  } catch (Throwable ignored) {}
 }

 private void shutdown() {
  try {
   synchronized (opLock) {
    if (supported && leaseActive && leaseHash != null && ownerMatches(leaseHash)) {
     String cmd = readCmd();
     if ("0 1".equals(cmd)) {
      boolean ok = writeCmdInternal("0 0");
      log("SHUTDOWN_RESTORED_OWN_PAUSE ok=" + ok + " readback=" + readCmd());
     }
     clearOwner();
    } else if (supported) {
     log("SHUTDOWN_NO_WRITE (no owned pause)");
    }
    leaseActive = false;
    leaseDeadline = 0L;
    leaseHash = null;
   }
  } catch (Throwable ignored) {}
 }

 private void log(String msg) {
  try {
   File f = logFile;
   if (f == null) return;
   synchronized (opLock) {
    FileWriter w = new FileWriter(f, true);
    try {
     w.write(Long.toString(System.currentTimeMillis()) + " " + msg + "\n");
    } finally {
     w.close();
    }
   }
  } catch (Throwable ignored) {}
 }
}
