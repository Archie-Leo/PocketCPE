package android.net;
public class ConnectivityManager {
 public NetworkInfo getActiveNetworkInfo(){return null;}
 public Network[] getAllNetworks(){return new Network[0];}
 public LinkProperties getLinkProperties(Network n){return null;}
 public NetworkCapabilities getNetworkCapabilities(Network n){return null;}
 public boolean bindProcessToNetwork(Network n){return false;}
 public static class NetworkCallback {
  public void onAvailable(Network n){}
  public void onLost(Network n){}
  public void onCapabilitiesChanged(Network n,NetworkCapabilities c){}
  public void onLinkPropertiesChanged(Network n,LinkProperties lp){}
 }
 public void registerNetworkCallback(NetworkRequest r,NetworkCallback c){}
 public void unregisterNetworkCallback(NetworkCallback c){}
 public static class OnStartTetheringCallback {public void onTetheringStarted(){} public void onTetheringFailed(){}}
 public void startTethering(int type,boolean ui,OnStartTetheringCallback cb){}
}
