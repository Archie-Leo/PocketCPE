package io.github.archieleo.pocketcpe;

import java.util.Locale;

/**
 * P4.2 五档 16:9 画质与弱网自适应（纯 Java，可电脑端单元测试）。
 *
 * 设计原则：
 * - WebRTC 内置拥塞控制负责码率探测；应用层只管理分辨率/FPS/码率上限（资源上限），不重复实现 BWE。
 * - 快速降级、缓慢升级；降级/升级都需要连续采样与冷却时间，且不会仅凭单次 RTT 触发降级。
 * - 手动画质只作为允许的上限；网络严重恶化、CPU 限制、编码超时、画面冻结或高温时仍允许主动降级。
 * - 极端弱网（有语音时）或严重过热时暂停视频以优先保证语音/CPE 主业务。
 */
public final class VideoAdaptPolicy {
 public static final int TIERS=5;
 public static final int PAUSED=5;
 public static final int DEFAULT_TIER=2; // 标清 640x360@15
 public static final int AUTO_MAX=4;
 public static final int MANUAL_MIN=0; // 网页手动最低"流畅"(1)；API/自动可到 0 极弱网

 public static final int[] WIDTHS={256,384,640,960,1280};
 public static final int[] HEIGHTS={144,216,360,540,720};
 public static final int[] FPS={5,10,15,15,15};
 public static final int[] MIN_KBPS={80,150,350,600,1000};
 public static final int[] MAX_KBPS={120,300,600,1000,1800};
 public static final String[] LABELS={"极弱网","流畅","标清","清晰","高清","暂停"};

 public static final int UPGRADE_STREAK=4;      // 约 4 个统计采样（约 6 秒）
 public static final int DEGRADE_STREAK=2;      // 连续 2 个采样才降级
 public static final long COOLDOWN_UP_MS=8000L; // 升级冷却/驻留
 public static final long COOLDOWN_DOWN_MS=1500L;
 public static final double BAND_DEGRADE_RATIO=0.85;
 public static final double BAND_SEVERE_RATIO=0.50;
 public static final double LOSS_DEGRADE=0.05;
 public static final double LOSS_SEVERE=0.15;
 public static final double LOSS_RECOVER=0.02;
 public static final double RTT_BAD_MS=700.0;
 public static final double RTT_RECOVER_MS=700.0; // 仅作为组合条件之一，不单独决定画质
 public static final double JITTER_BAD_MS=80.0;
 public static final double JITTER_RECOVER_MS=150.0;
 public static final double FREEZE_DEGRADE_MS=300.0;
 public static final double TEMP_DEGRADE_C=43.0;
 public static final double TEMP_PAUSE_C=46.0;
 public static final double TEMP_RECOVER_C=42.0;

 private VideoAdaptPolicy(){}

 public static int clampTier(int t){return t<0?0:(t>TIERS-1?TIERS-1:t);}
 public static int clampCap(int t){return t<MANUAL_MIN?MANUAL_MIN:(t>AUTO_MAX?AUTO_MAX:t);}
 public static boolean isPaused(int t){return t==PAUSED;}
 public static int width(int tier){return isPaused(tier)?0:WIDTHS[clampTier(tier)];}
 public static int height(int tier){return isPaused(tier)?0:HEIGHTS[clampTier(tier)];}
 public static int fps(int tier){return isPaused(tier)?0:FPS[clampTier(tier)];}
 public static int minKbps(int tier){return MIN_KBPS[clampTier(tier)];}
 public static int maxKbps(int tier){return MAX_KBPS[clampTier(tier)];}
 public static String label(int tier){return isPaused(tier)?"暂停":LABELS[clampTier(tier)];}

 /** 升级到 tier+1 所需的可用上行带宽（下一档下限 + 15% 余量）。 */
 public static double upgradeThreshold(int curTier){
  int cur=clampTier(curTier);
  if(cur>=AUTO_MAX)return Double.MAX_VALUE;
  return MIN_KBPS[cur+1]*1.15;
 }

 /**
  * H264 硬件编码停滞/无输出判定（用于触发 VP8 软件编码回退）。
  * 仅对 H264 且已采集足够帧、DTLS 已连接一段时间后判断；无法确认输出或输出长期停滞返回 true。
  */
 public static boolean shouldFallbackEncoder(String codec,long framesEncoded,long captureFrames,long sinceDtlsMs,long encodeStallMs){
  if(codec==null||!codec.toLowerCase(Locale.ROOT).contains("h264"))return false;
  if(captureFrames<10||sinceDtlsMs<2500)return false;
  if(framesEncoded<=0)return sinceDtlsMs>=3000;
  return encodeStallMs>=3000;
 }

 /** 输入指标（由 WebRtcSession 从 RTCStats、电池/热状态、浏览器冻结反馈汇总）。 */
 public static final class Metrics {
  public double availableKbps=-1;  // WebRTC 可用上行带宽估计
  public double actualOutKbps=-1;  // 实际视频发送码率
  public double lossFraction=-1;   // 远端反馈丢包率 0..1
  public double rttMs=-1;          // 候选对 RTT（仅作为组合条件之一）
  public double jitterMs=-1;       // 远端反馈抖动
  public double avgEncodeMs=-1;    // 平均编码耗时
  public String qlim="";           // none / bandwidth / cpu / other
  public int newFreezeEvents=0;    // 自上次采样以来浏览器报告的冻结次数
  public double freezeDurationMs=0;// 对应冻结持续时间
  public double batteryTempC=-1;   // 电池温度 °C，未知为 -1
  public int thermalStatus=-1;     // Android PowerManager thermal status，未知 -1
  public boolean audioActive=false;// 是否存在语音（VOICE/VIDEO）；用于极端弱网语音优先
 }

 public static final class Decision {
  public int tier=DEFAULT_TIER;
  public int cap=AUTO_MAX;
  public boolean manual=false;
  public boolean fixed=false;
  public boolean changed=false;
  public String reason="init";
 }

 public static final class Controller {
  private int tier=DEFAULT_TIER;
  private int cap=AUTO_MAX;
  private boolean manual=false;
  private boolean fixed=false;
  private int pausedFromTier=DEFAULT_TIER;
  private String pausedReason="";
  private String lastReason="init";
  private int badStreak,severeStreak,goodStreak,cpuStreak,thermalStreak;
  private long lastChangeMs,lastUpgradeMs,lastFreezeMs;

  public int tier(){return tier;}
  public int cap(){return cap;}
  public boolean manual(){return manual;}
  public boolean fixed(){return fixed;}
  public String reason(){return lastReason;}
  public boolean paused(){return tier==PAUSED;}

  /** 会话开始：默认自动、初始标清。 */
  public Decision reset(long now){
   tier=DEFAULT_TIER;cap=AUTO_MAX;manual=false;fixed=false;pausedFromTier=DEFAULT_TIER;pausedReason="";
   resetCounters();lastChangeMs=now;lastUpgradeMs=now;lastFreezeMs=0;
   Decision d=new Decision();d.tier=tier;d.cap=cap;d.manual=false;d.reason=lastReason="init";d.changed=true;return d;
  }

  /** 切换自动模式：上限 4，保持当前档位，按缓慢升级策略恢复。 */
  public Decision setAuto(long now){
   manual=false;fixed=false;cap=AUTO_MAX;
   resetCounters();lastUpgradeMs=now;
   Decision d=snapshot(true,lastReason="auto");
   return d;
  }

  /** 手动选择上限档位（1..4）；立即切到该档，之后允许因弱网/CPU/过热主动降级。 */
  public Decision setManual(int selectedTier,long now){
   int t=clampCap(selectedTier);
   manual=true;fixed=false;cap=t;tier=t;pausedFromTier=t;pausedReason="";
   resetCounters();lastChangeMs=now;lastUpgradeMs=now;
   Decision d=snapshot(true,lastReason="manual");
   d.fixed=false;
   return d;
  }

  /** 诊断/自动化验证用固定档位：不自动升降级（网页 UI 不暴露；thermal 临界仍会暂停保护设备）。 */
  public Decision setFixed(int selectedTier,long now){
   int t=clampTier(selectedTier);
   manual=true;fixed=true;cap=t;tier=t;pausedFromTier=t;pausedReason="";
   resetCounters();lastChangeMs=now;lastUpgradeMs=now;
   Decision d=snapshot(true,"fixed");d.fixed=true;return d;
  }

  /** 周期性评估（通常在 1.5s 统计回调中调用）。 */
  public Decision update(Metrics m,long now){
   if(m==null)m=new Metrics();
   boolean tempValid=m.batteryTempC>0 && m.batteryTempC<90;
   boolean thermalKnown=m.thermalStatus>=0;
   boolean thermalCritical=(thermalKnown && m.thermalStatus>=3) || (tempValid && m.batteryTempC>=TEMP_PAUSE_C);
   boolean thermalHigh=(thermalKnown && m.thermalStatus>=2) || (tempValid && m.batteryTempC>=TEMP_DEGRADE_C);
   boolean thermalRecover=!(thermalKnown && m.thermalStatus>1) && !(tempValid && m.batteryTempC>=TEMP_RECOVER_C);
   if(m.newFreezeEvents>0)lastFreezeMs=now;
   if(fixed&&tier!=PAUSED){
    if(thermalCritical){
     pausedFromTier=tier;pausedReason="thermal_pause";tier=PAUSED;lastChangeMs=now;
     return snapshot(true,pausedReason);
    }
    lastReason="fixed";return snapshot(false,lastReason);
   }

   // 暂停状态的恢复判断
   if(tier==PAUSED){
    boolean canResume;
    if(pausedReason.startsWith("thermal")){
     canResume=thermalRecover;
    }else{
     boolean bandOk=m.availableKbps>0 && m.availableKbps>=MIN_KBPS[1]*1.15;
     boolean lossOk=m.lossFraction<0.03;
     canResume=bandOk&&lossOk;
    }
    if(canResume)goodStreak++;else goodStreak=0;
    if(goodStreak>=UPGRADE_STREAK && now-lastChangeMs>=COOLDOWN_UP_MS){
     int resume=Math.min(pausedFromTier,1);
     if(manual)resume=Math.min(resume,cap);
     tier=resume;goodStreak=0;badStreak=severeStreak=cpuStreak=thermalStreak=0;
     lastChangeMs=now;lastUpgradeMs=now;
     return snapshot(true,"resumed");
    }
    Decision no=snapshot(false,lastReason);
    return no;
   }

   // 手动上限若因异常状态高于 cap，则立即收敛
   if(tier>cap){tier=cap;lastChangeMs=now;return snapshot(true,"manual_cap");}

   int cur=tier;
   double minK=MIN_KBPS[cur];
   boolean availKnown=m.availableKbps>0;
   boolean bandBad=availKnown && m.availableKbps<minK*BAND_DEGRADE_RATIO;
   boolean bandSevere=availKnown && m.availableKbps<minK*BAND_SEVERE_RATIO;
   boolean lossBad=m.lossFraction>=LOSS_DEGRADE;
   boolean lossSevere=m.lossFraction>=LOSS_SEVERE;
   boolean jitterBad=m.jitterMs>=JITTER_BAD_MS && (m.lossFraction>=LOSS_RECOVER || m.rttMs>=300);
   boolean rttBad=m.rttMs>=RTT_BAD_MS && (m.lossFraction>=LOSS_RECOVER || m.jitterMs>=60 || (availKnown && m.availableKbps<minK));
   double budgetMs=1000.0/FPS[cur];
   boolean cpuBad="cpu".equals(m.qlim) || (m.avgEncodeMs>0 && m.avgEncodeMs>budgetMs*0.75);
   boolean cpuSevere="cpu".equals(m.qlim) && m.avgEncodeMs>budgetMs*0.90;
   boolean actualBad="bandwidth".equals(m.qlim) && availKnown && m.actualOutKbps>0 && m.actualOutKbps<minK*0.5;
   boolean freezeBad=m.newFreezeEvents>0 && m.freezeDurationMs>=FREEZE_DEGRADE_MS;

   int badIndicators=0;
   if(bandBad)badIndicators++;
   if(lossBad)badIndicators++;
   if(jitterBad)badIndicators++;
   if(rttBad)badIndicators++;
   if(cpuBad)badIndicators++;
   if(actualBad)badIndicators++;
   if(freezeBad)badIndicators++;
   boolean bad=badIndicators>0;
   boolean severe=lossSevere||bandSevere||cpuSevere||freezeBad||badIndicators>=2;

   if(bad)badStreak++;else badStreak=0;
   if(severe)severeStreak++;else severeStreak=0;
   if(cpuBad)cpuStreak++;else cpuStreak=0;
   if(thermalHigh)thermalStreak++;else thermalStreak=0;

   // 极端弱网语音优先 / 临界高温：暂停视频
   boolean weakNetPause=m.audioActive && (
    (lossSevere && badStreak>=2) ||
    (availKnown && m.availableKbps<60 && badStreak>=2) ||
    (lossSevere && bandSevere)
   );
   boolean pauseThermal=thermalCritical && (thermalStreak>=1 || tempValid && m.batteryTempC>=TEMP_PAUSE_C);
   if((pauseThermal || weakNetPause) && (thermalCritical || weakNetPause)){
    pausedFromTier=cur;
    pausedReason=thermalCritical&&(thermalHigh||tempValid&&m.batteryTempC>=TEMP_PAUSE_C)?"thermal_pause":"weak_network_pause";
    // 先确认不是刚切档：冷却后仍可强制暂停（保护语音/设备）
    if(thermalCritical || now-lastChangeMs>=COOLDOWN_DOWN_MS){
     tier=PAUSED;goodStreak=0;lastChangeMs=now;
     return snapshot(true,pausedReason);
    }
   }

   // 降级判断：快速降级（1~2 个采样），不会因单次 RTT 降级
   String degradeReason=null;
   if(thermalHigh && thermalStreak>=2)degradeReason=(thermalKnown&&m.thermalStatus>=2)?"thermal_status":"thermal_temp";
   else if(freezeBad)degradeReason="freeze";
   else if(cpuBad && (cpuStreak>=2 || cpuSevere))degradeReason=(m.avgEncodeMs>budgetMs*0.75&&!"cpu".equals(m.qlim))?"encode_time":"cpu";
   else if(bandBad && badStreak>=DEGRADE_STREAK)degradeReason=lossBad?"bandwidth_loss":"bandwidth";
   else if(actualBad && badStreak>=DEGRADE_STREAK)degradeReason="bandwidth_actual";
   else if(lossBad && badStreak>=DEGRADE_STREAK)degradeReason="packet_loss";
   else if(jitterBad && badStreak>=DEGRADE_STREAK)degradeReason="jitter";
   else if(rttBad && badStreak>=DEGRADE_STREAK)degradeReason="rtt_congestion";
   else if(severeStreak>=DEGRADE_STREAK)degradeReason="network_severe";
   else if((lossSevere||bandSevere||cpuSevere) && badIndicators>=2)degradeReason="network_severe";

   if(degradeReason!=null && now-lastChangeMs>=COOLDOWN_DOWN_MS){
    if(cur>0){
     tier=cur-1;goodStreak=0;badStreak=0;severeStreak=0;cpuStreak=0;thermalStreak=0;
     lastChangeMs=now;lastUpgradeMs=now;
     return snapshot(true,degradeReason);
    }else{
     // 已到最低档：VIEW 模式维持 256x144；有语音且极端弱网时尝试暂停视频
     if(m.audioActive && (weakNetPause || lossSevere && badStreak>=3)){
      pausedFromTier=0;pausedReason="weak_network_pause";tier=PAUSED;lastChangeMs=now;
      return snapshot(true,pausedReason);
     }
     lastReason=degradeReason;
     Decision d=snapshot(false,lastReason);return d;
    }
   }

   // 升级判断：缓慢升级，需连续良好采样 + 冷却 + 上限；手动模式下不超过所选上限
   boolean goodBand=availKnown && cur<cap && m.availableKbps>=upgradeThreshold(cur);
   boolean goodLoss=m.lossFraction<LOSS_RECOVER;
   boolean goodRtt=!(m.rttMs>0) || m.rttMs<RTT_RECOVER_MS;
   boolean goodJitter=!(m.jitterMs>0) || m.jitterMs<JITTER_RECOVER_MS;
   boolean goodEncode=!cpuBad && (m.avgEncodeMs<=0 || m.avgEncodeMs<budgetMs*0.55);
   boolean goodThermal=!thermalHigh && (!tempValid || m.batteryTempC<41.0);
   boolean recentFreeze=(lastFreezeMs>0 && now-lastFreezeMs<15000);
   boolean good=!bad && goodBand && goodLoss && goodRtt && goodJitter && goodEncode && goodThermal && !recentFreeze;
   if(good)goodStreak++;else goodStreak=0;
   if(good && goodStreak>=UPGRADE_STREAK && now-lastChangeMs>=COOLDOWN_UP_MS && now-lastUpgradeMs>=COOLDOWN_UP_MS){
    tier=cur+1;goodStreak=0;lastChangeMs=now;lastUpgradeMs=now;
    return snapshot(true,"upgrade");
   }

   // 未变化时更新当前主导原因，便于前端显示
   if(bad){
    if(bandBad)lastReason="bandwidth";
    else if(lossBad)lastReason="packet_loss";
    else if(cpuBad)lastReason="cpu";
    else if(freezeBad)lastReason="freeze";
    else if(thermalHigh)lastReason="thermal";
    else if(jitterBad)lastReason="jitter";
    else if(rttBad)lastReason="rtt_congestion";
    else lastReason="network";
   }else if(cur>=cap && manual){
    lastReason="manual_cap";
   }else if(cur<cap && goodBand && goodLoss){
    lastReason="stable";
   }else{
    lastReason="stable";
   }
   return snapshot(false,lastReason);
  }

  private void resetCounters(){
   badStreak=0;severeStreak=0;goodStreak=0;cpuStreak=0;thermalStreak=0;
  }
  private Decision snapshot(boolean changed,String reason){
   Decision d=new Decision();d.tier=tier;d.cap=cap;d.manual=manual;d.fixed=fixed;d.changed=changed;d.reason=reason;lastReason=reason;return d;
  }
 }
}
