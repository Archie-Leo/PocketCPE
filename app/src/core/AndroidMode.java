package io.github.archieleo.pocketcpe;
import android.content.*;
import android.content.pm.PackageManager;
public final class AndroidMode {
 private final SharedPreferences prefs;
 final ModePolicy policy;
 /** 预留能力：全部默认关闭，未验证硬件能力不启用。 */
 final ModeExtensions.Registry extensions=new ModeExtensions.Registry();
 AndroidMode(Context c){
  Context d=c.createDeviceProtectedStorageContext();prefs=d.getSharedPreferences("cpe_mode",0);
  ModePolicy.Store s=new ModePolicy.Store(){public boolean getBoolean(String k,boolean def){return prefs.getBoolean(k,def);}public boolean putBoolean(String k,boolean v){return prefs.edit().putBoolean(k,v).commit();}};
  ModePolicy.Settings a=new ModePolicy.Settings(){
   public boolean canRead(){return c.checkSelfPermission("android.permission.READ_SYNC_SETTINGS")==PackageManager.PERMISSION_GRANTED;}
   public boolean canWrite(){return c.checkSelfPermission("android.permission.WRITE_SYNC_SETTINGS")==PackageManager.PERMISSION_GRANTED;}
   public boolean getSync(){return ContentResolver.getMasterSyncAutomatically();}
   public void setSync(boolean v){ContentResolver.setMasterSyncAutomatically(v);}
  };
  policy=new ModePolicy(s,a);
 }
 boolean active(){return prefs.getBoolean("active",false);}
 boolean snapshotPending(){return policy.snapshotPending();}
}
