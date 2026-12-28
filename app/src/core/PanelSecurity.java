package io.github.archieleo.pocketcpe;

import java.util.Locale;

/** 远程管理控制接口的安全校验（纯 Java，可电脑端测试）。 */
public final class PanelSecurity {
 private PanelSecurity(){}
 /** 仅接受绑定 Tailnet 地址对应的 Host 头。 */
 public static boolean hostAllowed(String hostHeader,String boundHost){
  return hostAllowed(hostHeader,boundHost,new String[0]);
 }
 /** 仅接受绑定 Tailnet 地址或显式配置的 MagicDNS/DDNS 主机名对应的 Host 头。 */
 public static boolean hostAllowed(String hostHeader,String boundHost,String... extraHosts){
  if(hostHeader==null||boundHost==null)return false;
  String h=hostHeader.trim().toLowerCase(Locale.ROOT);
  if(h.equals(boundHost.toLowerCase(Locale.ROOT)))return true;
  if(extraHosts!=null){
   for(String e:extraHosts){
    if(e!=null&&!e.isEmpty()&&h.equals(e.toLowerCase(Locale.ROOT)))return true;
   }
  }
  return false;
 }
 /** POST 必须同时带 X-CPE-Action:1 与同源 Origin，降低跨站请求风险。 */
 public static boolean postAllowed(String actionHeader,String originHeader,String boundHost){
  return postAllowed(actionHeader,originHeader,boundHost,false,new String[0]);
 }
 /** TLS 模式下同源 Origin 为 https://host；仍严格校验 Host 与自定义头。 */
 public static boolean postAllowed(String actionHeader,String originHeader,String boundHost,boolean https){
  return postAllowed(actionHeader,originHeader,boundHost,https,new String[0]);
 }
 /** 允许绑定 Tailnet 地址及显式配置的额外主机名（如 DDNS 域名）的同源 Origin。 */
 public static boolean postAllowed(String actionHeader,String originHeader,String boundHost,boolean https,String... extraHosts){
  if(!"1".equals(actionHeader)||boundHost==null||originHeader==null)return false;
  String o=originHeader.trim().toLowerCase(Locale.ROOT);
  String b=boundHost.toLowerCase(Locale.ROOT);
  if(("http://"+b).equals(o))return true;
  if(https&&("https://"+b).equals(o))return true;
  if(extraHosts!=null){
   for(String e:extraHosts){
    if(e==null||e.isEmpty())continue;
    String x=e.toLowerCase(Locale.ROOT);
    if(!https&&("http://"+x).equals(o))return true;
    if(https&&("https://"+x).equals(o))return true;
   }
  }
  return false;
 }
 public static boolean actionHeaderAllowed(String actionHeader){
  return "1".equals(actionHeader);
 }
 public static boolean isPost(String requestLine){
  return requestLine!=null&&requestLine.startsWith("POST ");
 }
 public static boolean isGet(String requestLine){
  return requestLine!=null&&requestLine.startsWith("GET ");
 }
 public static boolean pathIn(String requestLine,String... allowed){
  if(requestLine==null)return false;
  String[] p=requestLine.split(" ");
  if(p.length<2)return false;
  for(String a:allowed)if(a.equals(p[1]))return true;
  return false;
 }
}
