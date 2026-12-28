package io.github.archieleo.pocketcpe;

/** P4 纯逻辑测试：会话状态机、超时、单会话冲突、五档画质/弱网自适应、手动上限、暂停/恢复。 */
public class MediaPolicyTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}
 static void eqi(int a,int b){if(a!=b)throw new AssertionError(a+" != "+b);}
 static VideoAdaptPolicy.Metrics good(double avail){
  VideoAdaptPolicy.Metrics m=new VideoAdaptPolicy.Metrics();
  m.availableKbps=avail;m.actualOutKbps=Math.min(avail*0.7,500);m.lossFraction=0;m.rttMs=80;m.jitterMs=10;
  m.avgEncodeMs=12;m.qlim="none";m.batteryTempC=32;m.thermalStatus=0;m.audioActive=false;
  return m;
 }
 public static void main(String[] a){
  MediaPolicy p=new MediaPolicy();
  eq(p.state(),MediaPolicy.State.DISABLED);
  check(!p.start(MediaPolicy.Mode.VIEW,"s1",0)); // disabled rejects
  p.enable(100);
  eq(p.state(),MediaPolicy.State.IDLE);
  // connect timeout
  check(p.start(MediaPolicy.Mode.VIEW,"s1",100));
  eq(p.state(),MediaPolicy.State.CONNECTING);
  eqi(p.videoTier(),VideoAdaptPolicy.DEFAULT_TIER);
  eq(p.qualityMode(),"auto");
  check(!p.start(MediaPolicy.Mode.VOICE,"s2",200)); // single session only
  check("connect_timeout".equals(p.checkTimeout(100+MediaPolicy.CONNECT_TIMEOUT_MS)));
  check(p.checkTimeout(100+MediaPolicy.CONNECT_TIMEOUT_MS-1)==null);
  p.onError("connect_timeout",15000);
  eq(p.state(),MediaPolicy.State.ERROR);
  check(!p.owns("s1"));
  // recover from error with new session
  check(p.start(MediaPolicy.Mode.VOICE,"s2",20000));
  check(p.allowsVideo()==false&&p.allowsAudio()&&p.receivesRemoteAudio()&&p.allowsRemotePlayout());
  eqi(p.videoTier(),VideoAdaptPolicy.DEFAULT_TIER);
  check(p.onConnected(21000));
  eq(p.state(),MediaPolicy.State.VOICE_CALL);
  eq(p.connectedAtMs(),21000);
  check(p.owns("s2")&&!p.owns("s1"));
  check(!p.setMuted(true)&&!p.muted()); // P6.2 VOICE: 红米麦克风固定开启
  check(!p.setVideoEnabled(true)); // voice mode no video
  check(!p.peerCameraEnabled());
  // disconnect -> reconnecting -> connected
  check(p.onDisconnected(30000));
  eq(p.state(),MediaPolicy.State.RECONNECTING);
  eq(p.checkTimeout(30000+MediaPolicy.RECONNECT_TIMEOUT_MS),"reconnect_timeout");
  check(p.onConnected(31000));
  eq(p.state(),MediaPolicy.State.VOICE_CALL);
  // client silence releases
  p.touchClient(40000);
  check(p.checkTimeout(40000+MediaPolicy.CLIENT_SILENCE_TIMEOUT_MS-1)==null);
  eq(p.checkTimeout(40000+MediaPolicy.CLIENT_SILENCE_TIMEOUT_MS),"client_gone");
  check(p.requestStop(70000));eq(p.state(),MediaPolicy.State.STOPPING);
  p.finishStop(70001);eq(p.state(),MediaPolicy.State.IDLE);
  check(p.mode()==null&&p.sid()==null);

  // view / video modes + quality state
  check(p.start(MediaPolicy.Mode.VIEW,"s3",80000));
  check(p.onConnected(81000));eq(p.state(),MediaPolicy.State.VIEWING);
  check(p.allowsAudio()&&!p.receivesRemoteAudio()&&!p.allowsRemotePlayout()&&!p.allowsRemoteVideo()&&p.allowsVideo());
  check(p.setMuted(true)&&p.muted()); // VIEW 保持旧红米麦克风轨道控制
  check(p.setMuted(false)&&!p.muted());
  p.setQuality(3,true,3,"manual",81500);
  eqi(p.videoTier(),3);eq(p.qualityMode(),"manual");eqi(p.qualityCap(),3);eq(p.qualityReason(),"manual");
  p.setQuality(VideoAdaptPolicy.PAUSED,true,3,"thermal_pause",81600);
  check(p.qualityPaused());eqi(p.qualityCap(),3);
  p.finishStop(82000);
  check(p.start(MediaPolicy.Mode.VIDEO,"s4",83000));
  check(p.onConnected(84000));eq(p.state(),MediaPolicy.State.VIDEO_CALL);
  check(p.allowsAudio()&&p.receivesRemoteAudio()&&p.allowsRemotePlayout()&&p.allowsRemoteVideo()&&p.allowsVideo());
  eqi(p.videoTier(),VideoAdaptPolicy.DEFAULT_TIER);eq(p.qualityMode(),"auto");
  check(!p.peerCameraEnabled()); // P6.2 VIDEO: iPhone 摄像头默认关闭
  check(p.setPeerCameraEnabled(true)&&p.peerCameraEnabled());
  check(p.setPeerCameraEnabled(false)&&!p.peerCameraEnabled());
  check(!p.setMuted(true)&&!p.muted()); // 红米麦克风固定开启
  check(!p.setVideoEnabled(false)&&p.videoEnabled()); // 红米前置摄像头固定开启
  check(p.setVideoEnabled(true));
  p.setVideoTier(3,85000);eqi(p.videoTier(),3);p.setVideoTier(9,85000);eqi(p.videoTier(),4);
  p.setVideoTier(VideoAdaptPolicy.PAUSED,85000);check(p.qualityPaused());
  p.requestStop(86000);p.finishStop(86001);
  // disable clears active and sets DISABLED
  check(p.start(MediaPolicy.Mode.VIEW,"s5",90000));
  p.disable(91000);eq(p.state(),MediaPolicy.State.DISABLED);check(!p.isEnabled());
  check(!p.start(MediaPolicy.Mode.VIEW,"s6",92000));
  // max duration
  p.enable(100000);p.start(MediaPolicy.Mode.VIEW,"s7",100000);p.onConnected(101000);
  p.touchClient(100000+MediaPolicy.MAX_SESSION_MS);
  eq(p.checkTimeout(100000+MediaPolicy.MAX_SESSION_MS),"max_duration");

  // ===== VideoAdaptPolicy 五档 16:9 =====
  eqi(VideoAdaptPolicy.TIERS,5);
  eqi(VideoAdaptPolicy.DEFAULT_TIER,2);
  eqi(VideoAdaptPolicy.width(0)*9,VideoAdaptPolicy.height(0)*16);
  for(int t=0;t<5;t++){
   eqi(VideoAdaptPolicy.width(t)*9,VideoAdaptPolicy.height(t)*16); // 全部 16:9
   check(VideoAdaptPolicy.WIDTHS[t]<=1280&&VideoAdaptPolicy.HEIGHTS[t]<=720);
   check(VideoAdaptPolicy.MIN_KBPS[t]<=VideoAdaptPolicy.MAX_KBPS[t]);
  }
  eqi(VideoAdaptPolicy.width(1),384);eqi(VideoAdaptPolicy.height(1),216);eqi(VideoAdaptPolicy.fps(1),10);
  eqi(VideoAdaptPolicy.width(2),640);eqi(VideoAdaptPolicy.height(2),360);eqi(VideoAdaptPolicy.fps(2),15);
  eqi(VideoAdaptPolicy.width(4),1280);eqi(VideoAdaptPolicy.height(4),720);eqi(VideoAdaptPolicy.fps(4),15);
  check(VideoAdaptPolicy.upgradeThreshold(2)>VideoAdaptPolicy.MIN_KBPS[3]);
  // H264 硬件编码停滞/回退判定
  check(!VideoAdaptPolicy.shouldFallbackEncoder("video/VP8",0,50,5000,5000));
  check(!VideoAdaptPolicy.shouldFallbackEncoder("video/H264",0,50,2000,2000));
  check(VideoAdaptPolicy.shouldFallbackEncoder("video/H264",0,50,3200,3200));
  check(VideoAdaptPolicy.shouldFallbackEncoder("video/H264",10,50,5000,3100));
  check(!VideoAdaptPolicy.shouldFallbackEncoder("video/H264",10,50,5000,1000));

  VideoAdaptPolicy.Controller c=new VideoAdaptPolicy.Controller();
  VideoAdaptPolicy.Decision d=c.reset(0);
  eqi(d.tier,2);check(!d.manual);eqi(d.cap,4);
  // 单次高 RTT 不允许降级（且不能仅凭 RTT 判断）
  VideoAdaptPolicy.Metrics m=good(2000);m.rttMs=1500;m.jitterMs=0;
  d=c.update(m,2000);eqi(d.tier,2);
  d=c.update(m,4000);eqi(d.tier,2);
  d=c.update(m,7000);eqi(d.tier,2);
  // 带宽不足：需连续采样，快速降级
  m=good(250);
  d=c.update(m,9000);eqi(d.tier,2); // 第1个坏样本
  d=c.update(m,11000);eqi(d.tier,1);
  check(d.reason.contains("bandwidth"));
  // 冷却时间内不连续降级
  d=c.update(m,11500);eqi(d.tier,1);
  // 严重多指标弱网：单次即快速降级（冷却后）
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(150);m.lossFraction=0.16;
  d=c.update(m,2000); // 多指标严重，冷却已过
  eqi(d.tier,1);
  // CPU 限制（非极端）：连续 2 次降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);m.qlim="cpu";m.avgEncodeMs=10;
  d=c.update(m,2000);eqi(d.tier,2);
  d=c.update(m,4000);eqi(d.tier,1);
  eq(d.reason,"cpu");
  // CPU 严重受限（编码耗时远超帧预算）：单次快速降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);m.qlim="cpu";m.avgEncodeMs=95;
  d=c.update(m,2000);eqi(d.tier,1);eq(d.reason,"cpu");
  // 编码耗时单独偏高：连续 2 次降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);m.avgEncodeMs=60;m.qlim="none";
  d=c.update(m,2000);eqi(d.tier,2);
  d=c.update(m,4000);eqi(d.tier,1);
  eq(d.reason,"encode_time");
  // 浏览器冻结：单次事件>=300ms 立即降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);m.newFreezeEvents=1;m.freezeDurationMs=600;
  d=c.update(m,2000);eqi(d.tier,1);eq(d.reason,"freeze");
  // 高温降级与暂停/恢复
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);m.batteryTempC=43.5;
  d=c.update(m,2000);eqi(d.tier,2);
  d=c.update(m,4000);eqi(d.tier,1);
  m.batteryTempC=46.5;m.thermalStatus=0;
  d=c.update(m,6000);check(d.tier==VideoAdaptPolicy.PAUSED);eq(d.reason,"thermal_pause");
  m=good(1500);m.batteryTempC=38;
  for(int i=0;i<4;i++)d=c.update(m,7500+i*2000);
  check(d.tier==VideoAdaptPolicy.PAUSED || d.tier<=1); // 冷却期后恢复
  d=c.update(m,16000);check(d.tier!=VideoAdaptPolicy.PAUSED&&d.tier<=1);
  // 自动升级：需连续 4 个良好样本 + 8s 冷却
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  m=good(1500);
  d=c.update(m,2000);eqi(d.tier,2);
  d=c.update(m,5000);eqi(d.tier,2);
  d=c.update(m,8000);eqi(d.tier,2);
  d=c.update(m,9000);eqi(d.tier,3);eq(d.reason,"upgrade"); // 第 4 个连续良好样本 + 冷却满足
  // 手动模式：立即切档，上限约束，弱网仍可降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  d=c.setManual(1,1000);eqi(d.tier,1);check(d.manual);eqi(d.cap,1);eq(d.reason,"manual");
  m=good(1800);
  for(int i=0;i<8;i++)d=c.update(m,3000+i*2000);
  eqi(d.tier,1); // 手动上限 1，不升级
  m=good(60);m.lossFraction=0.01;
  d=c.update(m,20000);d=c.update(m,22000);eqi(d.tier,0); // 手动上限仍允许降到极弱网
  m=good(500);
  int t=24000;for(int i=0;i<6;i++){d=c.update(m,t);t+=2000;}
  eqi(d.tier,1); // 网络恢复后回到手动上限
  d=c.setManual(4,50000);eqi(d.tier,4);eqi(d.cap,4);
  d=c.setAuto(52000);check(!d.manual);eqi(d.cap,4);eqi(d.tier,4);
  d=c.setManual(0,53000);eqi(d.tier,0);eqi(d.cap,0); // 自动/API 极弱网档（网页不直接提供）
  // 固定档位（诊断/自动化验证）：不自动升降级
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  d=c.setFixed(3,1000);eqi(d.tier,3);check(d.fixed);
  m=good(1500);for(int i=0;i<8;i++)d=c.update(m,3000+i*2000);eqi(d.tier,3);
  m=good(60);m.lossFraction=0.2;d=c.update(m,30000);d=c.update(m,32000);eqi(d.tier,3);
  d=c.setAuto(34000);check(!d.fixed&&!d.manual);
  // 弱网语音优先：有语音时极端弱网暂停视频
  c=new VideoAdaptPolicy.Controller();c.reset(0);
  c.setManual(1,0); // cap1
  m=good(60);m.audioActive=true;m.lossFraction=0.16;
  d=c.update(m,2000);check(d.tier==VideoAdaptPolicy.PAUSED);eq(d.reason,"weak_network_pause");
  m=good(500);m.audioActive=true;
  t=4000;for(int i=0;i<6;i++){d=c.update(m,t);t+=2000;}
  check(d.tier!=VideoAdaptPolicy.PAUSED&&d.tier<=1);
  // 无语音 VIEW 极端弱网保持最低档 256x144，不暂停
  c=new VideoAdaptPolicy.Controller();c.reset(0);c.setManual(1,0);
  m=good(60);m.audioActive=false;m.lossFraction=0.04;
  d=c.update(m,2000);d=c.update(m,4000);
  eqi(d.tier,0);

  // 固定 16:9 输出：旋转元数据下居中裁剪并等比缩放，不压扁、不改变显示档位
  FrameScalePolicy.Plan fp=FrameScalePolicy.plan(1280,720,0,640,360);
  eqi(fp.uprightW,1280);eqi(fp.uprightH,720);
  eqi(fp.cropX,0);eqi(fp.cropY,0);eqi(fp.cropW,1280);eqi(fp.cropH,720);
  eqi(fp.bufferW,640);eqi(fp.bufferH,360);eqi(fp.displayW,640);eqi(fp.displayH,360);
  check(!fp.passthrough);
  // 竖持（rot=270，正立720x1280）：居中裁 16:9 -> 405x720，映射回 buffer 后 360x640，显示仍 640x360
  fp=FrameScalePolicy.plan(1280,720,270,640,360);
  eqi(fp.uprightW,720);eqi(fp.uprightH,1280);
  eqi(fp.cropW,405);eqi(fp.cropH,720);eqi(fp.cropX,437);eqi(fp.cropY,0);
  eqi(fp.bufferW,360);eqi(fp.bufferH,640);eqi(fp.displayW,640);eqi(fp.displayH,360);
  check(fp.cropW*fp.bufferH==fp.cropH*fp.bufferW); // 等比，无拉伸
  check(!fp.passthrough);
  // 输出 buffer 已是目标正立尺寸时直通
  fp=FrameScalePolicy.plan(360,640,270,640,360);
  check(fp.passthrough);eqi(fp.uprightW,640);eqi(fp.uprightH,360);
  // 所有档位在 0/90/180/270 下显示尺寸恒为目标，且裁剪等比
  for(int ft=0;ft<5;ft++){
   int tw=VideoAdaptPolicy.width(ft),th=VideoAdaptPolicy.height(ft);
   for(int rot:new int[]{0,90,180,270}){
    FrameScalePolicy.Plan q=FrameScalePolicy.plan(1280,720,rot,tw,th);
    eqi(q.displayW,tw);eqi(q.displayH,th);eqi(q.rotation,rot);
    check(q.cropX>=0&&q.cropY>=0&&q.cropX+q.cropW<=1280&&q.cropY+q.cropH<=720);
    check((long)q.cropW*q.bufferH==(long)q.cropH*q.bufferW);
   }
  }
  // 旋转归一化
  eqi(FrameScalePolicy.normalizeRotation(-90),270);
  eqi(FrameScalePolicy.normalizeRotation(450),90);

  System.out.println("PASS media state machine, single session, timeouts, client release, modes, 5-tier quality adapt, manual cap, thermal/cpu/freeze, pause/resume, 16:9, rotation-safe 16:9 crop");
 }
}
