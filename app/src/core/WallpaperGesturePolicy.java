package io.github.archieleo.pocketcpe;

/** P5.1 壁纸手势时间规则（纯 Java，可电脑端精确测试）：0~500ms 仅记录不显示进度；500ms 起显示；3000ms 退出。 */
public final class WallpaperGesturePolicy {
 public static final long PROGRESS_DELAY_MS=500L;
 public static final long LONG_PRESS_MS=3000L;
 public static final long PROGRESS_SPAN_MS=LONG_PRESS_MS-PROGRESS_DELAY_MS; // 2500ms

 private WallpaperGesturePolicy(){}

 /** progress = clamp((elapsedMs - 500) / 2500f, 0, 1) */
 public static float progress(long elapsedMs){
  if(elapsedMs<=PROGRESS_DELAY_MS)return 0f;
  float p=(elapsedMs-PROGRESS_DELAY_MS)/(float)PROGRESS_SPAN_MS;
  return p>1f?1f:p;
 }

 /** 500ms 以内（不含 500ms）松手可判定为有效单击。 */
 public static boolean isTap(long elapsedMs){return elapsedMs>=0L&&elapsedMs<PROGRESS_DELAY_MS;}

 /** 超过 500ms 但未达 3000ms 松手：取消退出，不切换壁纸。 */
 public static boolean isLongPressCancelled(long elapsedMs){return elapsedMs>=PROGRESS_DELAY_MS&&elapsedMs<LONG_PRESS_MS;}

 /** 达到 3000ms 正常退出。 */
 public static boolean isExitComplete(long elapsedMs){return elapsedMs>=LONG_PRESS_MS;}
}
