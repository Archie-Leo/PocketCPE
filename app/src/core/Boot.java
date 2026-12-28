package io.github.archieleo.pocketcpe;
import android.content.*;
public class Boot extends BroadcastReceiver {
 public void onReceive(Context c,Intent i){c.startForegroundService(new Intent(c,Guard.class).setAction(i.getAction()));}
}
