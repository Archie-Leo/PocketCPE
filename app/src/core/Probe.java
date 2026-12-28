package io.github.archieleo.pocketcpe;
import java.io.*;
import java.net.*;
import org.json.JSONObject;
class Probe extends Socket {
 String request;
 ByteArrayOutputStream output=new ByteArrayOutputStream();
 public void setSoTimeout(int t){}
 public InputStream getInputStream(){return new ByteArrayInputStream(request.getBytes());}
 public OutputStream getOutputStream(){return output;}
 String run(Panel p,String method,String path)throws Exception{
  output.reset();request=method+" /"+path+" HTTP/1.1\r\nHost: test\r\n\r\n";
  p.serve(this,"test");return output.toString("UTF-8");
 }
 void test(Panel p)throws Exception{
  boolean html=run(p,"GET","").contains("PocketCPE");
  boolean denied=run(p,"POST","restore").contains("403 Forbidden");
  JSONObject j=new JSONObject(run(p,"GET","status").split("\r\n\r\n")[1]);
  p.g.record("probe page="+html+" denied="+denied+" AP="+j.getInt("ap")+" battery="+j.getInt("level")+" mobilePositive="+(j.getLong("used")>0)+" rates="+(j.getLong("rx")>0&&j.getLong("tx")>0));
 }
}
