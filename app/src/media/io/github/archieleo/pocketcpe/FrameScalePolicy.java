package io.github.archieleo.pocketcpe;

/**
 * P4 固定 16:9 输出的帧缩放规划（纯 Java，可电脑端单元测试）。
 *
 * 不再假设摄像头 buffer 一定是横向：按 VideoFrame 的 rotation 旋转元数据计算“正立尺寸”，
 * 在正立画面中心裁出 16:9 区域，再映射回 buffer 坐标做等比 cropAndScale，并保留原旋转元数据。
 * 这样 90/270 度元数据下不会把画面压扁，所有档位取景范围一致（同一正立中心 16:9 区域），
 * 浏览器最终显示尺寸始终等于目标档位（横向 16:9）。
 */
public final class FrameScalePolicy {
 public static final class Plan {
  public int rotation;      // 归一化旋转 0/90/180/270（保留到输出帧）
  public int sourceW,sourceH; // 输入 buffer 像素尺寸
  public int uprightW,uprightH; // 应用旋转元数据后的正立尺寸
  public int cropX,cropY,cropW,cropH; // 在输入 buffer 上的裁剪区域
  public int bufferW,bufferH; // 输出帧 buffer 尺寸（旋转前）
  public int displayW,displayH; // 应用旋转元数据后浏览器显示尺寸（=目标 16:9）
  public boolean passthrough; // 输入已正好等于目标显示尺寸，无需复制
 }

 private FrameScalePolicy(){}

 public static int normalizeRotation(int rot){
  int r=rot%360;
  if(r<0)r+=360;
  int q=(r+45)/90;
  return (q*90)%360;
 }

 public static Plan plan(int bufferW,int bufferH,int rotation,int targetW,int targetH){
  if(bufferW<=0||bufferH<=0||targetW<=0||targetH<=0)throw new IllegalArgumentException("dims");
  Plan p=new Plan();
  p.rotation=normalizeRotation(rotation);
  p.sourceW=bufferW;p.sourceH=bufferH;
  boolean swap=(p.rotation==90||p.rotation==270);
  p.uprightW=swap?bufferH:bufferW;
  p.uprightH=swap?bufferW:bufferH;
  p.displayW=targetW;p.displayH=targetH;
  // 正立空间内最大等比 16:9（目标宽高比）居中裁剪
  int cw,ch;
  if((long)p.uprightW*targetH<=(long)p.uprightH*targetW){
   cw=p.uprightW;
   ch=(int)(((long)p.uprightW*targetH+targetW/2)/targetW);
  }else{
   ch=p.uprightH;
   cw=(int)(((long)p.uprightH*targetW+targetH/2)/targetH);
  }
  if(cw<1)cw=1;if(ch<1)ch=1;
  if(cw>p.uprightW)cw=p.uprightW;
  if(ch>p.uprightH)ch=p.uprightH;
  // 映射回原始 buffer：90/270 时宽高互换
  p.cropW=swap?ch:cw;
  p.cropH=swap?cw:ch;
  if(p.cropW>bufferW)p.cropW=bufferW;
  if(p.cropH>bufferH)p.cropH=bufferH;
  p.cropX=(bufferW-p.cropW)/2;
  p.cropY=(bufferH-p.cropH)/2;
  p.bufferW=swap?targetH:targetW;
  p.bufferH=swap?targetW:targetH;
  p.passthrough=(p.uprightW==targetW&&p.uprightH==targetH);
  return p;
 }
}
