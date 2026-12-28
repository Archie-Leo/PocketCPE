package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.view.Surface;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.CapturerObserver;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.EglRenderer;
import org.webrtc.GlRectDrawer;
import org.webrtc.IceCandidate;
import org.webrtc.Logging;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStreamTrack;
import org.webrtc.NetworkMonitor;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RTCStatsReport;
import org.webrtc.RtpParameters;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单次 P4 实时音视频会话的 WebRTC 引擎（仅内存缓冲，不落盘、不录像/录音）。
 * 运行于 :media 进程；会话结束调用 stop() 释放摄像头/麦克风/编解码器/WebRTC 对象。
 */
final class WebRtcSession {
 interface Callback {
  void onConnected(long now);
  void onDisconnected(long now);
  void onFailed(String reason);
  void onAnswer(String sdp);
  void onQuality(int tier,boolean manual,int cap,String reason);
  void onLog(String msg);
 }

 private static final String TAG="PocketCPE-WebRTC";
 private static boolean netMonitorBootstrapped;
 private final Context ctx;
 private final MediaPolicy.Mode mode;
 private final Callback cb;
 private final Handler main=new Handler(Looper.getMainLooper());

 private PeerConnectionFactory factory;
 private EglBase eglBase;
 private JavaAudioDeviceModule adm;
 private PeerConnection pc;
 private SurfaceTextureHelper surfaceHelper;
 private CameraVideoCapturer cameraCapturer;
 private CapturerObserver capturerObserver;
 private VideoCapturer videoCapturer;
 private VideoSource videoSource;
 private VideoTrack videoTrack;
 private AudioManager audioManager;
 private int savedAudioMode=-1;
 private boolean savedSpeaker=false;
 private AudioSource audioSource;
 private AudioTrack audioTrack;

 // P6.2 双向通话：红米端播放远端声音（仅 VIDEO/VOICE）与接收/渲染 iPhone 视频（仅 VIDEO）
 private AudioFocusRequest audioFocusRequest;
 private boolean audioFocusRequested;
 private boolean playoutAllowed;
 private boolean speakerMuted;
 private EglRenderer remoteRenderer;
 private Surface remoteSurface;
 private VideoTrack remoteVideoTrack;
 private VideoSink remoteVideoSink;
 private boolean remoteSinkAttached;
 private boolean remoteSurfaceAttached;
 private volatile long remoteVideoFrames;
 private volatile long remoteVideoLastFrameMs;
 private volatile int remoteVideoWidth,remoteVideoHeight,remoteVideoRotation;
 private volatile boolean peerCameraEnabled;
 private volatile boolean remoteFirstFrameLogged;

 private String answerSdp;
 private volatile int answerSeq;
 private final List<JSONObject> pendingCandidates=new ArrayList<>();
 private final Object candLock=new Object();
 // 远端候选在 setRemoteDescription 完成前先排队，避免信令时序导致 addIceCandidate 丢失
 private final List<IceCandidate> pendingRemoteCandidates=new ArrayList<>();
 private final Object remoteCandLock=new Object();
 private volatile boolean remoteDescriptionSet;
 private volatile PeerConnection.IceGatheringState gatheringState=PeerConnection.IceGatheringState.NEW;
 private volatile boolean disposed;
 private volatile boolean started;
 // 统一的远端流 ID，写入 Answer SDP 的 a=msid，避免 Safari/Chrome 收到 streamless track
 private static final String SEND_STREAM_ID="p4-media";
 private boolean fallbackCameraTried;
 private boolean cameraRunning;
 private boolean userVideoEnabled;
 private int currentTier=VideoAdaptPolicy.DEFAULT_TIER;
 private final VideoAdaptPolicy.Controller adapt=new VideoAdaptPolicy.Controller();
 private String qualityReason="init";
 private boolean qualityManual=false;
 private int qualityCap=VideoAdaptPolicy.AUTO_MAX;
 private String videoCodecName="",audioCodecName="";
 private final JSONObject lastStats=new JSONObject();

 // 首帧/建连分段耗时（墙钟毫秒；仅诊断）
 private final long createdMs=System.currentTimeMillis();
 private volatile long cameraStartReqMs,cameraStartedMs,firstCaptureMs;
 private volatile long offerReceivedMs,remoteDescSetMs,answerReadyMs;
 private volatile long firstLocalCandMs,firstRemoteCandMs,iceConnectedMs,dtlsConnectedMs;
 private volatile long firstEncodedMs,firstKeyframeMs,firstFrameSentMs,firstPacketSentMs;
 private volatile boolean firstFrameLogDone;

 // 浏览器反馈的冻结事件（用于自适应降级；无反馈时为 -1）
 private volatile int browserFreezeCount=-1;
 private volatile double browserFreezeTotalMs=-1;
 private volatile double browserLossFraction=-1;
 private int lastBrowserFreezeCount=-1;
 private double lastBrowserFreezeTotalMs=-1;
 // 编码器停滞保护（H264 硬件编码初始化失败/无输出时触发回退）
 private long dtlsConnectedAtMs;
 private long lastEncodeProgressAtMs;
 private long lastEncodeFrames=-1;
 private long lastEncodeCheckAtMs;
 private boolean codecStallReported;

 // 音频设备状态（仅日志/诊断；VIEW 模式强制禁音）
 private volatile boolean audioRecordStarted,audioPlayoutStarted;
 private volatile String audioRecordError="",audioTrackError="";
 private volatile boolean speakerMutedForView;
 // 红米麦克风采集电平诊断（仅内存累计统计，不保存任何音频数据）
 private volatile double micLevel,micPeak,micEnergy;
 private volatile long micSampleCount;

 // 本地采集帧统计（仅计数/尺寸，不保存图像内容）
 private final Object capLock=new Object();
 private long captureFrames;
 private int captureLastW,captureLastH;
 private double captureFps;
 private long capWindowStartMs,capWindowFrames,capLastFrameAtMs;
 private boolean captureFirstFrameLogged;
 private int lastScaledTier=-1;
 private long lastScaledFrameNs;
 // 最近一次缩放规划（仅用于诊断/日志；不含图像内容）
 private volatile int scaleRotation,scaleSourceW,scaleSourceH,scaleUprightW,scaleUprightH;
 private volatile int scaleCropX,scaleCropY,scaleCropW,scaleCropH;
 private volatile int scaleBufferW,scaleBufferH,scaleDisplayW,scaleDisplayH;
 private volatile boolean scalePassthrough;
 private String lastScaleLogKey="";

 // 用于码率差分的上次统计
 private double prevVideoBytes=-1,prevAudioBytes=-1,prevInAudioBytes=-1,prevStatsTs=-1;
 private double prevInVideoBytes=-1;
 private double prevVideoFramesEncoded=-1,prevVideoFramesSent=-1,prevAudioPacketsSent=-1;
 // SDP 摘要（仅媒体方向/msid/编解码器，不含 ICE 凭据/地址）与发送流状态
 private String offerSdpSummary="{}",answerSdpSummary="{}";
 // 缓存 Transceiver 摘要：避免反复 getTransceivers() 释放 Java 包装对象（含 sender/receiver）
 private volatile String transceiverSummary="[]";
 private List<RtpTransceiver> transceiversRef;
 // ICE 诊断计数（仅内存/日志，不保存媒体内容）
 private int localCandRaw,localCandAccepted,localCandRejected;
 private int remoteCandReceived,remoteCandQueued,remoteCandAdded,remoteCandFailed;
 private final List<String> rejectedCandSamples=new ArrayList<>();
 private final List<JSONObject> remoteCandResults=new ArrayList<>();
 private String lastDiagKey="";
 private long lastDiagLogMs;

 WebRtcSession(Context ctx,MediaPolicy.Mode mode,Callback cb){
  this.ctx=ctx.getApplicationContext();
  this.mode=mode;
  this.cb=cb;
  this.userVideoEnabled=mode!=MediaPolicy.Mode.VOICE;
 }

 private boolean allowsVideo(){return mode==MediaPolicy.Mode.VIEW||mode==MediaPolicy.Mode.VIDEO;}
 /** P4.3 VIEW 默认包含红米现场声音；P6.2 三模式均采集红米麦克风。 */
 private boolean allowsAudio(){return mode!=null;}
 /** 仅 VOICE/VIDEO 协商远端音频接收；VIEW 不接收也不播放远端音频。 */
 private boolean receivesRemoteAudio(){return mode==MediaPolicy.Mode.VOICE||mode==MediaPolicy.Mode.VIDEO;}
 /** P6.2：仅 VIDEO/VOICE 允许红米扬声器播放；VIEW 永远禁播。 */
 private boolean allowsPlayout(){return receivesRemoteAudio();}
 /** P6.2：仅 VIDEO 接收并渲染远端视频。 */
 private boolean allowsRemoteVideo(){return mode==MediaPolicy.Mode.VIDEO;}

 void start(){
  if(started||disposed)return;
  started=true;
  VideoAdaptPolicy.Decision init=adapt.reset(System.currentTimeMillis());
  currentTier=init.tier;qualityManual=init.manual;qualityCap=init.cap;qualityReason=init.reason;
  try{
   PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx)
    .setEnableInternalTracer(false).createInitializationOptions());
   // 在创建 PeerConnection 前用显式 fieldTrials 启动 Java NetworkMonitor，
   // 使 Android 网络请求移除 NOT_VPN，从而发现 Tailscale VPN 接口(tun1)。
   try{
    NetworkMonitor.init(ctx);
    if(!netMonitorBootstrapped){
     NetworkMonitor nm=NetworkMonitor.getInstance();
     nm.setNetworkChangeDetectorFactory((obs,context)->new TailnetNetworkDetector(context,obs));
     nm.startMonitoring(ctx,"");
     netMonitorBootstrapped=true;
    }
   }catch(Throwable t){cb.onLog("network_monitor_bootstrap_error "+t.getClass().getSimpleName());}
   eglBase=EglBase.create();
   playoutAllowed=allowsPlayout();
   speakerMuted=!playoutAllowed;
   if(allowsRemoteVideo()){
    remoteVideoSink=new VideoSink(){
     public void onFrame(VideoFrame frame){
      if(frame==null)return;
      try{
       remoteVideoFrames++;
       remoteVideoLastFrameMs=android.os.SystemClock.elapsedRealtime();
       remoteVideoRotation=frame.getRotation();
       remoteVideoWidth=frame.getRotatedWidth();
       remoteVideoHeight=frame.getRotatedHeight();
       if(!remoteFirstFrameLogged){
        remoteFirstFrameLogged=true;
        final int fw=remoteVideoWidth,fh=remoteVideoHeight,fr=remoteVideoRotation;
        main.post(()->cb.onLog("remote_video_first_frame "+fw+"x"+fh+" rot="+fr+" surfaceAttached="+remoteSurfaceAttached));
       }
      }catch(Throwable ignored){}
      if(remoteSurfaceAttached&&remoteRenderer!=null){try{remoteRenderer.onFrame(frame);}catch(Throwable ignored){}}
     }
    };
    try{
     remoteRenderer=new EglRenderer("P6RemoteVideo");
     remoteRenderer.init(eglBase.getEglBaseContext(),EglBase.CONFIG_PLAIN,new GlRectDrawer());
     remoteRenderer.setMirror(false);
    }catch(Throwable t){remoteRenderer=null;cb.onLog("remote_renderer_init_error "+t.getClass().getSimpleName());}
   }

   AudioAttributes attrs=new AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
   adm=JavaAudioDeviceModule.builder(ctx)
    .setUseHardwareAcousticEchoCanceler(false)
    .setUseHardwareNoiseSuppressor(false)
    .setUseStereoInput(false).setUseStereoOutput(false)
    .setSampleRate(48000).setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
    .setAudioAttributes(attrs)
    .setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback(){
     public void onWebRtcAudioRecordInitError(String msg){audioRecordError=msg;cb.onLog("audio_record_init_error "+msg);}
     public void onWebRtcAudioRecordStartError(JavaAudioDeviceModule.AudioRecordStartErrorCode c,String msg){audioRecordError=String.valueOf(c)+" "+msg;cb.onLog("audio_record_start_error "+c+" "+msg);}
     public void onWebRtcAudioRecordError(String msg){audioRecordError=msg;cb.onLog("audio_record_error "+msg);}
    })
    .setAudioRecordStateCallback(new JavaAudioDeviceModule.AudioRecordStateCallback(){
     public void onWebRtcAudioRecordStart(){audioRecordStarted=true;cb.onLog("audio_record_started");}
     public void onWebRtcAudioRecordStop(){audioRecordStarted=false;cb.onLog("audio_record_stopped");}
    })
    .setSamplesReadyCallback(new JavaAudioDeviceModule.SamplesReadyCallback(){
     public void onWebRtcAudioRecordSamplesReady(JavaAudioDeviceModule.AudioSamples s){
      try{
       if(s==null)return;
       byte[] d=s.getData();if(d==null||d.length<2)return;
       int ch=Math.max(1,s.getChannelCount());
       double sum=0;int peak=0;int count=0;
       for(int i=0;i+1<d.length;i+=2){
        int v=(short)((d[i]&0xff)|((d[i+1]&0xff)<<8));
        int av=v<0?-v:v;if(av>peak)peak=av;
        double nv=v/32768.0;sum+=nv*nv;count++;
       }
       if(count>0){
        micLevel=Math.min(1.0,Math.sqrt(sum/count));
        micPeak=Math.min(1.0,peak/32768.0);
        micEnergy+=sum/count;
        micSampleCount+=count/ch;
       }
      }catch(Throwable ignored){}
     }
    })
    .setAudioTrackErrorCallback(new JavaAudioDeviceModule.AudioTrackErrorCallback(){
     public void onWebRtcAudioTrackInitError(String msg){audioTrackError=msg;cb.onLog("audio_track_init_error "+msg);}
     public void onWebRtcAudioTrackStartError(JavaAudioDeviceModule.AudioTrackStartErrorCode c,String msg){audioTrackError=String.valueOf(c)+" "+msg;cb.onLog("audio_track_start_error "+c+" "+msg);}
     public void onWebRtcAudioTrackError(String msg){audioTrackError=msg;cb.onLog("audio_track_error "+msg);}
    })
    .setAudioTrackStateCallback(new JavaAudioDeviceModule.AudioTrackStateCallback(){
     public void onWebRtcAudioTrackStart(){
      audioPlayoutStarted=true;cb.onLog("audio_playout_started");
      if(!playoutAllowed&&adm!=null){adm.setSpeakerMute(true);cb.onLog("audio_playout_muted_guard");}
     }
     public void onWebRtcAudioTrackStop(){audioPlayoutStarted=false;cb.onLog("audio_playout_stopped");}
    })
    .createAudioDeviceModule();
   // P4.3 VIEW 永远禁播；P6.2 仅真实双向通话 VIDEO/VOICE 允许红米扬声器播放远端声音。
   adm.setSpeakerMute(speakerMuted);
   adm.setAudioRecordEnabled(true);
   speakerMutedForView=!playoutAllowed;

   PeerConnectionFactory.Options opts=new PeerConnectionFactory.Options();
   // requestVPN 字段试验让 AndroidNetworkMonitor 的 NetworkRequest 移除 NOT_VPN，
   // 从而发现 Tailscale VPN 接口 (tun1) 并生成 100.64/10 候选；信令层只转发 Tailnet 候选。
   opts.disableNetworkMonitor=false;
   opts.networkIgnoreMask=PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK;
   factory=PeerConnectionFactory.builder()
    .setOptions(opts)
    .setAudioDeviceModule(adm)
    .setVideoEncoderFactory(new DefaultVideoEncoderFactory(eglBase.getEglBaseContext(),true,true))
    .setVideoDecoderFactory(new DefaultVideoDecoderFactory(eglBase.getEglBaseContext()))
    .createPeerConnectionFactory();

   if(allowsVideo())createVideo();
   createAudio();

   PeerConnection.RTCConfiguration cfg=new PeerConnection.RTCConfiguration(new ArrayList<PeerConnection.IceServer>());
   cfg.sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN;
   cfg.continualGatheringPolicy=PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
   cfg.iceTransportsType=PeerConnection.IceTransportsType.ALL;
   cfg.bundlePolicy=PeerConnection.BundlePolicy.MAXBUNDLE;
   cfg.rtcpMuxPolicy=PeerConnection.RtcpMuxPolicy.REQUIRE;
   cfg.audioJitterBufferMaxPackets=50;
   cfg.audioJitterBufferFastAccelerate=true;
   cfg.enableCpuOveruseDetection=true;
   pc=factory.createPeerConnection(cfg,new PcObserver());
   if(pc==null)throw new IllegalStateException("createPeerConnection null");
   // P6.2：VIEW 强制禁播；VIDEO/VOICE 仅在真实双向通话期间允许播放；录音三模式保持开启用于红米麦克风发送
   pc.setAudioPlayout(playoutAllowed);
   pc.setAudioRecording(true);
   cb.onLog("audio_safety mode="+mode+" playout="+playoutAllowed+" speakerMute="+speakerMuted+" record=true localPlayout="+(playoutAllowed?"enabled":"disabled"));
   cb.onLog("media init mode="+mode+" abi="+android.os.Build.SUPPORTED_ABIS[0]);
  }catch(Throwable t){
   Log.e(TAG,"init failed",t);
   cb.onFailed("webrtc_init_failed:"+t.getClass().getSimpleName());
   stop();
  }
 }

 // 固定摄像头原始采集：1280x720（16:9），不随画质档位重启摄像头/改变取景范围
 private static final int CAPTURE_WIDTH=1280;
 private static final int CAPTURE_HEIGHT=720;
 private static final int CAPTURE_REQUEST_FPS=30;

 private void logCameraFormats(Camera2Enumerator en,String cam){
  try{
   java.util.List<org.webrtc.CameraEnumerationAndroid.CaptureFormat> fmts=en.getSupportedFormats(cam);
   if(fmts==null)return;
   StringBuilder sb=new StringBuilder();
   for(org.webrtc.CameraEnumerationAndroid.CaptureFormat f:fmts){
    if(sb.length()>0)sb.append(", ");
    sb.append(f.width).append('x').append(f.height).append('@').append(f.framerate.min/1000).append('-').append(f.framerate.max/1000);
   }
   cb.onLog("camera_formats cam="+cam+" ["+sb+"]");
  }catch(Throwable ignored){}
 }
 private void createVideo(){
  try{
   Camera2Enumerator en=new Camera2Enumerator(ctx);
   String[] names=en.getDeviceNames();
   String cam=null;
   for(String n:names)if(en.isFrontFacing(n)){cam=n;break;}
   if(cam==null&&names.length>0)cam=names[0];
   if(cam==null)throw new IllegalStateException("no_camera");
   logCameraFormats(en,cam);
   videoSource=factory.createVideoSource(false);
   // 输出统一由 CapturerObserver 按档位做 16:9 精确缩放（GPU 纹理 transform，不改变取景/不重启摄像头）；
   // VideoSource 本身只设固定上限，避免其 1/16 缩放取整把 256x144/384x216 变成非 16:9 尺寸。
   videoSource.adaptOutputFormat(CAPTURE_WIDTH,CAPTURE_HEIGHT,15);
   final CapturerObserver real=videoSource.getCapturerObserver();
   capturerObserver=new CapturerObserver(){
    public void onCapturerStarted(boolean success){
     cb.onLog("camera_started="+success);
     if(!success){
      if(!fallbackCameraTried){
       fallbackCameraTried=true;
       cameraStartReqMs=System.currentTimeMillis();
       try{cameraCapturer.startCapture(CAPTURE_WIDTH,CAPTURE_HEIGHT,CAPTURE_REQUEST_FPS);cameraRunning=true;}catch(Throwable t){cb.onFailed("camera_start_failed");}
      }else{
       cb.onFailed("camera_start_failed");
      }
     }else{
      cameraRunning=true;
      if(cameraStartedMs==0)cameraStartedMs=System.currentTimeMillis();
     }
    }
    public void onCapturerStopped(){cb.onLog("camera_stopped");cameraRunning=false;lastScaledFrameNs=0;lastScaledTier=-1;}
    public void onFrameCaptured(VideoFrame frame){
     if(frame==null)return;
     long now=android.os.SystemClock.elapsedRealtime();
     int w=0,h=0;
     try{w=frame.getRotatedWidth();h=frame.getRotatedHeight();}catch(Throwable ignored){}
     boolean first=false;
     if(firstCaptureMs==0)firstCaptureMs=System.currentTimeMillis();
     synchronized(capLock){
      captureFrames++;
      captureLastW=w;captureLastH=h;
      capLastFrameAtMs=now;
      if(capWindowStartMs==0L){capWindowStartMs=now;capWindowFrames=0;}
      capWindowFrames++;
      long dt=now-capWindowStartMs;
      if(dt>=1000L){
       captureFps=capWindowFrames*1000.0/dt;
       capWindowStartMs=now;capWindowFrames=0;
      }
      if(!captureFirstFrameLogged){captureFirstFrameLogged=true;first=true;}
     }
     if(first){
      try{cb.onLog("camera_first_frame "+w+"x"+h+" captureFrames="+captureFrames+" requested="+CAPTURE_WIDTH+"x"+CAPTURE_HEIGHT+"@"+CAPTURE_REQUEST_FPS+" buffer="+frame.getBuffer().getWidth()+"x"+frame.getBuffer().getHeight()+" rot="+frame.getRotation());}catch(Throwable ignored){}
     }
     // 按当前档位在本机内存中做精确 16:9 缩放与限帧；不改变摄像头原始采集与取景范围
     int tier=currentTier;
     if(!userVideoEnabled||VideoAdaptPolicy.isPaused(tier))return;
     int targetW=VideoAdaptPolicy.width(tier),targetH=VideoAdaptPolicy.height(tier),targetFps=VideoAdaptPolicy.fps(tier);
     if(targetW<=0||targetH<=0||targetFps<=0)return;
     if(lastScaledTier!=tier){lastScaledTier=tier;lastScaledFrameNs=0;}
     long ts=frame.getTimestampNs();
     long minNs=1000000000L/targetFps;
     if(lastScaledFrameNs!=0&&ts>lastScaledFrameNs&&(ts-lastScaledFrameNs)<minNs*9/10)return;
     try{
      int rot=((frame.getRotation()%360)+360)%360;
      int bw=frame.getBuffer().getWidth(),bh=frame.getBuffer().getHeight();
      int rotW=frame.getRotatedWidth(),rotH=frame.getRotatedHeight();
      FrameScalePolicy.Plan plan=FrameScalePolicy.plan(bw,bh,rot,targetW,targetH);
      scaleRotation=plan.rotation;scaleSourceW=plan.sourceW;scaleSourceH=plan.sourceH;
      scaleUprightW=plan.uprightW;scaleUprightH=plan.uprightH;
      scaleCropX=plan.cropX;scaleCropY=plan.cropY;scaleCropW=plan.cropW;scaleCropH=plan.cropH;
      scaleBufferW=plan.bufferW;scaleBufferH=plan.bufferH;scaleDisplayW=plan.displayW;scaleDisplayH=plan.displayH;
      scalePassthrough=plan.passthrough;
      String scaleKey=tier+"|"+plan.rotation+"|"+bw+"x"+bh;
      if(!scaleKey.equals(lastScaleLogKey)){
       lastScaleLogKey=scaleKey;
       cb.onLog("camera_scale tier="+tier+" rot="+plan.rotation+" source="+bw+"x"+bh+" upright="+plan.uprightW+"x"+plan.uprightH
        +" crop="+plan.cropW+"x"+plan.cropH+"@"+plan.cropX+","+plan.cropY+" outBuffer="+plan.bufferW+"x"+plan.bufferH
        +" display="+plan.displayW+"x"+plan.displayH+" mode="+(plan.passthrough?"passthrough":"center_crop_16x9"));
      }
      if(plan.passthrough||(rotW==targetW&&rotH==targetH)){
       lastScaledFrameNs=ts;
       real.onFrameCaptured(frame);
      }else{
       VideoFrame.Buffer sb=frame.getBuffer().cropAndScale(plan.cropX,plan.cropY,plan.cropW,plan.cropH,plan.bufferW,plan.bufferH);
       VideoFrame sf=new VideoFrame(sb,frame.getRotation(),frame.getTimestampNs());
       lastScaledFrameNs=ts;
       try{real.onFrameCaptured(sf);}finally{sf.release();}
      }
     }catch(Throwable t){
      cb.onLog("frame_scale_error "+t.getClass().getSimpleName()+" "+targetW+"x"+targetH+" rot="+frame.getRotation());
      try{real.onFrameCaptured(frame);}catch(Throwable ignored){}
     }
    }
   };
   cameraCapturer=(CameraVideoCapturer)en.createCapturer(cam,new CameraVideoCapturer.CameraEventsHandler(){
    public void onCameraError(String err){cb.onLog("camera_error "+err);}
    public void onCameraDisconnected(){cb.onLog("camera_disconnected");}
    public void onCameraFreezed(String err){cb.onLog("camera_freezed "+err);}
    public void onCameraOpening(String name){cb.onLog("camera_opening");}
    public void onFirstFrameAvailable(){cb.onLog("camera_first_frame_available");}
    public void onCameraClosed(){cb.onLog("camera_closed");}
   });
   videoCapturer=cameraCapturer;
   surfaceHelper=SurfaceTextureHelper.create("P4Camera",eglBase.getEglBaseContext());
   videoCapturer.initialize(surfaceHelper,ctx,capturerObserver);
   videoTrack=factory.createVideoTrack("p4-video",videoSource);
   cameraStartReqMs=System.currentTimeMillis();
   cameraCapturer.startCapture(CAPTURE_WIDTH,CAPTURE_HEIGHT,CAPTURE_REQUEST_FPS);
   cameraRunning=true;
  }catch(Throwable t){
   Log.e(TAG,"createVideo failed",t);
   cb.onLog("camera_init_error "+t.getClass().getSimpleName());
   cb.onFailed("camera_init_failed:"+t.getClass().getSimpleName());
  }
 }

 private void createAudio(){
  try{
   audioManager=(AudioManager)ctx.getSystemService(Context.AUDIO_SERVICE);
   if(audioManager!=null){
    savedAudioMode=audioManager.getMode();
    savedSpeaker=audioManager.isSpeakerphoneOn();
    // 切到通信模式配合采集与软件 AEC；VIDEO/VOICE 才打开扬声器路由并申请通信音频焦点，不修改系统音量
    audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
    if(playoutAllowed){
     try{audioManager.setSpeakerphoneOn(true);}catch(Throwable ignored){}
     try{
      AudioFocusRequest req=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
       .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
       .setAcceptsDelayedFocusGain(false).setWillPauseWhenDucked(false).build();
      audioManager.requestAudioFocus(req);
      audioFocusRequest=req;audioFocusRequested=true;
     }catch(Throwable ignored){}
    }else{
     try{audioManager.setSpeakerphoneOn(false);}catch(Throwable ignored){}
    }
   }
   if(adm!=null){
    try{adm.setSpeakerMute(!playoutAllowed);adm.setMicrophoneMute(false);}catch(Throwable ignored){}
   }
   MediaConstraints c=new MediaConstraints();
   opt(c,"googEchoCancellation","true");
   opt(c,"googAutoGainControl","true");
   opt(c,"googNoiseSuppression","true");
   opt(c,"googHighpassFilter","true");
   audioSource=factory.createAudioSource(c);
   audioTrack=factory.createAudioTrack("p4-audio",audioSource);
   audioTrack.setEnabled(true);
   cb.onLog("audio_capture_init mode="+mode+" source=VOICE_COMMUNICATION sampleRate=48000 channels=1 aec=software ns=software agc=software hardwareAec=false speakerMuted="+(!playoutAllowed)+" playout="+playoutAllowed+" speakerphone="+playoutAllowed);
  }catch(Throwable t){
   cb.onLog("audio_init_error "+t.getClass().getSimpleName());
   cb.onFailed("audio_init_failed");
  }
 }

 private static void opt(MediaConstraints c,String k,String v){
  c.optional.add(new MediaConstraints.KeyValuePair(k,v));
 }

 /** 仅允许 100.64/10 Tailnet 候选进入信令；不向浏览器暴露蜂窝/局域网接口。 */
 static boolean isTailnetCandidate(String sdp){
  if(sdp==null)return false;
  int idx=sdp.indexOf(" 100.");
  if(idx>=0){
   int dot1=sdp.indexOf('.',idx+5);
   if(dot1>0){
    try{
     int second=Integer.parseInt(sdp.substring(idx+5,dot1));
     if(second>=64&&second<=127)return true;
    }catch(Exception ignored){}
   }
  }
  // Tailscale IPv6 ULA 前缀 fd7a:115c:a1e0::/48
  return sdp.indexOf(" fd7a:115c:a1e0:")>=0;
 }

 private static String candBrief(String sdp){
  if(sdp==null)return "null";
  String[] p=sdp.trim().split("\\s+");
  String proto=p.length>2?p[2]:"",addr=p.length>4?p[4]:"",port=p.length>5?p[5]:"",type="";
  for(int i=0;i+1<p.length;i++)if("typ".equals(p[i]))type=p[i+1];
  String tcp=""; for(String x:p)if("tcptype".equals(x))tcp="tcp";
  return proto+(tcp.isEmpty()?"":("/"+tcp))+" "+addr+":"+port+" typ="+(type.isEmpty()?"?":type);
 }

 private void logIceDiag(String why){
  try{
   String ps=pc==null?"null":String.valueOf(pc.iceConnectionState());
   String cs=pc==null?"null":String.valueOf(pc.connectionState());
   cb.onLog("ice_diag["+why+"] gather="+gatheringState+" ice="+ps+" conn="+cs
    +" local(raw/ok/rej)="+localCandRaw+"/"+localCandAccepted+"/"+localCandRejected
    +" remote(recv/queued/added/failed)="+remoteCandReceived+"/"+remoteCandQueued+"/"+remoteCandAdded+"/"+remoteCandFailed);
  }catch(Throwable ignored){}
 }

 private final class PcObserver implements PeerConnection.Observer{
  public void onSignalingChange(PeerConnection.SignalingState s){cb.onLog("signaling="+s);}
  public void onIceConnectionChange(PeerConnection.IceConnectionState s){
   cb.onLog("ice="+s);
   logIceDiag("ice_"+s);
   main.post(()->{
    if(disposed)return;
    if(s==PeerConnection.IceConnectionState.CONNECTED||s==PeerConnection.IceConnectionState.COMPLETED){
     if(iceConnectedMs==0)iceConnectedMs=System.currentTimeMillis();
     requestStats(()->{});
     cb.onConnected(System.currentTimeMillis());
    }else if(s==PeerConnection.IceConnectionState.DISCONNECTED){
     cb.onDisconnected(System.currentTimeMillis());
    }else if(s==PeerConnection.IceConnectionState.FAILED){
     // 不立即销毁会话：给浏览器端 ICE Restart 留出窗口；若重连超时由 MediaPolicy 释放全部资源
     cb.onLog("ice_failed_grace_for_restart");
     cb.onDisconnected(System.currentTimeMillis());
    }
   });
  }
  public void onConnectionChange(PeerConnection.PeerConnectionState s){cb.onLog("conn="+s);logIceDiag("conn_"+s);}
  public void onIceConnectionReceivingChange(boolean receiving){}
  public void onIceGatheringChange(PeerConnection.IceGatheringState s){
   gatheringState=s;
   cb.onLog("ice_gathering="+s+" local_raw="+localCandRaw+" accepted="+localCandAccepted+" rejected="+localCandRejected);
   if(s==PeerConnection.IceGatheringState.COMPLETE)logIceDiag("gather_complete");
  }
  public void onIceCandidateError(org.webrtc.IceCandidateErrorEvent e){
   try{cb.onLog("ice_candidate_error "+e.errorCode+" "+e.errorText+" url="+e.url+" addr="+e.address+":"+e.port);}catch(Throwable ignored){}
  }
  public void onSelectedCandidatePairChanged(org.webrtc.CandidatePairChangeEvent e){
   try{cb.onLog("ice_selected_pair "+e.reason+" local="+candBrief(e.local==null?null:e.local.sdp)+" remote="+candBrief(e.remote==null?null:e.remote.sdp));}catch(Throwable ignored){}
  }
  public void onIceCandidate(IceCandidate c){
   if(disposed||c==null)return;
   try{
    String brief=candBrief(c.sdp);
    boolean accepted=isTailnetCandidate(c.sdp);
    int seq;
    synchronized(candLock){
     localCandRaw++;
     seq=localCandRaw;
     if(!accepted){
      localCandRejected++;
      if(rejectedCandSamples.size()<20)rejectedCandSamples.add(brief);
     }else{
      localCandAccepted++;
      if(firstLocalCandMs==0)firstLocalCandMs=System.currentTimeMillis();
      JSONObject o=new JSONObject();
      // 标准 RTCIceCandidateInit 字段（Safari/Chrome addIceCandidate 必需）
      String sm=(c.sdpMid==null||c.sdpMid.isEmpty())?String.valueOf(c.sdpMLineIndex):c.sdpMid;
      o.put("candidate",c.sdp);
      o.put("sdpMid",sm);
      o.put("sdpMLineIndex",c.sdpMLineIndex);
      // 兼容旧版面板读取字段
      o.put("mid",sm);
      o.put("mLineIndex",c.sdpMLineIndex);
      pendingCandidates.add(o);
     }
    }
    cb.onLog("local_candidate "+(accepted?"ACCEPT":"REJECT")+" #"+seq+" "+brief);
   }catch(Throwable ignored){}
  }
  public void onIceCandidatesRemoved(IceCandidate[] c){}
  public void onAddStream(org.webrtc.MediaStream stream){}
  public void onRemoveStream(org.webrtc.MediaStream stream){}
  public void onDataChannel(org.webrtc.DataChannel dc){}
  public void onRenegotiationNeeded(){}
  public void onTrack(RtpTransceiver tr){
   try{
    if(tr==null||!allowsRemoteVideo())return;
    final MediaStreamTrack t=tr.getReceiver()==null?null:tr.getReceiver().track();
    if(t instanceof VideoTrack){
     cb.onLog("remote_video_track mid="+tr.getMid()+" state="+t.state());
     main.post(()->attachRemoteVideo((VideoTrack)t));
    }
   }catch(Throwable e){cb.onLog("remote_track_error "+e.getClass().getSimpleName());}
  }
 }

 /** 处理浏览器 Offer：设置远端描述、挂载本地轨道、生成 Answer。 */
 void handleOffer(final String offerSdp){
  if(pc==null||disposed)return;
  if(offerReceivedMs==0)offerReceivedMs=System.currentTimeMillis();
  synchronized(remoteCandLock){remoteDescriptionSet=false;}
  try{
   offerSdpSummary=sdpSummary(offerSdp).toString();
   cb.onLog("sdp_offer "+offerSdpSummary);
  }catch(Throwable ignored){}
  final SdpObserver setRemote=new SdpObserver(){
   public void onCreateSuccess(SessionDescription sd){}
   public void onSetSuccess(){
    try{
     if(remoteDescSetMs==0)remoteDescSetMs=System.currentTimeMillis();
     attachTracks();
     createAndSendAnswer();
    }catch(Throwable t){cb.onFailed("attach_failed");}
   }
   public void onCreateFailure(String s){}
   public void onSetFailure(String s){cb.onFailed("setRemote_failed:"+s);}
  };
  pc.setRemoteDescription(setRemote,new SessionDescription(SessionDescription.Type.OFFER,offerSdp));
 }

 private void flushPendingRemoteCandidates(){
  List<IceCandidate> queued;
  synchronized(remoteCandLock){
   queued=new ArrayList<>(pendingRemoteCandidates);
   pendingRemoteCandidates.clear();
  }
  if(!queued.isEmpty())cb.onLog("remote_candidate flush queued="+queued.size());
  for(IceCandidate c:queued)applyRemoteCandidate(c);
 }

 private void applyRemoteCandidate(IceCandidate c){
  if(c==null||disposed||pc==null)return;
  boolean ok=false;String err=null;
  try{ok=pc.addIceCandidate(c);}catch(Throwable e){err=e.getClass().getSimpleName()+":"+e.getMessage();}
  String brief=candBrief(c.sdp);
  if(ok){
   remoteCandAdded++;
   if(firstRemoteCandMs==0)firstRemoteCandMs=System.currentTimeMillis();
  }else remoteCandFailed++;
  JSONObject r=new JSONObject();
  try{
   r.put("at",System.currentTimeMillis());
   r.put("result",ok?"added":"failed");
   if(err!=null)r.put("error",err);
   r.put("candidate",brief);
   r.put("mid",c.sdpMid);
   r.put("mLineIndex",c.sdpMLineIndex);
   synchronized(remoteCandResults){if(remoteCandResults.size()<30)remoteCandResults.add(r);}
  }catch(Throwable ignored){}
  cb.onLog("remote_candidate "+(ok?"ADDED":"FAILED")+" #"+remoteCandReceived+" "+brief+(err==null?"":" err="+err));
  logIceDiag("remote_candidate");
 }

 private void attachTracks(){
  List<RtpTransceiver> ts=pc.getTransceivers();
  transceiversRef=ts;
  boolean audioAttached=false,videoAttached=false;
  for(RtpTransceiver t:ts){
   try{
    if(t.getMediaType()==MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO){
     if(audioTrack!=null){
      RtpSender sender=t.getSender();
      // VIEW 仅发送红米现场声音（不接收远端）；VOICE/VIDEO 双向协商但本机播放被强制禁用
      RtpTransceiver.RtpTransceiverDirection adir=receivesRemoteAudio()?RtpTransceiver.RtpTransceiverDirection.SEND_RECV:RtpTransceiver.RtpTransceiverDirection.SEND_ONLY;
      boolean dirOk=t.setDirection(adir);
      // 第二参数 ownsTrack 必须为 false：RtpSender/Transceiver 释放时不得 dispose 我们自己的音频轨
      boolean trOk=sender.setTrack(audioTrack,false);
      sender.setStreams(Collections.singletonList(SEND_STREAM_ID));
      audioAttached=trOk;
      cb.onLog("attach audio mid="+t.getMid()+" dir="+adir+" dirOk="+dirOk+" trackOk="+trOk+" streams="+sender.getStreams()+" state="+audioTrack.state()+" localPlayout=false");
     }else{
      boolean dirOk=t.setDirection(RtpTransceiver.RtpTransceiverDirection.INACTIVE);
      cb.onLog("attach audio mid="+t.getMid()+" disabled dirInactive="+dirOk);
     }
    }else if(t.getMediaType()==MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO){
     if(videoTrack!=null&&allowsVideo()){
      RtpSender sender=t.getSender();
      // P6.2：VIEW 仅发送；VIDEO 双向（红米摄像头 + 接收 iPhone 摄像头）
      RtpTransceiver.RtpTransceiverDirection vdir=allowsRemoteVideo()?RtpTransceiver.RtpTransceiverDirection.SEND_RECV:RtpTransceiver.RtpTransceiverDirection.SEND_ONLY;
      boolean dirOk=t.setDirection(vdir);
      // ownsTrack=false，避免 getTransceivers() 重建包装对象时把远端仍在使用的 videoTrack dispose
      boolean trOk=sender.setTrack(videoTrack,false);
      sender.setStreams(Collections.singletonList(SEND_STREAM_ID));
      videoAttached=trOk;
      cb.onLog("attach video mid="+t.getMid()+" dir="+vdir+" dirOk="+dirOk+" trackOk="+trOk+" streams="+sender.getStreams()+" state="+videoTrack.state());
     }else{
      boolean dirOk=t.setDirection(RtpTransceiver.RtpTransceiverDirection.INACTIVE);
      cb.onLog("attach video mid="+t.getMid()+" disabled dirInactive="+dirOk);
     }
    }
   }catch(Throwable e){cb.onLog("attach_error "+e.getClass().getSimpleName());}
  }
  // 正常情况下 Offer 已带对应 m-line；仅在缺失时补 addTrack（显式 stream id，便于浏览器绑定）
  if(audioAttached==false&&audioTrack!=null&&allowsAudio()){
   try{pc.addTrack(audioTrack,Collections.singletonList(SEND_STREAM_ID));cb.onLog("addTrack audio fallback");}catch(Throwable e){cb.onLog("addTrack_audio_error "+e.getClass().getSimpleName());}
  }
  if(videoAttached==false&&videoTrack!=null&&allowsVideo()){
   try{
    RtpSender snd=pc.addTrack(videoTrack,Collections.singletonList(SEND_STREAM_ID));
    cb.onLog("addTrack video fallback");
    // 兜底创建的 video transceiver 需要保持 VIEW sendonly / VIDEO sendrecv
    if(ts!=null){
     for(RtpTransceiver x:ts){if(x!=null&&x.getSender()==snd){
      x.setDirection(allowsRemoteVideo()?RtpTransceiver.RtpTransceiverDirection.SEND_RECV:RtpTransceiver.RtpTransceiverDirection.SEND_ONLY);
     }}
    }
   }catch(Throwable e){cb.onLog("addTrack_video_error "+e.getClass().getSimpleName());}
  }
  if(allowsRemoteVideo()){
   for(RtpTransceiver x:ts){
    try{
     if(x==null)continue;
     MediaStreamTrack rt=x.getReceiver()==null?null:x.getReceiver().track();
     if(rt instanceof VideoTrack)attachRemoteVideo((VideoTrack)rt);
    }catch(Throwable ignored){}
   }
  }
 }

 // ---------- P6.2 远端视频渲染（Surface 由主界面进程经 MediaProvider 传入 :media） ----------
 private void attachRemoteVideo(final VideoTrack track){
  if(track==null||disposed||!allowsRemoteVideo())return;
  // onTrack 与 transceivers 扫描可能包装同一个 native 轨道：按 track id 去重，避免重复 addSink/双倍渲染。
  if(remoteVideoTrack!=null&&remoteSinkAttached&&remoteVideoSink!=null){
   String oldId=null,newId=null;
   try{oldId=remoteVideoTrack.id();}catch(Throwable ignored){}
   try{newId=track.id();}catch(Throwable ignored){}
   if(track==remoteVideoTrack||(oldId!=null&&oldId.equals(newId))){remoteVideoTrack=track;return;}
   try{remoteVideoTrack.removeSink(remoteVideoSink);}catch(Throwable ignored){}
   remoteSinkAttached=false;
  }
  remoteVideoTrack=track;
  remoteVideoFrames=0;remoteVideoLastFrameMs=0;remoteFirstFrameLogged=false;
  try{
   track.setEnabled(true);
   if(remoteVideoSink!=null){track.addSink(remoteVideoSink);remoteSinkAttached=true;}
   cb.onLog("remote_video_sink_attached id="+track.id()+" state="+track.state());
  }catch(Throwable e){cb.onLog("remote_video_sink_error "+e.getClass().getSimpleName());}
 }

 /** 主界面进程 SurfaceView 可用时传入 Surface；仅 VIDEO 模式生效。 */
 void setRemoteSurface(Surface s){
  if(!allowsRemoteVideo()||disposed||s==null)return;
  if(remoteSurface==s&&remoteSurfaceAttached)return;
  clearRemoteSurface();
  try{
   if(remoteRenderer==null&&eglBase!=null){
    remoteRenderer=new EglRenderer("P6RemoteVideo");
    remoteRenderer.init(eglBase.getEglBaseContext(),EglBase.CONFIG_PLAIN,new GlRectDrawer());
    remoteRenderer.setMirror(false);
   }
   if(remoteRenderer==null)return;
   remoteSurface=s;
   remoteRenderer.createEglSurface(s);
   remoteSurfaceAttached=true;
   cb.onLog("remote_surface_attached valid="+s.isValid()+" sink="+remoteSinkAttached+" link="+remoteVideoTrack);
  }catch(Throwable e){
   remoteSurface=null;remoteSurfaceAttached=false;
   cb.onLog("remote_surface_error "+e.getClass().getSimpleName()+" "+e.getMessage());
  }
 }

 /** SurfaceView 销毁/隐藏时释放 EGLSurface；不销毁远端轨道与 PeerConnection。 */
 void clearRemoteSurface(){
  boolean was=remoteSurfaceAttached;
  remoteSurfaceAttached=false;
  remoteSurface=null;
  if(remoteRenderer!=null){
   try{remoteRenderer.releaseEglSurface(()->{});}catch(Throwable ignored){}
  }
  if(was)cb.onLog("remote_surface_released");
 }

 void setPeerCameraEnabled(boolean enabled){
  peerCameraEnabled=enabled;
  cb.onLog("peer_camera "+(enabled?"on":"off"));
 }

 /** 当前 Transceiver 状态摘要（mid/kind/direction/currentDirection/sender track/receiver track）。 */
 private JSONArray transceiverDiag(){
  JSONArray arr=new JSONArray();
  if(pc==null)return arr;
  try{
   List<RtpTransceiver> list=transceiversRef!=null?transceiversRef:pc.getTransceivers();
   for(RtpTransceiver t:list){
    try{
     JSONObject o=new JSONObject();
     o.put("mid",t.getMid());
     o.put("kind",String.valueOf(t.getMediaType()));
     o.put("direction",String.valueOf(t.getDirection()));
     o.put("currentDirection",String.valueOf(t.getCurrentDirection()));
     o.put("stopped",t.isStopped());
     RtpSender snd=t.getSender();
     if(snd!=null){
      MediaStreamTrack st=snd.track();
      if(st!=null){
       o.put("senderKind",st.kind());
       o.put("senderEnabled",st.enabled());
       o.put("senderState",String.valueOf(st.state()));
       o.put("senderTrackId",st.id());
      }else o.put("senderTrack",JSONObject.NULL);
      try{o.put("senderStreams",new JSONArray(snd.getStreams()));}catch(Throwable ignored){}
     }
     try{
      MediaStreamTrack rt=t.getReceiver()==null?null:t.getReceiver().track();
      if(rt!=null){
       o.put("receiverKind",rt.kind());
       o.put("receiverEnabled",rt.enabled());
       o.put("receiverState",String.valueOf(rt.state()));
      }
     }catch(Throwable ignored){}
     arr.put(o);
    }catch(Throwable ignored){}
   }
  }catch(Throwable ignored){}
  return arr;
 }

 /** 解析 SDP 的 m-line 方向/msid/主编解码器/fmtp；不输出 ICE 凭据、候选地址或指纹。 */
 private static JSONObject sdpSummary(String sdp){
  JSONObject res=new JSONObject();
  JSONArray media=new JSONArray();
  try{
   if(sdp==null)return res;
   String[] lines=sdp.split("\r\n",-1);
   JSONObject cur=null;
   JSONArray curCodecs=null;
   String primaryPt=null,primaryCodec="",primaryFmtp="";
   for(String line:lines){
    if(line.startsWith("m=")){
     if(cur!=null){
      if(curCodecs!=null)cur.put("codecs",curCodecs);
      if(primaryCodec!=null&&!primaryCodec.isEmpty()){
       cur.put("primaryCodec",primaryCodec);
       if(primaryFmtp!=null&&!primaryFmtp.isEmpty())cur.put("primaryFmtp",primaryFmtp);
      }
      media.put(cur);
     }
     cur=new JSONObject();
     curCodecs=new JSONArray();
     primaryPt=null;primaryCodec="";primaryFmtp="";
     String[] p=line.split(" ");
     cur.put("kind",p.length>0?p[0].substring(2):"");
     cur.put("port",p.length>1?p[1]:"");
     cur.put("proto",p.length>2?p[2]:"");
     cur.put("direction","sendrecv");
     if(p.length>3){
      JSONArray pts=new JSONArray();
      for(int i=3;i<p.length;i++){
       pts.put(p[i]);
       if(primaryPt==null)primaryPt=p[i];
      }
      cur.put("payloadTypes",pts);
     }
    }else if(cur!=null){
     if(line.startsWith("a=mid:"))cur.put("mid",line.substring(6).trim());
     else if(line.startsWith("a=msid:"))cur.put("msid",line.substring(7).trim());
     else if(line.equals("a=sendrecv")||line.equals("a=sendonly")||line.equals("a=recvonly")||line.equals("a=inactive"))cur.put("direction",line.substring(2));
     else if(line.equals("a=rtcp-mux"))cur.put("rtcpMux",true);
     else if(line.startsWith("a=setup:"))cur.put("setup",line.substring(8).trim());
     else if(line.startsWith("a=rtpmap:")){
      String v=line.substring(9).trim();
      int sp=v.indexOf(' ');
      String pt=sp>0?v.substring(0,sp):"";
      String codec=sp>0?v.substring(sp+1):v;
      curCodecs.put(codec);
      if(primaryPt!=null&&primaryPt.equals(pt)&&primaryCodec.isEmpty())primaryCodec=codec;
     }else if(line.startsWith("a=fmtp:")){
      String v=line.substring(7).trim();
      int sp=v.indexOf(' ');
      if(sp>0){
       String pt=v.substring(0,sp);
       if(primaryPt!=null&&primaryPt.equals(pt))primaryFmtp=v.substring(sp+1);
      }
     }
    }
   }
   if(cur!=null){
    if(curCodecs!=null)cur.put("codecs",curCodecs);
    if(primaryCodec!=null&&!primaryCodec.isEmpty()){
     cur.put("primaryCodec",primaryCodec);
     if(primaryFmtp!=null&&!primaryFmtp.isEmpty())cur.put("primaryFmtp",primaryFmtp);
    }
    media.put(cur);
   }
   res.put("media",media);
  }catch(Throwable ignored){}
  return res;
 }

 private void createAndSendAnswer(){
  pc.createAnswer(new SdpObserver(){
   public void onCreateSuccess(SessionDescription sd){
    String munged=mungeAnswer(sd.description);
    SessionDescription local=new SessionDescription(SessionDescription.Type.ANSWER,munged);
    pc.setLocalDescription(new SdpObserver(){
     public void onCreateSuccess(SessionDescription s){}
     public void onSetSuccess(){
      answerSdp=munged;
      answerSeq++;
      if(answerReadyMs==0)answerReadyMs=System.currentTimeMillis();
      try{
       answerSdpSummary=sdpSummary(munged).toString();
       cb.onLog("sdp_answer "+answerSdpSummary);
       transceiverSummary=transceiverDiag().toString();
       cb.onLog("transceivers "+transceiverSummary);
      }catch(Throwable ignored){}
      cb.onLog("answer_ready chars="+munged.length());
      cb.onAnswer(munged);
      synchronized(remoteCandLock){remoteDescriptionSet=true;}
      flushPendingRemoteCandidates();
      // Answer 生效后应用当前档位的编码上限与最大帧率（不重建 PeerConnection）
      main.post(()->{if(!disposed)applyVideoSenderParams();});
     }
     public void onCreateFailure(String s){cb.onFailed("setLocal_failed:"+s);}
     public void onSetFailure(String s){cb.onFailed("setLocal_failed:"+s);}
    },local);
   }
   public void onSetSuccess(){}
   public void onCreateFailure(String s){cb.onFailed("createAnswer_failed:"+s);}
   public void onSetFailure(String s){}
  },new MediaConstraints());
 }

 /** Opus 语音参数：单声道偏好、~32kbps、FEC/DTX；不改动编解码实现。 */
 static String mungeAnswer(String sdp){
  try{
   Pattern rt=Pattern.compile("a=rtpmap:(\\d+) opus/48000/2");
   String[] lines=sdp.split("\r\n",-1);
   StringBuilder sb=new StringBuilder();
   boolean found=false;
   List<String> out=new ArrayList<>();
   for(String l:lines)out.add(l);
   for(int i=0;i<out.size();i++){
    Matcher m=rt.matcher(out.get(i));
    if(m.find()){
     found=true;
     String pt=m.group(1);
     String target="a=fmtp:"+pt+" ";
     int idx=-1;
     for(int j=0;j<out.size();j++){
      if(out.get(j).startsWith(target)){idx=j;break;}
     }
     String extra="maxaveragebitrate=32000;stereo=0;sprop-stereo=0;usedtx=1;useinbandfec=1";
     if(idx>=0){
      String cur=out.get(idx);
      out.set(idx,cur+(cur.endsWith(";")?"":";")+extra);
     }else{
      out.add(i+1,target+extra);
     }
     break;
    }
   }
   if(!found)return sdp;
   for(int i=0;i<out.size();i++){
    sb.append(out.get(i));
    if(i<out.size()-1)sb.append("\r\n");
   }
   return sb.toString();
  }catch(Throwable t){return sdp;}
 }

 void addRemoteCandidate(String mid,int mLineIndex,String candidate){
  if(pc==null||disposed||candidate==null)return;
  IceCandidate ic=new IceCandidate(mid==null?"0":mid,mLineIndex,candidate);
  remoteCandReceived++;
  boolean queue;
  synchronized(remoteCandLock){
   queue=!remoteDescriptionSet;
   if(queue)pendingRemoteCandidates.add(ic);
  }
  if(queue){
   remoteCandQueued++;
   cb.onLog("remote_candidate QUEUED #"+remoteCandReceived+" "+candBrief(candidate));
   JSONObject r=new JSONObject();
   try{r.put("at",System.currentTimeMillis());r.put("result","queued");r.put("candidate",candBrief(candidate));r.put("mid",mid);r.put("mLineIndex",mLineIndex);synchronized(remoteCandResults){if(remoteCandResults.size()<30)remoteCandResults.add(r);}}catch(Throwable ignored){}
   logIceDiag("remote_candidate");
   return;
  }
  applyRemoteCandidate(ic);
 }

 String remoteCandidateDiag(boolean includeLists){
  try{
   JSONObject o=new JSONObject();
   o.put("localRaw",localCandRaw);
   o.put("localAccepted",localCandAccepted);
   o.put("localRejected",localCandRejected);
   o.put("remoteReceived",remoteCandReceived);
   o.put("remoteQueued",remoteCandQueued);
   o.put("remoteAdded",remoteCandAdded);
   o.put("remoteFailed",remoteCandFailed);
   o.put("remotePending",pendingRemoteCandidates.size());
   o.put("gatheringState",String.valueOf(gatheringState));
   if(includeLists){
    JSONArray rej=new JSONArray();
    synchronized(candLock){for(String s:rejectedCandSamples)rej.put(s);}
    o.put("rejectedSamples",rej);
    JSONArray rr=new JSONArray();
    synchronized(remoteCandResults){for(JSONObject r:remoteCandResults)rr.put(r);}
    o.put("remoteResults",rr);
   }
   return o.toString();
  }catch(Throwable t){return "{}";}
 }

 String answerSdp(){return answerSdp;}
 int answerSeq(){return answerSeq;}

 JSONArray drainCandidates(){
  synchronized(candLock){
   // 不在此处清空：/intercom/poll 响应可能因 Tailnet 抖动丢失，浏览器按候选去重，
   // 保证本地候选可重复下发直至会话结束。
   JSONArray a=new JSONArray();
   for(JSONObject o:pendingCandidates)a.put(o);
   return a;
  }
 }

 void setMuted(boolean muted){
  try{
   if(audioTrack!=null)audioTrack.setEnabled(!muted);
   if(adm!=null)adm.setMicrophoneMute(muted);
  }catch(Throwable ignored){}
 }

 void setVideoEnabled(boolean enabled){
  userVideoEnabled=enabled;
  applyCameraState();
 }

 /** 网页画质选择：auto 或 manual+上限档位（1..4）。 */
 void setQualityMode(String mode,int tierParam){
  long now=System.currentTimeMillis();
  VideoAdaptPolicy.Decision d;
  if("fixed".equals(mode))d=adapt.setFixed(tierParam,now);
  else if("manual".equals(mode))d=adapt.setManual(tierParam,now);
  else d=adapt.setAuto(now);
  cb.onLog("quality_ui mode="+("fixed".equals(mode)?"fixed":("manual".equals(mode)?"manual":"auto"))+" selected="+tierParam+" -> tier="+d.tier+"("+VideoAdaptPolicy.label(d.tier)+") cap="+d.cap);
  applyAdaptiveDecision(d,"ui");
 }

 /** 浏览器上报冻结/丢包等远端指标（仅用于自适应降级判断，不保存媒体内容）。 */
 void updateBrowserMetrics(JSONObject diag){
  if(diag==null)return;
  try{
   JSONObject f=diag.optJSONObject("freeze");
   if(f!=null && f.has("count")){
    int c=f.optInt("count",-1);
    double total=f.optDouble("totalMs",0);
    if(c>=0){browserFreezeCount=c;browserFreezeTotalMs=total;}
   }
   JSONObject ib=diag.optJSONObject("inbound");
   JSONObject iv=ib==null?null:ib.optJSONObject("video");
   if(iv!=null){
    double lost=iv.optDouble("packetsLost",-1);
    double recv=iv.optDouble("packetsReceived",-1);
    if(lost>=0&&recv>=0&&(lost+recv)>0){
     browserLossFraction=Math.max(0,Math.min(1,lost/(lost+recv)));
    }
   }
  }catch(Throwable ignored){}
 }

 private void applyAdaptiveDecision(VideoAdaptPolicy.Decision d,String source){
  boolean changed=d.tier!=currentTier;
  boolean oldManual=qualityManual;
  int oldCap=qualityCap;
  boolean reasonChanged=!d.reason.equals(qualityReason);
  qualityManual=d.manual;qualityCap=d.cap;qualityReason=d.reason;
  if(changed){
   int old=currentTier;
   currentTier=d.tier;
   String vinfo="";
   try{
    synchronized(lastStats){
     JSONObject vv=lastStats.optJSONObject("video");
     vinfo=" avail="+lastStats.optDouble("availableOutgoingKbps",-1)+"kbps out="+(vv==null?-1:vv.optDouble("outKbps",-1))+"kbps rtt="+lastStats.optDouble("rttMs",-1)+"ms loss="+(vv==null?-1:vv.optDouble("remoteFractionLost",-1))+" qlim="+(vv==null?"":vv.optString("qualityLimitationReason",""))+" enc="+(vv==null?-1:vv.optDouble("avgEncodeMs",-1))+"ms temp="+lastStats.optDouble("batteryTempC",-1)+"C thermal="+lastStats.optInt("thermalStatus",-1)+" freeze="+browserFreezeCount+"/"+browserFreezeTotalMs+"ms";
    }
   }catch(Throwable ignored){}
   cb.onLog("video_quality tier="+currentTier+"("+VideoAdaptPolicy.label(currentTier)+") old="+old+" manual="+qualityManual+" cap="+qualityCap+" reason="+qualityReason+vinfo);
   applyCameraState();
   applyVideoSenderParams();
  }
  if(changed||reasonChanged||oldManual!=qualityManual||oldCap!=qualityCap||source.startsWith("ui")){
   cb.onQuality(currentTier,qualityManual,qualityCap,qualityReason);
  }
 }

 /** 应用当前档位到编码器（仅设置资源上限：maxBitrate/maxFramerate，不覆盖 WebRTC BWE/不设 minBitrate）。 */
 private void applyVideoSenderParams(){
  if(!allowsVideo()||pc==null||disposed||transceiversRef==null)return;
  if(VideoAdaptPolicy.isPaused(currentTier))return;
  try{
   for(RtpTransceiver t:transceiversRef){
    if(t==null||t.getMediaType()!=MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)continue;
    RtpSender snd=t.getSender();
    if(snd==null)continue;
    RtpParameters p=snd.getParameters();
    if(p==null||p.encodings==null||p.encodings.isEmpty())continue;
    RtpParameters.Encoding e=p.encodings.get(0);
    Integer maxBps=VideoAdaptPolicy.maxKbps(currentTier)*1000;
    Integer maxFps=VideoAdaptPolicy.fps(currentTier);
    e.maxBitrateBps=maxBps;
    e.maxFramerate=maxFps;
    // 分辨率/FPS/码率完全由应用层档位管理；关闭 WebRTC 内部适配，避免双控制环路导致输出分辨率偏离 16:9 档位
    p.degradationPreference=RtpParameters.DegradationPreference.DISABLED;
    boolean ok=snd.setParameters(p);
    String readback="?";
    try{RtpParameters after=snd.getParameters();readback=after==null?"null":String.valueOf(after.degradationPreference);}catch(Throwable ignored){}
    cb.onLog("video_sender_params tier="+currentTier+" maxKbps="+VideoAdaptPolicy.maxKbps(currentTier)+" maxFps="+maxFps+" degradePref=DISABLED readback="+readback+" ok="+ok);
   }
  }catch(Throwable e){cb.onLog("video_sender_params_error "+e.getClass().getSimpleName());}
 }

 private double readBatteryTempC(){
  try{
   Intent i=ctx.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
   if(i==null)return -1;
   int t=i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
   return t==Integer.MIN_VALUE?-1:t/10.0;
  }catch(Throwable ignored){return -1;}
 }
 private int readThermalStatus(){
  if(Build.VERSION.SDK_INT<29)return -1;
  try{
   PowerManager pm=(PowerManager)ctx.getSystemService(Context.POWER_SERVICE);
   return pm==null?-1:pm.getCurrentThermalStatus();
  }catch(Throwable ignored){return -1;}
 }

 private void applyCameraState(){
  if(!allowsVideo()||disposed||videoTrack==null||cameraCapturer==null)return;
  boolean qPaused=VideoAdaptPolicy.isPaused(currentTier);
  boolean shouldRun=userVideoEnabled&&!qPaused;
  try{
   videoTrack.setEnabled(shouldRun);
   if(shouldRun&&!cameraRunning){
    cameraStartReqMs=System.currentTimeMillis();
    cameraCapturer.startCapture(CAPTURE_WIDTH,CAPTURE_HEIGHT,CAPTURE_REQUEST_FPS);
    cameraRunning=true;
    cb.onLog("camera_resumed tier="+currentTier+" output="+VideoAdaptPolicy.width(currentTier)+"x"+VideoAdaptPolicy.height(currentTier)+"@"+VideoAdaptPolicy.fps(currentTier)+" capture="+CAPTURE_WIDTH+"x"+CAPTURE_HEIGHT+"@"+CAPTURE_REQUEST_FPS);
   }else if(shouldRun&&cameraRunning){
    // 固定原始采集；输出精确 16:9 缩放由帧回调按档位完成（不重启摄像头/不重建 PeerConnection/不改变取景范围）
    cb.onLog("camera_output_format "+VideoAdaptPolicy.width(currentTier)+"x"+VideoAdaptPolicy.height(currentTier)+"@"+VideoAdaptPolicy.fps(currentTier)+" tier="+currentTier+" scaler=framecallback");
   }else if(!shouldRun&&cameraRunning){
    cameraCapturer.stopCapture();
    cameraRunning=false;
    cb.onLog("camera_paused reason="+(qPaused?"quality_pause":"user_video_off"));
   }
  }catch(Throwable e){cb.onLog("camera_state_error "+e.getClass().getSimpleName());}
 }

 void requestStats(final Runnable done){
  if(pc==null||disposed){if(done!=null)done.run();return;}
  try{
   pc.getStats(new org.webrtc.RTCStatsCollectorCallback(){
    public void onStatsDelivered(final RTCStatsReport report){
     main.post(()->{
      if(disposed){if(done!=null)done.run();return;}
      try{parseStats(report);}catch(Throwable t){cb.onLog("stats_parse_error "+t.getClass().getSimpleName());}
      adaptVideo();
      if(done!=null)done.run();
     });
    }
   });
  }catch(Throwable t){if(done!=null)done.run();}
 }

 private static Object mem(RTCStats s,String k){return s==null?null:s.getMembers().get(k);}
 private static boolean has(RTCStats s,String k){return s!=null&&s.getMembers().containsKey(k)&&s.getMembers().get(k)!=null;}
 private static double num(RTCStats s,String k,double def){
  Object v=mem(s,k);
  if(v instanceof Number)return ((Number)v).doubleValue();
  return def;
 }
 private static long lng(RTCStats s,String k,long def){
  Object v=mem(s,k);
  if(v instanceof Number)return ((Number)v).longValue();
  return def;
 }
 private static String str(RTCStats s,String k){
  Object v=mem(s,k);return v==null?"":String.valueOf(v);
 }
 private static String kindOf(RTCStats s){
  String k=str(s,"kind");if(k.isEmpty())k=str(s,"mediaType");return k;
 }
 private static void putIfHas(JSONObject o,RTCStats s,String src,String dst){
  if(!has(s,src))return;
  try{
   Object v=mem(s,src);
   if(v instanceof Number){
    double d=((Number)v).doubleValue();
    if(Double.isNaN(d)||Double.isInfinite(d))return;
    if(v instanceof Integer||v instanceof Long)o.put(dst,((Number)v).longValue());else o.put(dst,d);
   }else if(v instanceof Boolean||v instanceof String)o.put(dst,v);
  }catch(Throwable ignored){}
 }
 private static JSONArray missingOf(RTCStats s,String... keys){
  JSONArray a=new JSONArray();
  if(s==null)return a;
  for(String k:keys)if(!has(s,k))a.put(k);
  return a;
 }
 private static String codecMime(Map<String,RTCStats> map,RTCStats s){
  if(s==null)return "";
  RTCStats c=map.get(str(s,"codecId"));return c==null?"":str(c,"mimeType");
 }
 private static String codecFmtp(Map<String,RTCStats> map,RTCStats s){
  if(s==null)return "";
  RTCStats c=map.get(str(s,"codecId"));return c==null?"":str(c,"sdpFmtpLine");
 }
 private static long safeRound(double v){return Math.round(v);}

 private void parseStats(RTCStatsReport report){
  try{
   JSONObject o=new JSONObject();
   Map<String,RTCStats> map=report.getStatsMap();
   double ts=report.getTimestampUs();
   long wallNow=System.currentTimeMillis();
   long monoNow=android.os.SystemClock.elapsedRealtime();
   RTCStats transport=null,selectedPair=null;
   String selectedPairId="";
   List<RTCStats> allPairs=new ArrayList<>();
   int statLocalCands=0,statRemoteCands=0;
   RTCStats outV=null,outA=null,inV=null,inA=null,remInV=null,remInA=null,msV=null,msA=null;
   for(RTCStats s:map.values()){
    String type=s.getType();
    if("transport".equals(type)){
     if(transport==null||(!str(s,"selectedCandidatePairId").isEmpty()&&str(transport,"selectedCandidatePairId").isEmpty()))transport=s;
     else if(!str(s,"selectedCandidatePairId").isEmpty()&&num(s,"bytesSent",0)>=num(transport,"bytesSent",0))transport=s;
    }else if("candidate-pair".equals(type)){
     allPairs.add(s);
    }else if("local-candidate".equals(type))statLocalCands++;
    else if("remote-candidate".equals(type))statRemoteCands++;
    else if("outbound-rtp".equals(type)){
     String kind=kindOf(s);
     if("video".equals(kind)){if(outV==null||num(s,"bytesSent",0)>=num(outV,"bytesSent",0))outV=s;}
     else if("audio".equals(kind)){if(outA==null||num(s,"bytesSent",0)>=num(outA,"bytesSent",0))outA=s;}
    }else if("inbound-rtp".equals(type)){
     String kind=kindOf(s);
     if("video".equals(kind)){if(inV==null||num(s,"bytesReceived",0)>=num(inV,"bytesReceived",0))inV=s;}
     else if("audio".equals(kind)){if(inA==null||num(s,"bytesReceived",0)>=num(inA,"bytesReceived",0))inA=s;}
    }else if("remote-inbound-rtp".equals(type)){
     String kind=kindOf(s);
     if("video".equals(kind))remInV=s;else if("audio".equals(kind))remInA=s;
    }else if("media-source".equals(type)){
     String kind=kindOf(s);
     if("video".equals(kind))msV=s;else if("audio".equals(kind))msA=s;
    }
   }
   if(transport!=null){
    selectedPairId=str(transport,"selectedCandidatePairId");
    if(!selectedPairId.isEmpty())selectedPair=map.get(selectedPairId);
    o.put("dtlsState",str(transport,"dtlsState"));
    if("connected".equalsIgnoreCase(str(transport,"dtlsState"))){
     if(dtlsConnectedMs==0)dtlsConnectedMs=wallNow;
     if(dtlsConnectedAtMs==0)dtlsConnectedAtMs=wallNow;
    }
    putIfHas(o,transport,"dtlsCipher","dtlsCipher");
    putIfHas(o,transport,"srtpCipher","srtpCipher");
    putIfHas(o,transport,"tlsVersion","tlsVersion");
    putIfHas(o,transport,"iceRole","iceRole");
    putIfHas(o,transport,"iceState","transportIceState");
    o.put("transportBytesSent",lng(transport,"bytesSent",0));
    o.put("transportBytesReceived",lng(transport,"bytesReceived",0));
    putIfHas(o,transport,"packetsSent","transportPacketsSent");
    putIfHas(o,transport,"packetsReceived","transportPacketsReceived");
    putIfHas(o,transport,"selectedCandidatePairChanges","selectedCandidatePairChanges");
   }
   if(selectedPair==null){
    for(RTCStats s:allPairs){
     String st=str(s,"state");
     boolean nominated=mem(s,"nominated") instanceof Boolean&&Boolean.TRUE.equals(mem(s,"nominated"));
     if("succeeded".equals(st)||nominated){selectedPair=s;selectedPairId=s.getId();if("succeeded".equals(st))break;}
    }
   }
   if(selectedPair!=null){
    if(selectedPairId.isEmpty())selectedPairId=selectedPair.getId();
    double rtt=num(selectedPair,"currentRoundTripTime",-1);
    double avail=num(selectedPair,"availableOutgoingBitrate",-1);
    if(rtt>=0)o.put("rttMs",Math.round(rtt*1000));
    if(avail>=0)o.put("availableOutgoingKbps",Math.round(avail/1000.0));
    String lc=str(selectedPair,"localCandidateId"),rc=str(selectedPair,"remoteCandidateId");
    RTCStats l=map.get(lc),r=map.get(rc);
    if(l!=null){
     o.put("localCandidateType",str(l,"candidateType"));o.put("protocol",str(l,"protocol"));
     o.put("localAddress",str(l,"address"));o.put("localPort",(int)num(l,"port",0));o.put("localCandidateId",lc);
     putIfHas(o,l,"networkType","localNetworkType");
    }
    if(r!=null){
     o.put("remoteCandidateType",str(r,"candidateType"));o.put("remoteAddress",str(r,"address"));o.put("remotePort",(int)num(r,"port",0));o.put("remoteCandidateId",rc);
    }
    o.put("pairState",str(selectedPair,"state"));
    o.put("pairNominated",Boolean.TRUE.equals(mem(selectedPair,"nominated")));
    o.put("selectedCandidatePairId",selectedPairId);
    o.put("requestsSent",lng(selectedPair,"requestsSent",0));
    o.put("requestsReceived",lng(selectedPair,"requestsReceived",0));
    o.put("responsesSent",lng(selectedPair,"responsesSent",0));
    o.put("responsesReceived",lng(selectedPair,"responsesReceived",0));
    o.put("consentRequestsSent",lng(selectedPair,"consentRequestsSent",0));
    o.put("pairBytesSent",lng(selectedPair,"bytesSent",0));
    o.put("pairBytesReceived",lng(selectedPair,"bytesReceived",0));
    o.put("totalRoundTripTime",num(selectedPair,"totalRoundTripTime",0));
    putIfHas(o,selectedPair,"packetsSent","pairPacketsSent");
    putIfHas(o,selectedPair,"packetsReceived","pairPacketsReceived");
    putIfHas(o,selectedPair,"availableOutgoingBitrate","availableOutgoingBitrate");
   }else{
    o.put("selectedCandidatePairId","");
   }
   o.put("pairCount",allPairs.size());
   JSONArray pairs=new JSONArray();
   for(RTCStats s:allPairs){
    if(pairs.length()>=16)break;
    JSONObject pj=new JSONObject();
    String id=s.getId();
    pj.put("id",id);
    pj.put("selected",id.equals(selectedPairId));
    pj.put("state",str(s,"state"));
    pj.put("nominated",Boolean.TRUE.equals(mem(s,"nominated")));
    pj.put("requestsSent",lng(s,"requestsSent",0));
    pj.put("requestsReceived",lng(s,"requestsReceived",0));
    pj.put("responsesSent",lng(s,"responsesSent",0));
    pj.put("responsesReceived",lng(s,"responsesReceived",0));
    pj.put("bytesSent",lng(s,"bytesSent",0));
    pj.put("bytesReceived",lng(s,"bytesReceived",0));
    pj.put("packetsSent",lng(s,"packetsSent",0));
    pj.put("packetsReceived",lng(s,"packetsReceived",0));
    RTCStats l=map.get(str(s,"localCandidateId")),r=map.get(str(s,"remoteCandidateId"));
    if(l!=null)pj.put("local",str(l,"candidateType")+"/"+str(l,"protocol")+"/"+str(l,"address")+":"+(int)num(l,"port",0));
    if(r!=null)pj.put("remote",str(r,"candidateType")+"/"+str(r,"protocol")+"/"+str(r,"address")+":"+(int)num(r,"port",0));
    double prtt=num(s,"currentRoundTripTime",-1);
    if(prtt>=0)pj.put("rttMs",Math.round(prtt*1000));
    pairs.put(pj);
   }
   o.put("pairs",pairs);
   o.put("statsLocalCandidateCount",statLocalCands);
   o.put("statsRemoteCandidateCount",statRemoteCands);

   double dtSec=(prevStatsTs>=0&&ts>prevStatsTs)?(ts-prevStatsTs)/1e6:0;

   JSONObject audio=new JSONObject();
   boolean audioExpected=allowsAudio();
   audio.put("expected",audioExpected);
   audio.put("audioRecordStarted",audioRecordStarted);
   audio.put("audioPlayoutStarted",audioPlayoutStarted);
   audio.put("playoutAllowed",playoutAllowed);
   audio.put("speakerMuted",speakerMuted);
   audio.put("audioFocusRequested",audioFocusRequested);
   audio.put("speakerMutedForView",!playoutAllowed);
   audio.put("localPlayoutDisabled",!playoutAllowed);
   audio.put("viewOnlySend",mode==MediaPolicy.Mode.VIEW);
   if(mode==MediaPolicy.Mode.VIEW)audio.put("note","VIEW 发送红米现场声音，不接收/不播放远端音频");
   else audio.put("note","VIDEO/VOICE 双向通话：红米采集发送并播放远端声音（仅用户主动发起期间）");
   if(!audioRecordError.isEmpty())audio.put("recordError",audioRecordError);
   if(!audioTrackError.isEmpty())audio.put("trackError",audioTrackError);
   if(audioTrack!=null){
    audio.put("trackEnabled",audioTrack.enabled());
    audio.put("trackState",String.valueOf(audioTrack.state()));
    audio.put("trackId",audioTrack.id());
   }
   if(audioManager!=null){
    try{
     audio.put("audioMode",audioManager.getMode());
     audio.put("speakerphoneOn",audioManager.isSpeakerphoneOn());
     audio.put("microphoneMute",audioManager.isMicrophoneMute());
    }catch(Throwable ignored){}
   }
   // 红米麦克风实际采集电平/能量（仅内存统计，不保存音频）
   audio.put("captureLevel",Math.round(micLevel*1000000)/1000000.0);
   audio.put("capturePeak",Math.round(micPeak*1000000)/1000000.0);
   audio.put("captureEnergy",Math.round(micEnergy*1000000)/1000000.0);
   audio.put("captureSamples",micSampleCount);
   try{audio.put("captureLevelDb",micLevel>0?Math.round(20*Math.log10(Math.max(1e-6,micLevel))*10)/10.0:-96.0);}catch(Throwable ignored){}
   if(outA!=null){
    audio.put("outRtpAvailable",true);
    double bytes=num(outA,"bytesSent",0);
    if(prevAudioBytes>=0&&prevStatsTs>=0&&ts>prevStatsTs){
     audio.put("outKbps",Math.round((bytes-prevAudioBytes)*8/((ts-prevStatsTs)/1e6)/1000.0));
    }
    prevAudioBytes=bytes;
    audio.put("bytesSent",(long)bytes);
    audio.put("outPackets",lng(outA,"packetsSent",0));
    putIfHas(audio,outA,"packetsSent","packetsSent");
    putIfHas(audio,outA,"audioLevel","outAudioLevel");
    putIfHas(audio,outA,"totalAudioEnergy","outAudioEnergy");
    putIfHas(audio,outA,"totalSampleDuration","outSampleDuration");
    putIfHas(audio,outA,"targetBitrate","targetBitrate");
    putIfHas(audio,outA,"encoderImplementation","encoderImplementation");
    putIfHas(audio,outA,"retransmittedPacketsSent","retransmittedPacketsSent");
    audio.put("codec",codecMime(map,outA));
    String fmtp=codecFmtp(map,outA);if(!fmtp.isEmpty())audio.put("codecFmtp",fmtp);
    audio.put("outUnavailable",missingOf(outA,"bytesSent","packetsSent","audioLevel","totalAudioEnergy","encoderImplementation"));
   }else audio.put("outRtpAvailable",false);
   if(inA!=null){
    audio.put("inRtpAvailable",true);
    double inBytes=num(inA,"bytesReceived",0);
    if(prevInAudioBytes>=0&&prevStatsTs>=0&&ts>prevStatsTs){
     audio.put("inKbps",Math.round((inBytes-prevInAudioBytes)*8/((ts-prevStatsTs)/1e6)/1000.0));
    }
    prevInAudioBytes=inBytes;
    long recvPkts=lng(inA,"packetsReceived",0);
    long lostPkts=lng(inA,"packetsLost",0);
    audio.put("inBytes",(long)inBytes);
    audio.put("inPackets",recvPkts);
    audio.put("packetsLost",lostPkts);
    if(recvPkts+lostPkts>0)audio.put("lossPct",Math.round(lostPkts*1000.0/(recvPkts+lostPkts))/10.0);
    audio.put("jitterMs",Math.round(num(inA,"jitter",0)*1000));
    double jbd=num(inA,"jitterBufferDelay",-1),jbe=num(inA,"jitterBufferEmittedCount",0);
    if(jbd>=0&&jbe>0)audio.put("jitterBufferMs",Math.round(jbd/jbe*1000));
    putIfHas(audio,inA,"jitterBufferDelay","jitterBufferDelay");
    putIfHas(audio,inA,"jitterBufferEmittedCount","jitterBufferEmittedCount");
    audio.put("concealedSamples",lng(inA,"concealedSamples",0));
    putIfHas(audio,inA,"audioLevel","inAudioLevel");
    putIfHas(audio,inA,"totalAudioEnergy","inAudioEnergy");
    putIfHas(audio,inA,"totalSamplesReceived","totalSamplesReceived");
    putIfHas(audio,inA,"decoderImplementation","decoderImplementation");
    putIfHas(audio,inA,"packetsDiscarded","packetsDiscarded");
    audio.put("codecIn",codecMime(map,inA));
   }else audio.put("inRtpAvailable",false);
   if(remInA!=null){
    putIfHas(audio,remInA,"fractionLost","remoteFractionLost");
    double fl=num(remInA,"fractionLost",-1);if(fl>=0)audio.put("remoteLossPct",Math.round(fl*1000)/10.0);
    putIfHas(audio,remInA,"packetsLost","remotePacketsLost");
    double rr=num(remInA,"roundTripTime",-1);if(rr>=0)audio.put("remoteRttMs",Math.round(rr*1000));
    double rj=num(remInA,"jitter",-1);if(rj>=0)audio.put("remoteJitterMs",Math.round(rj*1000));
   }
   audio.put("aecSoftware",true);
   audio.put("hardwareAecSupported",JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported());
   o.put("audio",audio);

   JSONObject video=new JSONObject();
   boolean videoExpected=allowsVideo();
   video.put("expected",videoExpected);
   video.put("remoteExpected",allowsRemoteVideo());
   video.put("peerCameraEnabled",peerCameraEnabled);
   long capFrames;int capW,capH;double capFps;long capAge;
   synchronized(capLock){
    capFrames=captureFrames;capW=captureLastW;capH=captureLastH;capFps=captureFps;
    capAge=capLastFrameAtMs>0?Math.max(0,monoNow-capLastFrameAtMs):-1;
   }
   video.put("userVideoEnabled",userVideoEnabled);
   video.put("cameraRunning",cameraRunning);
   video.put("cameraFirstFrame",captureFirstFrameLogged);
   video.put("captureFrames",capFrames);
   video.put("captureFps",Math.round(capFps*10)/10.0);
   if(capW>0){video.put("captureWidth",capW);video.put("captureHeight",capH);}
   if(capAge>=0)video.put("captureLastFrameAgeMs",capAge);
   if(scaleDisplayW>0){
    video.put("frameRotation",scaleRotation);
    video.put("displayFrameWidth",scaleDisplayW);
    video.put("displayFrameHeight",scaleDisplayH);
    video.put("scaleMode",scalePassthrough?"passthrough":"center_crop_16x9");
    video.put("scaleSource",scaleSourceW+"x"+scaleSourceH);
    video.put("scaleUpright",scaleUprightW+"x"+scaleUprightH);
    video.put("scaleCrop",scaleCropW+"x"+scaleCropH+"@"+scaleCropX+","+scaleCropY);
   }
   video.put("pausedByTier",currentTier>=3);
   if(!videoExpected)video.put("note","VOICE 模式不采集/不发送视频");
   // P6.2 远端（iPhone）视频接收统计与渲染状态
   long remoteFrames;int rw,rh,rrot;long rAge;
   remoteFrames=remoteVideoFrames;
   rw=remoteVideoWidth;rh=remoteVideoHeight;rrot=remoteVideoRotation;
   rAge=remoteVideoLastFrameMs>0?Math.max(0,monoNow-remoteVideoLastFrameMs):-1;
   video.put("remoteInRtpAvailable",false);
   video.put("remoteSurfaceAttached",remoteSurfaceAttached);
   video.put("remoteSinkAttached",remoteSinkAttached);
   video.put("remoteVideoFrames",remoteFrames);
   if(rw>0&&rh>0){video.put("remoteVideoWidth",rw);video.put("remoteVideoHeight",rh);video.put("remoteVideoRotation",rrot);}
   if(rAge>=0)video.put("remoteVideoLastFrameAgeMs",rAge);
   video.put("remoteVideoActive",allowsRemoteVideo()&&remoteFrames>0&&(rAge>=0&&rAge<3000));
   if(inV!=null){
    video.put("remoteInRtpAvailable",true);
    putIfHas(video,inV,"framesReceived","remoteFramesReceived");
    putIfHas(video,inV,"framesDecoded","remoteFramesDecoded");
    putIfHas(video,inV,"framesPerSecond","remoteFramesPerSecond");
    putIfHas(video,inV,"frameWidth","remoteFrameWidth");
    putIfHas(video,inV,"frameHeight","remoteFrameHeight");
    putIfHas(video,inV,"frameRotation","remoteFrameRotation");
    double ib=num(inV,"bytesReceived",0);
    video.put("remoteInBytes",(long)ib);
    putIfHas(video,inV,"packetsReceived","remoteInPackets");
    putIfHas(video,inV,"packetsLost","remoteInPacketsLost");
    double jbd=num(inV,"jitterBufferDelay",-1),jbe=num(inV,"jitterBufferEmittedCount",0);
    if(jbd>=0&&jbe>0)video.put("remoteJitterBufferMs",Math.round(jbd/jbe*1000));
    if(!(rw>0&&rh>0)){
     int iw=(int)num(inV,"frameWidth",0),ih=(int)num(inV,"frameHeight",0);
     if(iw>0&&ih>0){video.put("remoteVideoWidth",iw);video.put("remoteVideoHeight",ih);}
    }
   }
   if(remoteVideoTrack!=null){
    video.put("remoteTrackState",String.valueOf(remoteVideoTrack.state()));
    video.put("remoteTrackEnabled",remoteVideoTrack.enabled());
   }
   if(videoTrack!=null){
    video.put("trackEnabled",videoTrack.enabled());
    video.put("trackState",String.valueOf(videoTrack.state()));
    video.put("trackId",videoTrack.id());
   }
   if(outV!=null){
    video.put("outRtpAvailable",true);
    double bytes=num(outV,"bytesSent",0);
    if(prevVideoBytes>=0&&prevStatsTs>=0&&ts>prevStatsTs){
     video.put("outKbps",Math.round((bytes-prevVideoBytes)*8/((ts-prevStatsTs)/1e6)/1000.0));
    }
    prevVideoBytes=bytes;
    video.put("bytesSent",(long)bytes);
    putIfHas(video,outV,"packetsSent","packetsSent");
    putIfHas(video,outV,"framesCaptured","framesCaptured");
    putIfHas(video,outV,"framesEncoded","framesEncoded");
    putIfHas(video,outV,"framesSent","framesSent");
    putIfHas(video,outV,"keyFramesEncoded","keyFramesEncoded");
    if(firstPacketSentMs==0&&has(outV,"packetsSent")&&lng(outV,"packetsSent",0)>0)firstPacketSentMs=wallNow;
    if(firstEncodedMs==0&&has(outV,"framesEncoded")&&lng(outV,"framesEncoded",0)>0)firstEncodedMs=wallNow;
    if(firstKeyframeMs==0&&has(outV,"keyFramesEncoded")&&lng(outV,"keyFramesEncoded",0)>0)firstKeyframeMs=wallNow;
    if(firstFrameSentMs==0&&has(outV,"framesSent")&&lng(outV,"framesSent",0)>0)firstFrameSentMs=wallNow;
    putIfHas(video,outV,"framesPerSecond","framesPerSecond");
    putIfHas(video,outV,"frameWidth","frameWidth");
    putIfHas(video,outV,"frameHeight","frameHeight");
    putIfHas(video,outV,"qualityLimitationReason","qualityLimitationReason");
    putIfHas(video,outV,"qualityLimitationDurations","qualityLimitationDurations");
    putIfHas(video,outV,"encoderImplementation","encoderImplementation");
    putIfHas(video,outV,"retransmittedPacketsSent","retransmittedPacketsSent");
    putIfHas(video,outV,"headerBytesSent","headerBytesSent");
    putIfHas(video,outV,"nackCount","nackCount");
    putIfHas(video,outV,"pliCount","pliCount");
    putIfHas(video,outV,"firCount","firCount");
    putIfHas(video,outV,"totalEncodeTime","totalEncodeTime");
    double fe=num(outV,"framesEncoded",-1);
    double fs=num(outV,"framesSent",-1);
    if(fe>=0&&prevVideoFramesEncoded>=0&&dtSec>0)video.put("encodedFpsDelta",Math.round((fe-prevVideoFramesEncoded)/dtSec*10)/10.0);
    if(fs>=0&&prevVideoFramesSent>=0&&dtSec>0)video.put("sentFpsDelta",Math.round((fs-prevVideoFramesSent)/dtSec*10)/10.0);
    if(fe>=0)prevVideoFramesEncoded=fe;
    if(fs>=0)prevVideoFramesSent=fs;
    double tet=num(outV,"totalEncodeTime",-1);
    if(tet>=0&&fe>0)video.put("avgEncodeMs",Math.round(tet/fe*1000*100)/100.0);
    video.put("codec",codecMime(map,outV));
    String fmtp=codecFmtp(map,outV);if(!fmtp.isEmpty())video.put("codecFmtp",fmtp);
    video.put("outUnavailable",missingOf(outV,"framesCaptured","framesEncoded","framesSent","keyFramesEncoded","framesPerSecond","encoderImplementation"));
   }else video.put("outRtpAvailable",false);
   if(remInV!=null){
    double fl=num(remInV,"fractionLost",-1);
    if(fl>=0){video.put("remoteFractionLost",fl);video.put("lossPct",Math.round(fl*1000)/10.0);}
    putIfHas(video,remInV,"packetsLost","remotePacketsLost");
    double rr=num(remInV,"roundTripTime",-1);
    if(rr>=0)video.put("remoteRttMs",Math.round(rr*1000));
    double rj=num(remInV,"jitter",-1);
    if(rj>=0)video.put("remoteJitterMs",Math.round(rj*1000));
   }
   o.put("video",video);

   if(msV!=null||msA!=null){
    JSONObject ms=new JSONObject();
    if(msV!=null){
     putIfHas(ms,msV,"width","videoWidth");putIfHas(ms,msV,"height","videoHeight");
     putIfHas(ms,msV,"framesPerSecond","videoFps");putIfHas(ms,msV,"framesCaptured","videoFramesCaptured");
    }
    if(msA!=null){
     putIfHas(ms,msA,"audioLevel","audioLevel");putIfHas(ms,msA,"totalAudioEnergy","audioEnergy");
    }
    o.put("mediaSource",ms);
   }
   try{o.put("transceivers",new JSONArray(transceiverSummary));}catch(Throwable ignored){}
   try{
    JSONObject sd=new JSONObject();
    if(offerSdpSummary!=null&&!offerSdpSummary.isEmpty())sd.put("offer",new JSONObject(offerSdpSummary));
    if(answerSdpSummary!=null&&!answerSdpSummary.isEmpty())sd.put("answer",new JSONObject(answerSdpSummary));
    o.put("sdpDiag",sd);
   }catch(Throwable ignored){}
   o.put("iceState",String.valueOf(pc.iceConnectionState()));
   o.put("iceGatheringState",String.valueOf(pc.iceGatheringState()));
   o.put("connectionState",String.valueOf(pc.connectionState()));
   o.put("signalingState",String.valueOf(pc.signalingState()));
   try{o.put("candidateDiag",new JSONObject(remoteCandidateDiag(true)));}catch(Throwable ignored){}
   o.put("videoTier",currentTier);
   o.put("qualityTier",currentTier);
   o.put("qualityLabel",VideoAdaptPolicy.label(currentTier));
   o.put("qualityMode",adapt.manual()?"manual":"auto");
   o.put("qualityCap",adapt.cap());
   o.put("qualityReason",adapt.reason());
   o.put("qualityTargetKbps",VideoAdaptPolicy.isPaused(currentTier)?0:VideoAdaptPolicy.maxKbps(currentTier));
   o.put("qualityPaused",VideoAdaptPolicy.isPaused(currentTier));
   o.put("batteryTempC",readBatteryTempC());
   o.put("thermalStatus",readThermalStatus());
   o.put("browserFreezeCount",browserFreezeCount);
   o.put("browserFreezeTotalMs",browserFreezeTotalMs);
   o.put("timings",timingsJson(wallNow));
   if(!firstFrameLogDone&&firstFrameSentMs>0){
    firstFrameLogDone=true;
    cb.onLog("first_media_timing camera="+dur(createdMs,cameraStartedMs)+"ms capture="+dur(createdMs,firstCaptureMs)+"ms offer="+dur(createdMs,offerReceivedMs)+"ms answer="+dur(offerReceivedMs,answerReadyMs)+"ms ice="+dur(createdMs,iceConnectedMs)+"ms dtls="+dur(createdMs,dtlsConnectedMs)+"ms firstEncoded="+dur(createdMs,firstEncodedMs)+"ms firstKeyframe="+dur(createdMs,firstKeyframeMs)+"ms firstSent="+dur(createdMs,firstFrameSentMs)+"ms");
   }
   o.put("timestampMs",System.currentTimeMillis());
   synchronized(lastStats){
    for(java.util.Iterator<String> it=o.keys();it.hasNext();){String k=it.next();lastStats.put(k,o.get(k));}
    lastStats.put("timestampMs",System.currentTimeMillis());
   }
   prevStatsTs=ts;
   maybeLogStatsDiag(o);
  }catch(Throwable t){
   Log.e(TAG,"parseStats failed",t);
   StackTraceElement[] st=t.getStackTrace();
   cb.onLog("stats_error "+t.getClass().getSimpleName()+":"+t.getMessage()+(st.length>0?(" @"+st[0]):""));
  }
 }

 private static long dur(long from,long to){return (from<=0||to<=0||to<from)?-1:(to-from);}

 private JSONObject timingsJson(long now){
  JSONObject t=new JSONObject();
  try{
   t.put("createdAt",createdMs);
   t.put("now",now);
   t.put("sessionElapsedMs",dur(createdMs,now));
   t.put("cameraStartRequestedMs",cameraStartReqMs);
   t.put("cameraStartedMs",cameraStartedMs);
   t.put("firstCaptureFrameMs",firstCaptureMs);
   t.put("offerReceivedMs",offerReceivedMs);
   t.put("remoteDescriptionSetMs",remoteDescSetMs);
   t.put("answerReadyMs",answerReadyMs);
   t.put("firstLocalCandidateMs",firstLocalCandMs);
   t.put("firstRemoteCandidateMs",firstRemoteCandMs);
   t.put("iceConnectedMs",iceConnectedMs);
   t.put("dtlsConnectedMs",dtlsConnectedMs);
   t.put("firstEncodedMs",firstEncodedMs);
   t.put("firstKeyframeMs",firstKeyframeMs);
   t.put("firstFrameSentMs",firstFrameSentMs);
   t.put("firstPacketSentMs",firstPacketSentMs);
   t.put("sessionToCameraMs",dur(createdMs,cameraStartedMs));
   t.put("sessionToFirstCaptureMs",dur(createdMs,firstCaptureMs));
   t.put("offerToAnswerMs",dur(offerReceivedMs,answerReadyMs));
   t.put("sessionToIceMs",dur(createdMs,iceConnectedMs));
   t.put("sessionToDtlsMs",dur(createdMs,dtlsConnectedMs));
   t.put("sessionToFirstKeyframeMs",dur(createdMs,firstKeyframeMs));
   t.put("sessionToFirstSentMs",dur(createdMs,firstFrameSentMs));
   t.put("dtlsToFirstKeyframeMs",dur(dtlsConnectedMs,firstKeyframeMs));
  }catch(Throwable ignored){}
  return t;
 }

 private void maybeLogStatsDiag(JSONObject o){
  try{
   JSONObject v=o.optJSONObject("video"),a=o.optJSONObject("audio");
   String key=o.optString("iceState")+"|"+o.optString("connectionState")+"|"+o.optString("dtlsState")+"|"+o.optString("pairState")+"|"+o.optLong("requestsSent")+"|"+o.optLong("responsesReceived")+"|"+o.optString("selectedCandidatePairId")
    +"|"+(v==null?"":(v.optLong("captureFrames")/5+"|"+v.optLong("framesEncoded",-1)+"|"+v.optLong("framesSent",-1)+"|"+v.optBoolean("outRtpAvailable")))
    +"|"+(a==null?"":(a.optLong("outPackets")/10+"|"+a.optLong("inPackets")/10+"|"+a.optBoolean("outRtpAvailable")))
    +"|"+o.optInt("qualityTier",-1)+"|"+o.optString("qualityReason","")+"|"+o.optString("qualityMode","");
   long now=android.os.SystemClock.elapsedRealtime();
   if(key.equals(lastDiagKey)&&now-lastDiagLogMs<3000L)return;
   lastDiagKey=key;lastDiagLogMs=now;
   String fast=(o.optString("iceState")+"|"+o.optString("pairState")+"|"+o.optLong("requestsSent")+"|"+o.optLong("responsesReceived")+"|"+o.optString("selectedCandidatePairId"));
   cb.onLog("ice_stats gather="+o.optString("iceGatheringState")+" ice="+o.optString("iceState")+" conn="+o.optString("connectionState")
    +" role="+o.optString("iceRole")+" pair="+o.optString("pairState")+" nominated="+o.optBoolean("pairNominated",false)+" selected="+o.optString("selectedCandidatePairId")
    +" path="+o.optString("localCandidateType")+"/"+o.optString("protocol")+"->"+o.optString("remoteCandidateType")
    +" req="+o.optLong("requestsSent")+"/"+o.optLong("requestsReceived")+" resp="+o.optLong("responsesSent")+"/"+o.optLong("responsesReceived")
    +" rtt="+o.optLong("rttMs",-1)+"ms pairs="+o.optInt("pairCount"));
   if(v!=null||a!=null){
    StringBuilder sb=new StringBuilder("media_stats dtls=").append(o.optString("dtlsState","-"))
     .append(" quality=").append(o.optInt("qualityTier",-1)).append("/").append(o.optString("qualityLabel","-"))
     .append(" mode=").append(o.optString("qualityMode","-")).append(" cap=").append(o.optInt("qualityCap",-1))
     .append(" reason=").append(o.optString("qualityReason","-")).append(" temp=").append(o.optDouble("batteryTempC",-1))
     .append("C thermal=").append(o.optInt("thermalStatus",-1)).append(" avail=").append(o.optLong("availableOutgoingKbps",-1)).append("kbps");
    if(v!=null){
     sb.append(" capture=").append(v.optLong("captureFrames",0)).append("@").append(v.optDouble("captureFps",0))
      .append(" ").append(v.optInt("captureWidth",0)).append("x").append(v.optInt("captureHeight",0))
      .append(" age=").append(v.optLong("captureLastFrameAgeMs",-1)).append("ms")
      .append(" vOut=").append(v.optBoolean("outRtpAvailable",false))
      .append(" enc=").append(v.has("framesEncoded")?v.opt("framesEncoded"):"unavailable")
      .append(" sent=").append(v.has("framesSent")?v.opt("framesSent"):"unavailable")
      .append(" kf=").append(v.has("keyFramesEncoded")?v.opt("keyFramesEncoded"):"unavailable")
      .append(" fps=").append(v.has("framesPerSecond")?v.opt("framesPerSecond"):"unavailable")
      .append(" kbps=").append(v.has("outKbps")?v.opt("outKbps"):"unavailable")
      .append(" res=").append(v.optInt("frameWidth",0)).append("x").append(v.optInt("frameHeight",0))
      .append(" codec=").append(v.optString("codec","-")).append("/").append(v.optString("encoderImplementation","-"))
      .append(" qlim=").append(v.optString("qualityLimitationReason","-"));
    }
    if(a!=null){
     sb.append(" audio[rec=").append(a.optBoolean("audioRecordStarted",false)).append(" play=").append(a.optBoolean("audioPlayoutStarted",false))
      .append(" outPkts=").append(a.optLong("outPackets",0)).append(" outKbps=").append(a.has("outKbps")?a.opt("outKbps"):"unavailable")
      .append(" inPkts=").append(a.optLong("inPackets",0)).append(" inKbps=").append(a.has("inKbps")?a.opt("inKbps"):"unavailable")
      .append(" outEnergy=").append(a.has("outAudioEnergy")?a.opt("outAudioEnergy"):"unavailable")
      .append(" inEnergy=").append(a.has("inAudioEnergy")?a.opt("inAudioEnergy"):"unavailable")
      .append(" capLevel=").append(a.optDouble("captureLevel",0)).append(" capDb=").append(a.optDouble("captureLevelDb",-96))
      .append(" capEnergy=").append(a.optDouble("captureEnergy",0)).append(" capSamples=").append(a.optLong("captureSamples",0))
      .append(" play=").append(a.optBoolean("audioPlayoutStarted",false))
      .append(" mute=").append(a.optBoolean("speakerMutedForView",false)).append("]");
    }
    JSONArray tra=o.optJSONArray("transceivers");
    if(tra!=null&&tra.length()>0){
     sb.append(" tx=[");
     for(int i=0;i<tra.length();i++){
      JSONObject t=tra.optJSONObject(i);if(t==null)continue;
      if(i>0)sb.append(",");
      sb.append(t.optString("kind","").replace("MEDIA_TYPE_","")).append(":").append(t.optString("direction","")).append("/").append(t.optString("currentDirection",""))
       .append(":").append(t.has("senderKind")?"send":"nosend");
     }
     sb.append("]");
    }
    cb.onLog(sb.toString());
   }
  }catch(Throwable ignored){}
 }

 private long lastAdaptCallMs;
 boolean hasFirstFrameSent(){return !allowsVideo()||firstFrameSentMs>0;}

 private void adaptVideo(){
  if(!allowsVideo()||pc==null||disposed)return;
  long nowMs=System.currentTimeMillis();
  long mono=android.os.SystemClock.elapsedRealtime();
  if(dtlsConnectedAtMs==0)return;
  checkEncoderStall(nowMs,mono);
  if(disposed||pc==null)return;
  // 首帧发送前不做画质升降级，避免启动阶段高频统计改变自适应采样节奏
  if(userVideoEnabled&&!VideoAdaptPolicy.isPaused(currentTier)&&firstFrameSentMs==0)return;
  if(nowMs-lastAdaptCallMs<1000)return;
  lastAdaptCallMs=nowMs;
  VideoAdaptPolicy.Metrics m=new VideoAdaptPolicy.Metrics();
  synchronized(lastStats){
   try{
    m.availableKbps=lastStats.optDouble("availableOutgoingKbps",-1);
    m.rttMs=lastStats.optDouble("rttMs",-1);
    JSONObject v=lastStats.optJSONObject("video");
    if(v!=null){
     m.actualOutKbps=v.optDouble("outKbps",-1);
     m.lossFraction=v.optDouble("remoteFractionLost",-1);
     m.jitterMs=v.optDouble("remoteJitterMs",-1);
     m.avgEncodeMs=v.optDouble("avgEncodeMs",-1);
     m.qlim=v.optString("qualityLimitationReason","");
     if(m.rttMs<0)m.rttMs=v.optDouble("remoteRttMs",-1);
    }
   }catch(Throwable ignored){}
  }
  if(browserLossFraction>=0&&(m.lossFraction<0||browserLossFraction>m.lossFraction))m.lossFraction=browserLossFraction;
  m.batteryTempC=readBatteryTempC();
  m.thermalStatus=readThermalStatus();
  // 仅双向语音（VIDEO/VOICE）启用"极端弱网暂停视频保语音"；VIEW 现场声音为单向，沿用 P4.2 语义保持最低档画面不暂停
  m.audioActive=receivesRemoteAudio();
  int bc=browserFreezeCount;double bt=browserFreezeTotalMs;
  if(bc>=0&&lastBrowserFreezeCount<0){
   lastBrowserFreezeCount=bc;if(bt>=0)lastBrowserFreezeTotalMs=bt;
  }else if(bc>=0&&lastBrowserFreezeCount>=0&&bc>lastBrowserFreezeCount){
   m.newFreezeEvents=bc-lastBrowserFreezeCount;
   m.freezeDurationMs=(bt>=0&&lastBrowserFreezeTotalMs>=0)?Math.max(0,bt-lastBrowserFreezeTotalMs):0;
   lastBrowserFreezeCount=bc;if(bt>=0)lastBrowserFreezeTotalMs=bt;
  }
  checkEncoderStall(nowMs,mono);
  if(disposed||pc==null)return;
  VideoAdaptPolicy.Decision d=adapt.update(m,nowMs);
  synchronized(lastStats){
   try{
    lastStats.put("batteryTempC",m.batteryTempC);
    lastStats.put("thermalStatus",m.thermalStatus);
    lastStats.put("qualityMode",adapt.manual()?"manual":"auto");
    lastStats.put("qualityCap",adapt.cap());
    lastStats.put("qualityReason",adapt.reason());
    lastStats.put("qualityLabel",VideoAdaptPolicy.label(d.tier));
    lastStats.put("qualityPaused",VideoAdaptPolicy.isPaused(d.tier));
    lastStats.put("qualityTier",d.tier);
    lastStats.put("qualityTargetKbps",VideoAdaptPolicy.isPaused(d.tier)?0:VideoAdaptPolicy.maxKbps(d.tier));
    lastStats.put("browserFreezeCount",browserFreezeCount);
    lastStats.put("browserFreezeTotalMs",browserFreezeTotalMs);
   }catch(Throwable ignored){}
  }
  applyAdaptiveDecision(d,"stats");
 }

 /** H264 硬件编码初始化失败/持续无输出/编码停滞时触发失败，浏览器自动改用 VP8 软件编码重连。 */
 private void checkEncoderStall(long nowMs,long mono){
  if(!allowsVideo()||pc==null||disposed||codecStallReported)return;
  if(!userVideoEnabled||VideoAdaptPolicy.isPaused(currentTier))return;
  long dtlsAt=dtlsConnectedAtMs;
  if(dtlsAt==0||nowMs-dtlsAt<2500)return;
  JSONObject v=null;long cap=0;
  synchronized(lastStats){
   try{v=lastStats.optJSONObject("video");if(v!=null)cap=v.optLong("captureFrames",0);}catch(Throwable ignored){}
  }
  if(v==null||cap<10)return;
  String codec=v.optString("codec","");
  long fe=v.has("framesEncoded")?v.optLong("framesEncoded",-1):-1;
  if(fe>lastEncodeFrames){lastEncodeFrames=fe;lastEncodeProgressAtMs=mono;}
  if(lastEncodeProgressAtMs==0)lastEncodeProgressAtMs=mono;
  long stall=mono-lastEncodeProgressAtMs;
  if(VideoAdaptPolicy.shouldFallbackEncoder(codec,fe,cap,nowMs-dtlsAt,stall)){
   codecStallReported=true;
   cb.onLog("encoder_stall codec="+v.optString("codec")+" encoder="+v.optString("encoderImplementation")+" framesEncoded="+fe+" captureFrames="+cap+" stallMs="+stall+" sinceDtls="+(nowMs-dtlsAt));
   cb.onFailed("video_encode_stall");
  }
 }

 int qualityTier(){return currentTier;}
 boolean qualityManual(){return adapt.manual();}
 boolean qualityFixed(){return adapt.fixed();}
 int qualityCap(){return adapt.cap();}
 String qualityReason(){return adapt.reason();}

 JSONObject statsSnapshot(){
  JSONObject copy=new JSONObject();
  synchronized(lastStats){
   try{copy=new JSONObject(lastStats.toString());}catch(Throwable ignored){}
  }
  try{
   copy.put("videoTier",currentTier);
   copy.put("qualityTier",currentTier);
   copy.put("qualityLabel",VideoAdaptPolicy.label(currentTier));
   copy.put("qualityMode",adapt.manual()?"manual":"auto");
   copy.put("qualityCap",adapt.cap());
   copy.put("qualityReason",adapt.reason());
   copy.put("qualityPaused",VideoAdaptPolicy.isPaused(currentTier));
   copy.put("qualityTargetKbps",VideoAdaptPolicy.isPaused(currentTier)?0:VideoAdaptPolicy.maxKbps(currentTier));
  }catch(Throwable ignored){}
  return copy;
 }

 void stop(){
  if(disposed)return;
  logIceDiag("stop");
  disposed=true;
  cb.onLog("media release");
  clearRemoteSurface();
  try{
   if(remoteVideoTrack!=null&&remoteSinkAttached&&remoteVideoSink!=null)remoteVideoTrack.removeSink(remoteVideoSink);
  }catch(Throwable ignored){}
  remoteSinkAttached=false;remoteVideoTrack=null;remoteVideoSink=null;
  try{if(remoteRenderer!=null)remoteRenderer.release();}catch(Throwable ignored){}
  remoteRenderer=null;
  try{if(pc!=null){pc.close();pc.dispose();}}catch(Throwable ignored){}
  pc=null;transceiversRef=null;
  try{if(videoTrack!=null)videoTrack.dispose();}catch(Throwable ignored){}
  try{if(audioTrack!=null)audioTrack.dispose();}catch(Throwable ignored){}
  try{if(cameraCapturer!=null&&cameraRunning)cameraCapturer.stopCapture();}catch(Throwable ignored){}
  cameraRunning=false;
  try{if(videoCapturer!=null)videoCapturer.dispose();}catch(Throwable ignored){}
  videoCapturer=null;cameraCapturer=null;
  try{if(surfaceHelper!=null)surfaceHelper.dispose();}catch(Throwable ignored){}
  surfaceHelper=null;
  try{if(videoSource!=null)videoSource.dispose();}catch(Throwable ignored){}
  videoSource=null;videoTrack=null;
  try{if(audioSource!=null)audioSource.dispose();}catch(Throwable ignored){}
  audioSource=null;audioTrack=null;
  try{if(adm!=null)adm.release();}catch(Throwable ignored){}
  adm=null;
  try{if(factory!=null)factory.dispose();}catch(Throwable ignored){}
  factory=null;
  try{if(eglBase!=null)eglBase.release();}catch(Throwable ignored){}
  eglBase=null;
  try{
   if(audioManager!=null){
    if(audioFocusRequested&&audioFocusRequest!=null){
     try{audioManager.abandonAudioFocusRequest(audioFocusRequest);}catch(Throwable ignored){}
     audioFocusRequested=false;audioFocusRequest=null;
    }
    if(playoutAllowed){
     try{audioManager.setSpeakerphoneOn(false);}catch(Throwable ignored){}
    }
    audioManager.setSpeakerphoneOn(savedSpeaker);
    if(savedAudioMode>=0)audioManager.setMode(savedAudioMode);
    audioManager=null;
   }
  }catch(Throwable ignored){}
 }
}
