package io.github.archieleo.pocketcpe;

/** P7.2 离线测试用 Mock 后端：模拟特权服务能力、租约超时、故障与恢复；不触碰任何设备节点。 */
public final class MockChargeBackend implements ChargeBackend {
 public boolean supported = true;
 public boolean available = true;
 public boolean paused = false;
 public boolean foreignPaused = false;
 public long nowMs = 0L;
 public long leaseDeadline = 0L;
 public boolean failPause = false;
 public boolean failRenew = false;
 public boolean failRevoke = false;

 public int queryCalls = 0;
 public int pauseCalls = 0;
 public int renewCalls = 0;
 public int revokeCalls = 0;
 public int pauseWrites = 0;
 public int revokeWrites = 0;
 public int expireWrites = 0;
 public int startupWrites = 0;

 public void setNow(long now) {
  nowMs = now;
 }

 /** 模拟特权服务自身每秒执行的租约过期检查。 */
 public void expireIfNeeded() {
  if (paused && leaseDeadline > 0 && nowMs >= leaseDeadline) {
   paused = false;
   leaseDeadline = 0L;
   expireWrites++;
  }
 }

 /** 模拟特权服务首次启动：清回 current_cmd=0 0。 */
 public void helperStart() {
  paused = false;
  leaseDeadline = 0L;
  available = true;
  supported = true;
  startupWrites++;
 }

 /** 模拟特权服务崩溃后被看门狗重启：清回 0 0，恢复可用。 */
 public void helperRestart() {
  paused = false;
  leaseDeadline = 0L;
  available = true;
  supported = true;
  failPause = false;
  failRenew = false;
  failRevoke = false;
  startupWrites++;
 }

 /** 模拟特权服务进程不可达（未运行/权限丢失/崩溃）。 */
 public void helperCrash() {
  available = false;
 }

 public int controlWrites() {
  return pauseWrites + revokeWrites + expireWrites + startupWrites;
 }

 @Override public Status query() {
  expireIfNeeded();
  queryCalls++;
  if (!supported) return new Status(false, available, false, 0L, "UNSUPPORTED");
  if (!available) return Status.unavailable(true, "NO_HELPER");
  if (foreignPaused) return new Status(true, true, true, 0L, "FOREIGN_PAUSE", true);
  long remaining = paused ? Math.max(0L, leaseDeadline - nowMs) : 0L;
  return new Status(true, true, paused, remaining, "");
 }

 @Override public Result pause(long ttlMs) {
  expireIfNeeded();
  pauseCalls++;
  if (!supported || !available) return Result.transportError("NO_HELPER");
  if (foreignPaused) return new Result(false, true, true, "FOREIGN_STATE");
  if (failPause) return new Result(false, paused, true, "PAUSE_FAIL");
  paused = true;
  leaseDeadline = nowMs + ttlMs;
  pauseWrites++;
  return new Result(true, true, true, "");
 }

 @Override public Result renew(long ttlMs) {
  expireIfNeeded();
  renewCalls++;
  if (!supported || !available) return Result.transportError("NO_HELPER");
  if (foreignPaused) return new Result(false, true, true, "FOREIGN_STATE");
  if (failRenew) return Result.transportError("RENEW_FAIL");
  if (!paused) return new Result(false, false, true, "LEASE_EXPIRED_OR_NONE");
  leaseDeadline = nowMs + ttlMs;
  return new Result(true, true, true, "");
 }

 @Override public Result revoke() {
  revokeCalls++;
  if (!supported || !available) return Result.transportError("NO_HELPER");
  if (foreignPaused) return new Result(false, true, true, "FOREIGN_STATE");
  if (failRevoke) return new Result(false, paused, true, "REVOKE_FAIL");
  if (paused) {
   paused = false;
   revokeWrites++;
  }
  leaseDeadline = 0L;
  return new Result(true, false, true, "");
 }
}
