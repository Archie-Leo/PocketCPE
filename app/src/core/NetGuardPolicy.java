package io.github.archieleo.pocketcpe;

/**
 * 网络守护分级策略（纯 Java，可电脑端测试）。
 * 低频探测、连续失败阈值、恢复冷却与用户意愿优先。
 */
public final class NetGuardPolicy {
 private NetGuardPolicy(){}
 public enum Overall { UNKNOWN, OK, DEGRADED, DOWN }
 public static final long PROBE_INTERVAL_MS=60000L;
 public static final long PROBE_TIMEOUT_MS=5000L;
 public static final int FAIL_THRESHOLD=2;
 public static final long HOTSPOT_COOLDOWN_MS=30000L;
 /** 多个外部检测地址轮换/回退，任一成功即视为可用，不因单点失败重置网络。 */
 public static final String[] ENDPOINTS={
  "https://connectivitycheck.gstatic.com/generate_204",
  "https://connect.rom.miui.com/generate_204"
 };

 /** 探测结论：任一地址成功即在线；只有连续失败达到阈值才判为不可用。 */
 public static boolean internetAvailable(boolean anyEndpointOk,int consecutiveFailCycles){
  return anyEndpointOk||consecutiveFailCycles<FAIL_THRESHOLD;
 }

 /** 下一轮探测间隔：保持固定低频，60 秒；不因失败提高探测频率。 */
 public static long probeInterval(boolean screenOn){
  return screenOn?PROBE_INTERVAL_MS:PROBE_INTERVAL_MS;
 }

 /** 热点重启是否允许：用户主动关闭时尊重用户；开启/启动中不重复操作；遵守冷却时间。 */
 public static boolean canRestartHotspot(boolean userStopped,int apState,long nowMs,long lastRestartMs){
  if(userStopped)return false;
  if(apState==13||apState==12)return false;
  return lastRestartMs<=0L||nowMs-lastRestartMs>=HOTSPOT_COOLDOWN_MS;
 }

 public static long cooldownRemaining(long nowMs,long lastRestartMs){
  if(lastRestartMs<=0L)return 0L;
  long r=HOTSPOT_COOLDOWN_MS-(nowMs-lastRestartMs);
  return r>0L?r:0L;
 }

 /** 分级恢复：0=正常；1=仅探测异常不重置；2=热点或移动网络异常；3=多链路不可用。 */
 public static int recoveryTier(boolean hotspotUp,boolean mobileConnected,boolean internetAvailable){
  if(!hotspotUp&&!mobileConnected&&!internetAvailable)return 3;
  if(!hotspotUp||!mobileConnected)return 2;
  if(!internetAvailable)return 1;
  return 0;
 }

 public static Overall overall(boolean hotspotUp,boolean mobileConnected,boolean internetAvailable,boolean tailscaleOnline){
  if(!mobileConnected&&!internetAvailable)return Overall.DOWN;
  if(!hotspotUp||!mobileConnected||!internetAvailable||!tailscaleOnline)return Overall.DEGRADED;
  return Overall.OK;
 }

 public static boolean wasKnown(boolean hotspotUp,boolean mobileConnected,boolean internetAvailable,boolean tailscaleOnline){
  return hotspotUp||mobileConnected||internetAvailable||tailscaleOnline;
 }
}
