package studio.veyra.app;

import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.TextView;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One serialized native preview worker; no CPU pixel readback. */
public final class VulkanPreview implements SurfaceHolder.Callback {
 private static native String nativeOpen(Surface surface,int width,int height);
 private static native long nativeFrame(int width,int height);
 private static native void nativeClose();
 private static native String nativeUpload(int w,int h,int rotation,int standard,int range,byte[] y,byte[] u,byte[] v);
 private static native void nativeClear();
 private static native String nativeUploadFrame(long id);
 private static native String nativeUploadComposite(int w,int h,String description,byte[][] planes);
 private volatile String backend="Java MediaCodec";
 private long lastStatusNs=0;
 void setBackend(String value){backend=value;}
 private volatile long metricFrames=0,metricFirstNs=0,metricLastNs=0,metricUploadNs=0,metricUploads=0;
 private volatile String decoderDetail="Select a video and press Play to test native decoding.";
 void setDecoderDiagnostic(String value){decoderDetail=value;}
 String decoderDiagnostic(){return decoderDetail;}
 private volatile Object selected;
 private volatile Object uploaded;
 private volatile Object presented;
 private static long pts(Object frame){return frame instanceof CompositeFrame?((CompositeFrame)frame).pts:((VideoFrame)frame).pts;}
 private boolean ready;
 private volatile long presentedPts=-1;
 private volatile boolean playing;
 private volatile boolean holdPresentation;
 private volatile boolean renderFailed;
 long position(){return presentedPts;}
 boolean failed(){return renderFailed;}
 void holdPresentation(boolean value){holdPresentation=value;}
 void setPlaying(boolean value){if(value&&!playing){metricFrames=0;metricFirstNs=0;metricLastNs=0;metricUploadNs=0;metricUploads=0;}playing=value;}
 String performanceSummary(){long n=metricFrames,span=metricLastNs-metricFirstNs;return "Presented video frames: "+n+"\nObserved FPS (active segment, approximate): "+(span>0?String.format(java.util.Locale.ROOT,"%.2f",(n-1)*1e9/span):"N/A")+"\nMean upload call ms: "+(metricUploads>0?String.format(java.util.Locale.ROOT,"%.2f",metricUploadNs/1e6/metricUploads):"N/A")+"\nLast presented PTS (µs): "+presentedPts+"\n"+decoderDetail;}
 boolean pending(){Object f=selected;return f!=null&&f!=presented;}
 boolean hasFrame(){return selected!=null;}
 void showFrame(VideoFrame frame){renderFailed=false;selected=frame;}
 void showComposite(CompositeFrame frame){renderFailed=false;selected=frame;}
 void clearFrame(){holdPresentation=false;selected=null;presented=null;presentedPts=-1;playing=false;}
 private static final ScheduledExecutorService WORKER=Executors.newSingleThreadScheduledExecutor();
 private final Handler ui=new Handler(Looper.getMainLooper());
 private final SurfaceView view;
 private final TextView status;
 private volatile int generation=0,width=0,height=0;
 private volatile boolean enabled=true,available=false;
 VulkanPreview(SurfaceView view,TextView status){this.view=view;this.status=status;view.getHolder().addCallback(this);}
 @Override public void surfaceCreated(SurfaceHolder holder){available=true;}
 @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){
  width=w;height=h;available=true;
  if(enabled)restart();
 }
 @Override public void surfaceDestroyed(SurfaceHolder holder){available=false;stop();}
 void pause(){enabled=false;stop();}
 void resume(){enabled=true;if(available&&width>0&&height>0)restart();}
 void dispose(){enabled=false;available=false;view.getHolder().removeCallback(this);stop();}
 private void stop(){generation++;WORKER.execute(VulkanPreview::nativeClose);}
 private void message(int token,String text){ui.post(()->{if(token==generation)status.setText(text);});}
 private void restart(){
  final int token=++generation;final Surface s=view.getHolder().getSurface();
  WORKER.execute(()->{
   nativeClose();ready=false;uploaded=null;presented=null;renderFailed=false;
   if(token!=generation||!enabled||!available||!s.isValid())return;
   String result=nativeOpen(s,width,height);
   if(token!=generation){nativeClose();return;}
   if(result==null||!result.startsWith("OK:")){message(token,"Preview unavailable: "+result);nativeClose();return;}
   ready=true;lastStatusNs=0;message(token,result+" · target 30 FPS");tick(token,System.nanoTime(),0);
  });
 }
 private void tick(int token,long started,long previous){
  if(token!=generation||!enabled||!available)return;
  long begin=System.nanoTime();
  if(holdPresentation){WORKER.schedule(()->tick(token,started,previous),10,TimeUnit.MILLISECONDS);return;}
  Object wanted=selected;
  if(wanted!=uploaded){
   if(wanted==null){nativeClear();uploaded=null;}
   else{long uploadStart=System.nanoTime();String result;
    if(wanted instanceof CompositeFrame){CompositeFrame f=(CompositeFrame)wanted;result=nativeUploadComposite(f.width,f.height,f.description,f.planes);}else{VideoFrame f=(VideoFrame)wanted;result=f.nativeId!=0?nativeUploadFrame(f.nativeId):nativeUpload(f.w,f.h,f.rotation,f.standard,f.range,f.y,f.u,f.v);}
    if(!"OK".equals(result)){renderFailed=true;selected=null;uploaded=null;presented=null;nativeClear();message(token,"Video upload failed: "+result);WORKER.schedule(()->tick(token,started,previous),1000,TimeUnit.MILLISECONDS);return;}
    if(playing){metricUploadNs+=System.nanoTime()-uploadStart;metricUploads++;}uploaded=wanted;
   }
  }
  if(uploaded!=null&&uploaded==wanted&&presented==uploaded&&previous>0){WORKER.schedule(()->tick(token,started,previous),playing?5:25,TimeUnit.MILLISECONDS);return;}
  long frames=nativeFrame(width,height);
  if(frames<0){renderFailed=true;message(token,"Vulkan presentation failed. Leave and reopen Edit to retry.");nativeClose();return;}
  long elapsed=System.nanoTime()-started;
  if(uploaded!=null&&uploaded==selected&&frames>previous){presentedPts=pts(uploaded);presented=uploaded;if(playing){long now=System.nanoTime();if(metricFrames==0)metricFirstNs=now;metricLastNs=now;metricFrames++;}if(System.nanoTime()-lastStatusNs>=250_000_000L||!playing){lastStatusNs=System.nanoTime();if(uploaded instanceof CompositeFrame){CompositeFrame f=(CompositeFrame)uploaded;message(token,"Vulkan composition · "+f.layerCount+" layers · PTS "+f.pts+" µs · silent preview");}else{VideoFrame f=(VideoFrame)uploaded;message(token,"Vulkan video frame · "+f.w+" × "+f.h+" · PTS "+f.pts+" µs · "+(playing?"playing":"paused")+" · "+backend);}}}else if(frames==1||frames/30>previous/30){
   double fps=frames*1e9/Math.max(1,elapsed);
   message(token,String.format(java.util.Locale.ROOT,"Vulkan live preview · %d frames · %.1f FPS",frames,fps));
  }
  long delay=Math.max(0,(uploaded!=null? (playing?5_000_000L:25_000_000L):33_333_333L)-(System.nanoTime()-begin));
  WORKER.schedule(()->tick(token,started,frames),delay,TimeUnit.NANOSECONDS);
 }
}
