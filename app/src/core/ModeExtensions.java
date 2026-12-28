package io.github.archieleo.pocketcpe;

/**
 * CPE 模式扩展能力接口（预留）。
 * 后台应用管理、无线模块管理、硬件刷新率、充电策略均属于未在本机验证的能力，
 * 默认全部不支持，必须在实机确认驱动/权限/副作用后才可启用。
 */
public final class ModeExtensions {
 private ModeExtensions(){}

 public interface Extension {
  String id();
  boolean supported();
 }

 /** 后台应用管理：CPE 模式限制非必要后台应用，退出时恢复。 */
 public interface BackgroundApps extends Extension {
  boolean restrict();
  boolean restore();
 }

 /** 无线模块管理：按需关闭未使用的无线模块，退出时恢复。 */
 public interface WirelessModules extends Extension {
  boolean disableUnused();
  boolean restore();
 }

 /** 硬件刷新率接口：例如降低面板刷新率，未验证前不调用。 */
 public interface DisplayRefresh extends Extension {
  boolean lower();
  boolean restore();
 }

 /** 充电策略接口：与 BatteryPolicy 占位一致，不读写任何充电节点。 */
 public interface ChargingControl extends Extension {
  BatteryPolicy.Decision evaluate(BatteryPolicy.Reading state,int resume,int stop);
 }

 /** 默认关闭实现：所有操作拒绝并保持系统原状。 */
 public static final class Unsupported implements BackgroundApps,WirelessModules,DisplayRefresh,ChargingControl {
  private final String id;
  public Unsupported(String id){this.id=id;}
  public String id(){return id;}
  public boolean supported(){return false;}
  public boolean restrict(){return false;}
  public boolean disableUnused(){return false;}
  public boolean lower(){return false;}
  public boolean restore(){return false;}
  public BatteryPolicy.Decision evaluate(BatteryPolicy.Reading s,int r,int t){return new BatteryPolicy.Decision(false,"未验证能力，默认不启用");}
 }

 /** 能力注册表：默认全部为不支持，后续按设备能力检测结果替换实现。 */
 public static final class Registry {
  public final BackgroundApps backgroundApps=new Unsupported("background_apps");
  public final WirelessModules wirelessModules=new Unsupported("wireless_modules");
  public final DisplayRefresh displayRefresh=new Unsupported("display_refresh");
  public final ChargingControl chargingControl=new Unsupported("charging_control");
  public boolean anySupported(){
   return backgroundApps.supported()||wirelessModules.supported()||displayRefresh.supported()||chargingControl.supported();
  }
 }
}
