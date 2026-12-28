package io.github.archieleo.pocketcpe;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.ConnectivityManager.NetworkCallback;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import org.webrtc.NetworkChangeDetector;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义 WebRTC 网络检测器（运行于 :media）：
 * 本机 Android 13 的 ConnectivityManager.getNetworkInfo(Network) 返回 DISCONNECTED，
 * 导致 WebRTC 125 自带 NetworkMonitorAutoDetect 无法生成任何网络候选；
 * 这里直接用 NetworkCapabilities/LinkProperties 枚举 Tailscale VPN 接口 (tun1, 100.64/10)，
 * 只向 WebRTC 暴露 Tailnet 网络，避免媒体流绑定蜂窝/局域网接口。
 */
final class TailnetNetworkDetector implements NetworkChangeDetector {
 private final Context ctx;
 private final Observer observer;
 private final ConnectivityManager cm;
 private final Map<Long,NetworkInformation> active=new HashMap<>();
 private final Map<Long,String> fingerprints=new HashMap<>();
 private NetworkCallback callback;
 private ConnectionType current=ConnectionType.CONNECTION_NONE;

 TailnetNetworkDetector(Context c,Observer o){
  ctx=c.getApplicationContext();
  observer=o;
  cm=(ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
  callback=new NetworkCallback(){
   public void onAvailable(Network n){update(n);}
   public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){update(n);}
   public void onLinkPropertiesChanged(Network n,LinkProperties lp){update(n);}
   public void onLost(Network n){onNetworkLost(n);}
  };
  try{
   NetworkRequest req=new NetworkRequest.Builder()
    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    .build();
   cm.registerNetworkCallback(req,callback);
  }catch(Throwable t){
   android.util.Log.w("PocketCPE-NetDet","registerNetworkCallback failed: "+t);
  }
  android.util.Log.i("PocketCPE-NetDet","detector created");
 }

 private static String fingerprint(NetworkInformation info){
  StringBuilder sb=new StringBuilder();
  sb.append(info.name).append('|').append(info.type).append('|').append(info.underlyingTypeForVpn).append('|').append(info.handle);
  if(info.ipAddresses!=null){
   for(IPAddress ip:info.ipAddresses){
    if(ip==null||ip.address==null)continue;
    sb.append('|');
    for(byte b:ip.address)sb.append(String.format("%02x",b&0xff));
   }
  }
  return sb.toString();
 }

 private void update(Network n){
  if(n==null)return;
  NetworkInformation info=toInfo(n);
  if(info==null)return;
  String fp=fingerprint(info);
  boolean changed;
  synchronized(active){
   String old=fingerprints.get(info.handle);
   changed=!fp.equals(old)||!active.containsKey(info.handle);
   if(changed){active.put(info.handle,info);fingerprints.put(info.handle,fp);}
  }
  if(!changed)return;
  android.util.Log.i("PocketCPE-NetDet","update "+n+" info="+info.name+" type="+info.type+" ips=["+ipText(info.ipAddresses)+"] handle="+info.handle);
  try{observer.onNetworkConnect(info);}catch(Throwable ignored){}
  refreshType();
 }

 private void onNetworkLost(Network n){
  if(n==null)return;
  long h=n.getNetworkHandle();
  boolean removed;
  synchronized(active){removed=active.remove(h)!=null;fingerprints.remove(h);}
  if(removed){try{observer.onNetworkDisconnect(h);}catch(Throwable ignored){}}
  refreshType();
 }

 private void refreshType(){
  ConnectionType t;
  synchronized(active){t=active.isEmpty()?ConnectionType.CONNECTION_NONE:ConnectionType.CONNECTION_VPN;}
  if(t!=current){
   current=t;
   try{observer.onConnectionTypeChanged(t);}catch(Throwable ignored){}
  }
 }

 private NetworkInformation toInfo(Network n){
  try{
   NetworkCapabilities caps=cm.getNetworkCapabilities(n);
   if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    ||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))return null;
   LinkProperties lp=cm.getLinkProperties(n);
   if(lp==null)return null;
   String iface=lp.getInterfaceName();
   if(iface==null||iface.isEmpty())return null;
   List<IPAddress> ips=new ArrayList<>();
   for(LinkAddress la:lp.getLinkAddresses()){
    InetAddress a=la.getAddress();
    if(a==null)continue;
    byte[] b=a.getAddress();
    if(b==null)continue;
    boolean tailV4=b.length==4&&(b[0]&0xff)==100&&((b[1]&0xff)&0xc0)==64;
    boolean tailV6=b.length==16&&(b[0]&0xff)==0xfd&&(b[1]&0xff)==0x7a;
    if(tailV4||tailV6)ips.add(new IPAddress(b));
   }
   if(ips.isEmpty())return null;
   // 以 ETHERNET 类型上报，避免原生层对 VPN 类型的特殊过滤；底层仍只枚举 Tailscale tun 接口
   // 不使用 "tun*" 接口名，避免 WebRTC 原生层按 VPN 接口名过滤；实际绑定使用 Tailnet 网络句柄。
   return new NetworkInformation(iface,ConnectionType.CONNECTION_ETHERNET,ConnectionType.CONNECTION_NONE,
    n.getNetworkHandle(),ips.toArray(new IPAddress[0]));
  }catch(Throwable t){
   android.util.Log.w("PocketCPE-NetDet","toInfo failed: "+t);
   return null;
  }
 }

 @Override public ConnectionType getCurrentConnectionType(){return current;}
 @Override public boolean supportNetworkCallback(){
  // 返回 false：让 WebRTC 使用普通 bind(100.x) 而不是 Android setsocknetwork；
  // 否则 socket 以 0.0.0.0 绑定并依赖默认网络本地地址，Tailnet VPN 无默认路由时会得到 0.0.0.0。
  return false;
 }
 private static String ipText(IPAddress[] ips){
  if(ips==null)return "";
  StringBuilder sb=new StringBuilder();
  for(IPAddress ip:ips){
   if(ip==null||ip.address==null)continue;
   if(sb.length()>0)sb.append(',');
   try{sb.append(InetAddress.getByAddress(ip.address).getHostAddress());}catch(Throwable ignored){}
  }
  return sb.toString();
 }

 @Override public List<NetworkInformation> getActiveNetworkList(){
  List<NetworkInformation> l;
  synchronized(active){l=new ArrayList<>(active.values());}
  StringBuilder sb=new StringBuilder();
  for(NetworkInformation i:l)sb.append(i.name).append('[').append(i.type).append(' ').append(ipText(i.ipAddresses)).append("] ");
  android.util.Log.i("PocketCPE-NetDet","getActiveNetworkList size="+l.size()+" "+sb);
  return l;
 }
 @Override public void destroy(){
  try{cm.unregisterNetworkCallback(callback);}catch(Throwable ignored){}
  synchronized(active){active.clear();fingerprints.clear();}
  current=ConnectionType.CONNECTION_NONE;
 }
}
