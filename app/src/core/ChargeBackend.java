package io.github.archieleo.pocketcpe;

/**
 * P7.2 充电控制后端抽象。生产实现通过独立特权服务仅操作 P7.1 已验证的 current_cmd；
 * 离线测试使用 MockChargeBackend。
 */
public interface ChargeBackend {

 /** 后端能力/当前状态快照。query() 不应抛出异常，失败时返回 available=false 的 Status。 */
 final class Status {
  public final boolean supported;
  public final boolean available;
  public final boolean paused;
  public final long leaseRemainingMs;
  public final String detail;
  /** current_cmd 处于暂停但所有权不属于本应用（例如其他来源的主动控制），不得写入覆盖。 */
  public final boolean foreign;

  public Status(boolean supported, boolean available, boolean paused, long leaseRemainingMs, String detail) {
   this(supported, available, paused, leaseRemainingMs, detail, false);
  }

  public Status(boolean supported, boolean available, boolean paused, long leaseRemainingMs, String detail, boolean foreign) {
   this.supported = supported;
   this.available = available;
   this.paused = paused;
   this.leaseRemainingMs = leaseRemainingMs;
   this.detail = detail == null ? "" : detail;
   this.foreign = foreign;
  }

  public static Status unavailable(boolean supported, String detail) {
   return new Status(supported, false, false, 0L, detail, false);
  }
 }

 /** 操作结果。paused 表示操作后后端回读到的 current_cmd 暂停状态；authoritative 表示该状态已被后端可靠确认。 */
 final class Result {
  public final boolean ok;
  public final boolean paused;
  public final boolean authoritative;
  public final String detail;

  public Result(boolean ok, boolean paused, String detail) {
   this(ok, paused, true, detail);
  }

  public Result(boolean ok, boolean paused, boolean authoritative, String detail) {
   this.ok = ok;
   this.paused = paused;
   this.authoritative = authoritative;
   this.detail = detail == null ? "" : detail;
  }

  public static Result transportError(String detail) {
   return new Result(false, false, false, detail);
  }
 }

 Status query();

 /** 请求暂停充电并建立租约；只有租约持续续期时后端才保持暂停。 */
 Result pause(long ttlMs);

 /** 续期当前暂停租约；租约失效或状态不一致时返回 ok=false。 */
 Result renew(long ttlMs);

 /** 撤销本应用的暂停请求（写回 0 0 并回读确认）。 */
 Result revoke();
}
