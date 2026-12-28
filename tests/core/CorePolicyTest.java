package io.github.archieleo.pocketcpe;

/** P3.3 纯逻辑测试：网络分级策略、面板安全、核心显示设置、可配置亮度、物理熄屏能力。 */
public class CorePolicyTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static void eq(Object a,Object b){if(!String.valueOf(a).equals(String.valueOf(b)))throw new AssertionError(a+" != "+b);}

 public static void main(String[] a){
  // 网络守护：单点失败不判离线，连续失败达到阈值才离线
  check(NetGuardPolicy.internetAvailable(true,9));
  check(NetGuardPolicy.internetAvailable(false,0));
  check(NetGuardPolicy.internetAvailable(false,1));
  check(!NetGuardPolicy.internetAvailable(false,2));
  check(!NetGuardPolicy.internetAvailable(false,5));
  eq(NetGuardPolicy.PROBE_INTERVAL_MS,60000L);
  check(NetGuardPolicy.ENDPOINTS.length>=2);
  eq(NetGuardPolicy.probeInterval(true),60000L);
  eq(NetGuardPolicy.probeInterval(false),60000L);

  // 热点恢复冷却与用户意愿
  check(!NetGuardPolicy.canRestartHotspot(true,11,100000L,0L));
  check(!NetGuardPolicy.canRestartHotspot(false,13,100000L,0L));
  check(!NetGuardPolicy.canRestartHotspot(false,12,100000L,0L));
  check(NetGuardPolicy.canRestartHotspot(false,11,100000L,0L));
  check(!NetGuardPolicy.canRestartHotspot(false,11,100000L+29999L,100000L));
  check(NetGuardPolicy.canRestartHotspot(false,11,100000L+30000L,100000L));
  eq(NetGuardPolicy.cooldownRemaining(100000L+10000L,100000L),20000L);
  eq(NetGuardPolicy.cooldownRemaining(100000L+40000L,100000L),0L);
  eq(NetGuardPolicy.recoveryTier(true,true,true),0);
  eq(NetGuardPolicy.recoveryTier(true,true,false),1);
  eq(NetGuardPolicy.recoveryTier(false,true,true),2);
  eq(NetGuardPolicy.recoveryTier(false,false,false),3);
  eq(NetGuardPolicy.overall(true,true,true,true),NetGuardPolicy.Overall.OK);
  eq(NetGuardPolicy.overall(true,true,true,false),NetGuardPolicy.Overall.DEGRADED);
  eq(NetGuardPolicy.overall(false,false,false,false),NetGuardPolicy.Overall.DOWN);

  // 面板安全
  check(PanelSecurity.hostAllowed("100.64.0.10:8787","100.64.0.10:8787"));
  check(!PanelSecurity.hostAllowed("192.168.1.2:8787","100.64.0.10:8787"));
  check(!PanelSecurity.hostAllowed(null,"100.64.0.10:8787"));
  check(PanelSecurity.postAllowed("1","http://100.64.0.10:8787","100.64.0.10:8787"));
  check(!PanelSecurity.postAllowed(null,"http://100.64.0.10:8787","100.64.0.10:8787"));
  check(!PanelSecurity.postAllowed("1","http://evil.example","100.64.0.10:8787"));
  check(!PanelSecurity.postAllowed("1","https://100.64.0.10:8787","100.64.0.10:8787"));
  // 可选域名 Host/Origin 白名单（示例占位域名，仅显式配置的主机名，不接受任意子域/主机）
  check(PanelSecurity.hostAllowed("cpe.example.org:8787","100.64.0.10:8787","cpe.example.org:8787","cpe.example.org"));
  check(PanelSecurity.hostAllowed("CPE.example.org:8787","100.64.0.10:8787","cpe.example.org:8787","cpe.example.org"));
  check(!PanelSecurity.hostAllowed("evil.cpe.example.org:8787","100.64.0.10:8787","cpe.example.org:8787","cpe.example.org"));
  check(PanelSecurity.postAllowed("1","https://cpe.example.org:8787","100.64.0.10:8787",true,"cpe.example.org:8787","cpe.example.org"));
  check(!PanelSecurity.postAllowed("1","http://cpe.example.org:8787","100.64.0.10:8787",true,"cpe.example.org:8787","cpe.example.org"));
  check(!PanelSecurity.postAllowed("1","https://cpe.example.org:8787","100.64.0.10:8787",false,"cpe.example.org:8787","cpe.example.org"));
  check(!PanelSecurity.postAllowed("1","https://cpe.example.org.evil.example:8787","100.64.0.10:8787",true,"cpe.example.org:8787","cpe.example.org"));
  check(PanelSecurity.isGet("GET /status HTTP/1.1"));
  check(PanelSecurity.isPost("POST /mode HTTP/1.1"));
  check(PanelSecurity.pathIn("GET /diagnostics HTTP/1.1","/","/status","/logs","/diagnostics"));
  check(!PanelSecurity.pathIn("GET /etc/passwd HTTP/1.1","/","/status"));

  // 核心显示设置
  CoreSettings cs=new CoreSettings();
  eq(cs.screenMode,PowerPolicy.ScreenMode.TIMED);
  check(cs.setScreenMode("ON_DEMAND")&&!cs.setScreenMode("ON_DEMAND"));
  check(cs.setNight(true)&&!cs.setNight(true));
  check(cs.setBrightness(0.5f,0.2f)&&cs.dayBrightness==0.5f&&cs.nightBrightness==0.2f);
  cs.setBrightness(-1f,5f);
  check(cs.dayBrightness==0f&&cs.nightBrightness==1f);
  cs.setBrightness(Float.NaN,0.3f);
  check(cs.dayBrightness==0f&&cs.nightBrightness==0.3f);
  check(!cs.setScreenMode("bogus"));
  CoreSettings cp=cs.copy();check(cp!=cs&&cp.dayBrightness==cs.dayBrightness&&cp.screenMode==cs.screenMode);

  // 可配置亮度（默认与旧值一致；越界夹取）
  check(PowerPolicy.windowBrightness(true,false,false,0,0.5f,0.2f)==0.8f);
  check(PowerPolicy.windowBrightness(true,false,true,0,0.5f,0.2f)==0.5f);
  check(PowerPolicy.windowBrightness(true,false,false,PowerPolicy.BOOST_MS,0.5f,0.2f)==0.5f);
  check(PowerPolicy.windowBrightness(true,false,false,0,0.9f,0.2f)==1f);
  check(PowerPolicy.windowBrightness(false,false,false,0,0.5f,0.2f)==PowerPolicy.SYSTEM_DEFAULT);
  check(PowerPolicy.windowBrightness(true,true,false,0,0.5f,0.2f)==0f);
  check(!PowerPolicy.physicalScreenOffSupported(false));
  check(PowerPolicy.physicalScreenOffSupported(true));
  System.out.println("PASS net guard thresholds/cooldown/user-off, panel security, core settings, configurable brightness, screen-off capability");
 }
}
